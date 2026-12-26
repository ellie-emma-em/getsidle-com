package com.sidle.app;

import android.app.AlertDialog;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.Bundle;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import com.sidle.protocol.core.DeliveryLedger;
import com.sidle.protocol.core.Identity;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.UiText;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.RoomRecord;
import com.sidle.protocol.core.RoomRoster;

/**
 * One transcript, in either of the two shapes it takes: an encrypted one-to-one conversation, and
 * the open Nearby room.
 *
 * <p>They share a screen because they share everything that matters — sealed messages, a queue,
 * receipts — and differ only in who the audience is. The room adds three things the direct chat
 * has no use for: a live count of who is in range, per-message receipt counts that can be
 * inspected member by member, and the phone's own presence markers written into the transcript,
 * which is why a marker is the one line here that this phone wrote rather than received.
 */
public final class ChatActivity extends android.app.Activity implements MeshController.Listener {

    /** How often the open roster redraws its in-range marks. A second is fast enough to look alive and slow
     *  enough that it costs nothing: the marks come from what the mesh has already heard, not from a scan. */
    private static final long ROSTER_REFRESH_MILLIS = 1_000L;
    public static final String EXTRA_PEER_ID = "com.sidle.app.extra.PEER_ID";
    public static final String EXTRA_ROOM_ID = "com.sidle.app.extra.ROOM_ID";

    private MeshController controller;
    /** Set for the open room; null for a direct conversation. Only one of the two is ever set. */
    private String roomId;
    private String peerId;
    private TextView titleView;
    private TextView subtitleView;
    private TextView guardView;
    private View joinAgainView;
    private LinearLayout messagesContainer;
    private ScrollView scrollView;
    private EditText input;
    private android.widget.Button sendButton;
    private boolean canSend;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SidleApp app = SidleApp.get(this);
        if (app.fatalError() != null) {
            finish();
            return;
        }
        controller = app.controller();
        String requestedRoom = getIntent().getStringExtra(EXTRA_ROOM_ID);
        if (requestedRoom != null) {
            if (!requestedRoom.matches("[0-9a-f]{32}")) {
                Toast.makeText(this, R.string.unknown_room, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
            roomId = requestedRoom;
            if (!openRoomMode() && controller.room(roomId) == null) {
                Toast.makeText(this, R.string.unknown_room, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
        } else {
            peerId = getIntent().getStringExtra(EXTRA_PEER_ID);
            if (peerId == null || !peerId.matches("[0-9a-f]{64}")) {
                Toast.makeText(this, R.string.unknown_conversation, Toast.LENGTH_SHORT).show();
                finish();
                return;
            }
        }
        setContentView(buildUi());
    }

    @Override
    protected void onResume() {
        super.onResume();
        controller.setUiVisible(true);
        controller.addListener(this);
        render();
    }

    @Override
    protected void onPause() {
        super.onPause();
        controller.setUiVisible(false);
        controller.removeListener(this);
    }

    @Override
    protected void onDestroy() {
        if (controller != null) {
            controller.removeListener(this);
        }
        super.onDestroy();
    }

    /** True when the screen is a room rather than one person. */
    private boolean roomMode() {
        return roomId != null;
    }

    /** True for the protocol's open room: everyone in range, no membership, no rename, no leave. */
    private boolean openRoomMode() {
        return roomMode() && roomId.equals(controller.openRoomId());
    }

    /** The private room on screen, or null for the open room and for a direct conversation. */
    private RoomRecord privateRoom() {
        return roomMode() && !openRoomMode() ? controller.room(roomId) : null;
    }

    private String selfId() {
        return SidleApp.get(this).vault().identityHash();
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.color(this, R.color.fn_background));

        LinearLayout header = UiKit.row(this);
        header.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 10),
                UiKit.dp(this, 12), UiKit.dp(this, 10));
        header.setBackgroundColor(UiKit.color(this, R.color.fn_surface));

        TextView back = UiKit.text(this, "\u2039", 32f,
                UiKit.color(this, R.color.fn_accent), true);
        back.setGravity(Gravity.CENTER);
        back.setPadding(UiKit.dp(this, 8), 0, UiKit.dp(this, 12), UiKit.dp(this, 4));
        back.setOnClickListener(view -> finish());
        header.addView(back);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        RoomRecord room = privateRoom();
        titleView = UiKit.text(this, room != null ? room.title()
                        : roomMode() ? getString(R.string.nearby_title)
                        : controller.displayName(peerId),
                18f, UiKit.color(this, R.color.fn_text), true);
        if (room != null) {
            // The title is the way into who is in the room, and out of it.
            titleView.setOnClickListener(view -> showMembers());
        } else if (!roomMode()) {
            // In a direct conversation the title is the way to the one setting that concerns
            // exactly this phone and nobody else: whether it is heard at all.
            titleView.setOnClickListener(view -> showPeerActions());
        }
        titles.addView(titleView);
        subtitleView = UiKit.text(this, roomMode() ? "" : getString(R.string.dm_subtitle_ready),
                12f, UiKit.color(this, R.color.fn_muted), false);
        titles.addView(subtitleView);
        header.addView(titles, UiKit.weighted());

        TextView clear = UiKit.text(this, getString(R.string.clear), 13f,
                UiKit.color(this, R.color.fn_warning), false);
        clear.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 8),
                UiKit.dp(this, 4), UiKit.dp(this, 8));
        clear.setOnClickListener(view -> confirmClear());
        header.addView(clear);
        root.addView(header);

        guardView = UiKit.text(this, "", 12f,
                UiKit.color(this, R.color.fn_warning), false);
        guardView.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 8),
                UiKit.dp(this, 16), 0);
        guardView.setVisibility(View.GONE);
        root.addView(guardView);
        // A room this phone left is still in its list, so it is never offered again in range: walking
        // back in happens here, in one tap, and needs nobody's permission -- the same rule as joining.
        joinAgainView = UiKit.button(this, getString(R.string.rejoin_room), true);
        joinAgainView.setVisibility(View.GONE);
        LinearLayout.LayoutParams joinAgainParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        joinAgainParams.leftMargin = UiKit.dp(this, 16);
        joinAgainParams.topMargin = UiKit.dp(this, 8);
        joinAgainView.setOnClickListener(view -> {
            RoomRecord again = privateRoom();
            if (again == null) {
                return;
            }
            try {
                controller.joinRoom(again.id(), again.title(), null);
                render();
            } catch (IllegalStateException refused) {
                Toast.makeText(this, refused.getMessage(), Toast.LENGTH_LONG).show();
            }
        });
        root.addView(joinAgainView, joinAgainParams);

        scrollView = new ScrollView(this);
        scrollView.setFillViewport(true);
        scrollView.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 10),
                UiKit.dp(this, 14), UiKit.dp(this, 10));
        messagesContainer = new LinearLayout(this);
        messagesContainer.setOrientation(LinearLayout.VERTICAL);
        scrollView.addView(messagesContainer, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scrollView, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout inputRow = UiKit.row(this);
        inputRow.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 8),
                UiKit.dp(this, 12), UiKit.dp(this, 12));
        inputRow.setBackgroundColor(UiKit.color(this, R.color.fn_surface));
        input = new EditText(this);
        input.setHint(roomMode()
                ? (privateRoom() != null
                        ? getString(R.string.room_input_hint)
                        : getString(R.string.open_room_input_hint))
                : getString(R.string.dm_input_hint));
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setTextSize(15f);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextColor(UiKit.color(this, R.color.fn_text));
        input.setHintTextColor(UiKit.color(this, R.color.fn_muted));
        input.setBackground(UiKit.rounded(this, UiKit.color(this, R.color.fn_background),
                12, UiKit.color(this, R.color.fn_border)));
        input.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 7),
                UiKit.dp(this, 10), UiKit.dp(this, 7));
        inputRow.addView(input, UiKit.weighted());
        sendButton = UiKit.button(this, getString(R.string.send), true);
        sendButton.setOnClickListener(view -> send());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sendParams.leftMargin = UiKit.dp(this, 8);
        inputRow.addView(sendButton, sendParams);
        root.addView(inputRow);

        // Above the status bar, and above the keyboard when it is open: a window drawn edge to edge is
        // no longer resized for the keyboard, so the message box has to be moved up by hand. The second
        // action keeps the newest line in view when that move happens, which is the difference between
        // a box you can type into and a box you can type into blind.
        SafeArea.apply(this, root, () -> UiKit.scrollToEnd(scrollView));
        return root;
    }

    private void render() {
        if (controller == null) {
            return;
        }
        boolean driving = controller.isDriving();
        RoomRecord room = privateRoom();
        String guard = null;
        if (roomMode() && room == null) {
            int others = controller.othersInRange();
            subtitleView.setText(getString(R.string.open_room_subtitle,
                    NearbyCopy.othersNearby(this, others)));
            canSend = others > 0;
            if (!canSend) {
                guard = getString(R.string.guard_open_empty);
            } else if (!controller.isOnline()) {
                guard = getString(R.string.guard_offline);
            }
        } else if (room != null) {
            int joined = room.joinedIds().size();
            String members = getResources().getQuantityString(R.plurals.room_members,
                    joined, joined);
            // "3 members" and "2 members · encrypted" are different promises. The count does not
            // decide which: the kind of conversation does.
            // "encrypted" is a claim about a key that has been exchanged. An invitation nobody has
            // answered yet has no key and one seat empty, so it says what is true: waiting.
            subtitleView.setText(room.chat().sealed()
                    ? getString(room.chat().joinedCount() < GroupChat.PRIVATE_CHAT_SIZE
                            ? R.string.dm_pending_suffix : R.string.dm_sealed_suffix, members)
                    : members);
            int reachable = controller.roomReachableMembers(roomId);
            canSend = room.isMember(selfId()) && reachable > 0;
            if (!room.isMember(selfId())) {
                guard = getString(R.string.guard_not_member);
            } else if (reachable == 0) {
                guard = getString(R.string.guard_room_alone);
            } else if (!controller.isOnline()) {
                guard = getString(R.string.guard_offline_queued);
            }
        } else {
            PeerProfile profile = controller.profile(peerId);
            canSend = profile != null && profile.hasPublicKey();
            subtitleView.setText(canSend
                    ? getString(R.string.dm_subtitle_ready)
                    : getString(R.string.dm_subtitle_nokey));
            if (controller.isBlocked(peerId)) {
                guard = getString(R.string.guard_blocked);
                canSend = false;
            } else if (!canSend) {
                guard = getString(R.string.guard_move_close);
            } else if (!controller.isOnline()) {
                guard = getString(R.string.guard_offline_queued);
            }
        }
        if (driving) {
            // Driving outranks the rest: the reason the input is disabled has to say so.
            guard = getString(R.string.guard_driving);
            canSend = false;
        }
        RoomRecord shown = privateRoom();
        joinAgainView.setVisibility(shown != null && shown.chat().isRoom()
                && !shown.isMember(selfId()) ? View.VISIBLE : View.GONE);
        if (guard == null) {
            guardView.setVisibility(View.GONE);
        } else {
            guardView.setText(guard);
            guardView.setVisibility(View.VISIBLE);
        }
        boolean sendable = canSend && !driving;
        input.setEnabled(sendable);
        sendButton.setEnabled(sendable);

        messagesContainer.removeAllViews();
        List<MessageRecord> messages = roomMode()
                ? controller.roomMessages(roomId) : controller.messagesWith(peerId);
        if (messages.isEmpty()) {
            RoomRecord onScreen = privateRoom();
            String text = roomMode()
                    ? getString(openRoomMode() ? R.string.empty_room
                            : onScreen != null && onScreen.chat().sealed()
                                    ? R.string.empty_private_chat : R.string.empty_private_room)
                    : getString(R.string.empty_conversation);
            TextView empty = UiKit.text(this, text, 14f,
                    UiKit.color(this, R.color.fn_muted), false);
            empty.setGravity(Gravity.CENTER);
            empty.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 44),
                    UiKit.dp(this, 20), 0);
            messagesContainer.addView(empty);
            return;
        }
        int maxWidth = getResources().getDisplayMetrics().widthPixels
                - UiKit.dp(this, 76);
        for (MessageRecord message : messages) {
            if (message.system()) {
                messagesContainer.addView(markerLine(message));
                continue;
            }
            boolean outgoing = !message.incoming();
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setGravity(outgoing ? Gravity.END : Gravity.START);
            row.setPadding(0, UiKit.dp(this, 3), 0, UiKit.dp(this, 3));

            TextView bubble = UiKit.text(this, message.text(), 15f,
                    UiKit.color(this, R.color.fn_text), false);
            bubble.setMaxWidth(maxWidth);
            bubble.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 8),
                    UiKit.dp(this, 12), UiKit.dp(this, 8));
            bubble.setBackground(UiKit.rounded(this,
                    UiKit.color(this, outgoing ? R.color.fn_accent_soft : R.color.fn_surface),
                    14, UiKit.color(this, R.color.fn_border)));
            row.addView(bubble);

            String status = statusLabel(message);
            TextView meta = UiKit.text(this, status + UiKit.clock(message.createdAtMillis()),
                    11f, UiKit.color(this, R.color.fn_muted), false);
            meta.setPadding(UiKit.dp(this, 4), UiKit.dp(this, 2),
                    UiKit.dp(this, 4), UiKit.dp(this, 6));
            if (roomMode() && outgoing && !message.parts().isEmpty()) {
                meta.setOnClickListener(view -> showReceipts(message));
            }
            row.addView(meta);
            messagesContainer.addView(row);
        }
        UiKit.scrollToEnd(scrollView);
    }

    /** A presence marker: centred, quiet, and in the same order as the messages around it. */
    private View markerLine(MessageRecord message) {
        TextView marker = UiKit.text(this,
                message.text() + " \u00b7 " + UiKit.clock(message.createdAtMillis()),
                11f, UiKit.color(this, R.color.fn_muted), false);
        marker.setGravity(Gravity.CENTER);
        marker.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 8),
                UiKit.dp(this, 12), UiKit.dp(this, 8));
        return marker;
    }

    private String statusLabel(MessageRecord message) {
        if (message.incoming()) {
            return roomMode() ? controller.displayName(message.peerId()) + " \u00b7 " : "received \u00b7 ";
        }
        if (roomMode() && !message.parts().isEmpty()) {
            DeliveryLedger ledger = controller.receiptsFor(message);
            String counter = ledger.counter(message.id());
            if (ledger.receivedCount(message.id()) > 0) {
                return UiText.confirmed(counter) + " \u00b7 ";
            }
            return UiText.unconfirmed(counter) + " \u00b7 ";
        }
        return UiText.deliveryWord(message.state()) + " \u00b7 ";
    }

    /**
     * The sheet behind a receipt count: who confirmed, who has not, and why the difference is not
     * an accusation. Tapping the count is the only way to see it, so it costs nothing to read.
     */
    private void showReceipts(MessageRecord message) {
        DeliveryLedger ledger = controller.receiptsFor(message);
        int expected = ledger.expectedCount(message.id());
        int received = ledger.receivedCount(message.id());
        StringBuilder text = new StringBuilder();
        text.append(UiText.receiptsSummary(received, expected)).append('\n');
        List<Identity> receivers = ledger.receivers(message.id());
        if (!receivers.isEmpty()) {
            text.append("\nConfirmed by\n");
            for (Identity member : receivers) {
                text.append("\u00b7 ").append(controller.displayName(member.identityHash()))
                        .append('\n');
            }
        }
        List<Identity> awaiting = ledger.awaiting(message.id());
        if (!awaiting.isEmpty()) {
            text.append("\nNot yet\n");
            for (Identity member : awaiting) {
                text.append("\u00b7 ").append(controller.displayName(member.identityHash()))
                        .append('\n');
            }
        }
        text.append("\nEach confirmation is signed by the phone that sent it and was addressed")
                .append(" to that one copy only. A phone out of range has simply not answered.")
                .append("\nThis copy went out before the message was written, so the count also")
                .append(" shows that the sealed text was not opened by anyone else.");
        new AlertDialog.Builder(this)
                .setTitle("Delivery")
                .setMessage(text.toString())
                .setPositiveButton("Close", null)
                .show();
    }

    /**
     * Who is in the room, and what a member may do about it.
     *
     * <p>The title opens this because everything here changes what somebody else can read: a rename
     * changes what the room is called everywhere, an invitation admits a reader, a removal takes one
     * away, and leaving puts this phone outside for good. Each of those is one tap from the roster
     * and none of them is on the screen itself.
     */
    private void showMembers() {
        final RoomRecord room = privateRoom();
        if (room == null) {
            return;
        }
        String self = selfId();

        // The roster is redrawn while the sheet is open, because the in-range marks are a live observation:
        // somebody steps out of range and the row should say so without the sheet being closed and reopened.
        final LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        column.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 12), UiKit.dp(this, 20), 0);
        paintRoster(column, room, self);
        ScrollView scroller = new ScrollView(this);
        scroller.addView(column);

        final Handler handler = new Handler(Looper.getMainLooper());
        final Runnable tick = new Runnable() {
            @Override
            public void run() {
                paintRoster(column, room, selfId());
                handler.postDelayed(this, ROSTER_REFRESH_MILLIS);
            }
        };
        handler.postDelayed(tick, ROSTER_REFRESH_MILLIS);

        final boolean member = room.isMember(self);
        ArrayList<String> actions = new ArrayList<String>();
        if (member) {
            actions.add(getString(R.string.rename_room));
            // A private chat has one other seat, so there is nothing to offer once it is taken. A room
            // has no seats at all: welcoming somebody is always available, and it grants nothing.
            boolean full = room.chat().sealed()
                    && room.joinedIds().size() + room.invitedIds().size()
                            >= GroupChat.PRIVATE_CHAT_SIZE;
            if (!full) {
                actions.add(getString(R.string.invite_someone));
            }
            if (room.chat().sealed() && room.joinedIds().size() > 1) {
                // Removing somebody is a private-chat act: it changes who holds the key. A room has no
                // key to take away, and anybody can walk back in, so blocking is the honest answer.
                actions.add(getString(R.string.remove_member));
            }
            if (hiddableCount(room) > 0) {
                actions.add(getString(R.string.hide_member));
            }
            if (!controller.hiddenIn(room.id()).isEmpty()) {
                actions.add(getString(R.string.show_member));
            }
            actions.add(getString(R.string.leave_room));
        }
        AlertDialog.Builder sheet = new AlertDialog.Builder(this)
                .setTitle(room.title())
                .setView(scroller)
                .setOnDismissListener(dialog -> handler.removeCallbacks(tick))
                .setPositiveButton(R.string.close, null);
        if (actions.isEmpty()) {
            sheet.show();
            return;
        }
        sheet.setItems(actions.toArray(new String[0]), (dialog, which) -> {
            String action = actions.get(which);
            if (action.equals(getString(R.string.rename_room))) {
                promptRename(room);
            } else if (action.equals(getString(R.string.invite_someone))) {
                promptInvite(room);
            } else if (action.equals(getString(R.string.remove_member))) {
                promptRemove(room);
            } else if (action.equals(getString(R.string.hide_member))) {
                promptHide(room);
            } else if (action.equals(getString(R.string.show_member))) {
                promptUnhide(room);
            } else {
                confirmLeave(room);
            }
        }).show();
    }

    /**
     * One drawing of the roster: members first, with who can be heard right now, then the people who are not
     * members -- invited and gone -- then the key generation, then the sentence that says what the marks are.
     */
    private void paintRoster(LinearLayout column, RoomRecord room, String self) {
        column.removeAllViews();
        RoomRoster roster = controller.roomRoster(room.id());
        int joined = roster == null ? room.joinedIds().size() : roster.joinedCount();
        int inRange = roster == null ? 0 : roster.inRangeCount();
        column.addView(UiKit.text(this,
                getString(R.string.roster_heading_count, Integer.valueOf(inRange),
                        Integer.valueOf(joined)),
                13f, UiKit.color(this, R.color.fn_accent), true));
        if (roster != null) {
            for (RoomRoster.Entry entry : roster.entries()) {
                String name = entry.self()
                        ? getString(R.string.you)
                        : entry.hasName() ? entry.name() : controller.displayName(entry.identityHash());
                StringBuilder line = new StringBuilder("\u00b7 ").append(name);
                if (entry.hidden()) {
                    line.append(getString(R.string.hidden_marker));
                }
                line.append(entry.inRange()
                        ? getString(R.string.roster_in_range)
                        : getString(R.string.roster_out_of_range));
                column.addView(UiKit.text(this, line.toString(), 13f,
                        UiKit.color(this, entry.inRange() ? R.color.fn_text : R.color.fn_muted), false));
            }
        }
        StringBuilder groups = new StringBuilder();
        appendGroup(groups, getString(R.string.invited_heading), room.invitedIds(), self);
        appendGroup(groups, getString(R.string.left_heading), room.departedIds(), self);
        if (groups.length() > 0) {
            column.addView(UiKit.text(this, groups.toString().trim(), 12f,
                    UiKit.color(this, R.color.fn_muted), false));
        }

        column.addView(UiKit.text(this, getString(R.string.roster_note), 11f,
                UiKit.color(this, R.color.fn_muted), false), UiKit.matchWrap());
    }

    private void appendGroup(StringBuilder body, String heading, List<String> ids, String self) {
        if (ids.isEmpty()) {
            return;
        }
        body.append('\n').append(heading).append('\n');
        for (String id : ids) {
            body.append("\u00b7 ").append(controller.displayName(id)).append('\n');
        }
    }

    private void promptRename(final RoomRecord room) {
        EditText name = new EditText(this);
        name.setText(room.title());
        name.setSingleLine(true);
        name.setTextSize(15f);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        if (name.getText().length() > 0) {
            name.setSelection(name.getText().length());
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.rename)
                .setView(name)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.rename, (dialog, which) -> attempt(() ->
                        controller.renameRoom(room.id(), name.getText().toString().trim())))
                .show();
    }

    /**
     * Only phones whose key this phone already holds can be invited, so the picker lists exactly
     * those. A room cannot grow by asking a stranger: the frame has to be sealed to somebody.
     */
    private void promptInvite(final RoomRecord room) {
        final List<PeerProfile> candidates = controller.invitable(room.id());
        if (candidates.isEmpty()) {
            Toast.makeText(this, R.string.nobody_to_invite, Toast.LENGTH_LONG).show();
            return;
        }
        String[] labels = new String[candidates.size()];
        for (int i = 0; i < candidates.size(); i++) {
            labels[i] = controller.displayName(candidates.get(i).identityHash());
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.invite_someone)
                .setItems(labels, (dialog, which) -> attempt(() ->
                        controller.inviteToRoom(room.id(), candidates.get(which).identityHash())))
                .show();
    }

    private void promptRemove(final RoomRecord room) {
        String self = selfId();
        ArrayList<String> targets = new ArrayList<String>();
        for (String id : room.joinedIds()) {
            if (!id.equals(self)) {
                targets.add(id);
            }
        }
        if (targets.isEmpty()) {
            return;
        }
        String[] labels = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            labels[i] = controller.displayName(targets.get(i));
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.pick_member)
                .setItems(labels, (dialog, which) -> attempt(() ->
                        controller.revokeFromRoom(room.id(), targets.get(which))))
                .show();
    }

    private int hiddableCount(RoomRecord room) {
        Set<String> hidden = controller.hiddenIn(room.id());
        int count = 0;
        for (String id : room.joinedIds()) {
            if (!id.equals(selfId()) && !hidden.contains(id)) {
                count++;
            }
        }
        return count;
    }

    /**
     * Hides one member's lines without removing them from the room. The room keeps its roster and
     * everyone keeps receiving everything; only this screen stops showing what that one phone said.
     */
    private void promptHide(final RoomRecord room) {
        Set<String> hidden = controller.hiddenIn(room.id());
        ArrayList<String> targets = new ArrayList<String>();
        for (String id : room.joinedIds()) {
            if (!id.equals(selfId()) && !hidden.contains(id)) {
                targets.add(id);
            }
        }
        if (targets.isEmpty()) {
            Toast.makeText(this, R.string.nobody_hidden, Toast.LENGTH_SHORT).show();
            return;
        }
        String[] labels = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            labels[i] = controller.displayName(targets.get(i));
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.pick_hidden_member)
                .setItems(labels, (dialog, which) ->
                        attempt(() -> controller.hideInRoom(room.id(), targets.get(which))))
                .show();
    }

    private void promptUnhide(final RoomRecord room) {
        Set<String> hidden = controller.hiddenIn(room.id());
        if (hidden.isEmpty()) {
            return;
        }
        final ArrayList<String> targets = new ArrayList<String>(hidden);
        String[] labels = new String[targets.size()];
        for (int i = 0; i < targets.size(); i++) {
            labels[i] = controller.displayName(targets.get(i));
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.pick_hidden_member)
                .setItems(labels, (dialog, which) ->
                        attempt(() -> controller.unhideInRoom(room.id(), targets.get(which))))
                .show();
    }

    /** Blocking or unblocking the one phone this conversation is with. */
    private void showPeerActions() {
        final boolean blocked = controller.isBlocked(peerId);
        String[] actions = {getString(blocked ? R.string.unblock_phone : R.string.block_phone)};
        new AlertDialog.Builder(this)
                .setTitle(R.string.peer_actions_title)
                .setItems(actions, (dialog, which) -> attempt(() -> {
                    if (blocked) {
                        controller.unblock(peerId);
                    } else {
                        controller.block(peerId);
                    }
                }))
                .show();
    }

    private void confirmLeave(final RoomRecord room) {
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.confirm_leave_title, room.title()))
                .setMessage(R.string.confirm_leave_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.leave, (dialog, which) -> {
                    try {
                        controller.leaveRoom(room.id());
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                    finish();
                })
                .show();
    }

    /** Runs one room change, reporting refusal instead of throwing past the dialog. */
    private void attempt(Runnable change) {
        try {
            change.run();
            render();
        } catch (RuntimeException failure) {
            Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void send() {
        String text = input.getText().toString().trim();
        if (text.isEmpty() || !canSend) {
            return;
        }
        try {
            if (openRoomMode()) {
                controller.sendRoomMessage(text);
            } else if (roomMode()) {
                controller.sendRoomMessage(roomId, text);
            } else {
                controller.sendMessage(peerId, text);
            }
            input.getText().clear();
            render();
        } catch (RuntimeException failure) {
            Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void confirmClear() {
        new AlertDialog.Builder(this)
                .setTitle(roomMode() ? R.string.clear_room_title : R.string.clear_conversation_title)
                .setMessage(roomMode()
                        ? R.string.clear_room_message : R.string.clear_conversation_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear, (dialog, which) -> {
                    if (roomMode()) {
                        controller.clearRoom(roomId);
                    } else {
                        controller.clearConversation(peerId);
                    }
                    render();
                })
                .show();
    }

    @Override
    public void onStateChanged() {
        render();
    }

    @Override
    public void onIncomingMessage(MessageRecord message) {
        if (roomMode()) {
            if (message.inRoom() && message.roomId().equals(roomId)) {
                render();
            }
        } else if (message.peerId().equals(peerId) && !message.inRoom()) {
            render();
        }
    }
}
