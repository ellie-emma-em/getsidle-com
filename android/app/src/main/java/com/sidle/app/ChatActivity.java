package com.sidle.app;

import android.app.AlertDialog;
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

import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.UiText;

import java.util.List;

/**
 * One transcript, in two shapes: the open room where everyone in range reads and signs, and a
 * direct conversation with one phone, sealed and with a receipt. A room is a broadcast with no
 * membership; a direct chat is encrypted from the first line onwards.
 */
public final class ChatActivity extends android.app.Activity implements MeshController.Listener {

    public static final String EXTRA_PEER_ID = "com.sidle.app.extra.PEER_ID";
    public static final String EXTRA_ROOM_ID = "com.sidle.app.extra.ROOM_ID";

    private MeshController controller;
    /** Set for the open room; null for a direct conversation. Only one of the two is ever set. */
    private String roomId;
    private String peerId;
    private TextView titleView;
    private TextView subtitleView;
    private TextView guardView;
    private LinearLayout messagesContainer;
    private ScrollView scrollView;
    private EditText input;
    private View sendButton;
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
            // The only room this phone can open is the open room, so a room that is not it is unknown.
            if (!roomId.equals(controller.openRoomId())) {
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

    /** True when the screen is the open room rather than one person. */
    private boolean openRoomMode() {
        return roomId != null && roomId.equals(controller.openRoomId());
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(UiKit.color(this, R.color.fn_background));

        LinearLayout header = UiKit.row(this);
        header.setPadding(UiKit.dp(this, 8), UiKit.dp(this, 8),
                UiKit.dp(this, 12), UiKit.dp(this, 10));
        header.setBackgroundColor(UiKit.color(this, R.color.fn_surface));

        TextView back = UiKit.text(this, "\u2039", 26f,
                UiKit.color(this, R.color.fn_text), false);
        back.setGravity(Gravity.CENTER);
        back.setPadding(UiKit.dp(this, 10), 0, UiKit.dp(this, 12), UiKit.dp(this, 2));
        back.setOnClickListener(view -> finish());
        header.addView(back);

        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        String title = openRoomMode()
                ? getString(R.string.nearby_title)
                : controller.displayName(peerId);
        titleView = UiKit.text(this, title, 17f,
                UiKit.color(this, R.color.fn_text), true);
        if (!openRoomMode()) {
            // In a direct conversation the title is the way to the one setting that concerns
            // exactly this phone and nobody else: whether it is heard at all.
            titleView.setOnClickListener(view -> showPeerActions());
        }
        titles.addView(titleView);
        subtitleView = UiKit.liveSub(this,
                openRoomMode() ? "" : getString(R.string.dm_subtitle_ready));
        titles.addView(subtitleView);
        header.addView(titles, UiKit.weighted());

        TextView clear = UiKit.barAction(this, getString(R.string.clear), R.color.fn_muted);
        clear.setOnClickListener(view -> confirmClear());
        header.addView(clear);
        root.addView(header);
        root.addView(UiKit.rule(this));

        guardView = UiKit.text(this, "", 12f,
                UiKit.color(this, R.color.fn_warning), false);
        guardView.setPadding(UiKit.dp(this, 16), UiKit.dp(this, 8),
                UiKit.dp(this, 16), 0);
        guardView.setVisibility(View.GONE);
        root.addView(guardView);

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
        inputRow.setPadding(UiKit.dp(this, 12), UiKit.dp(this, 6),
                UiKit.dp(this, 12), UiKit.dp(this, 12));

        // One box, border and all, with the disc sitting inside it: the composer is the only thing
        // on this screen that is not a message, so it is the only thing with a fill of its own.
        LinearLayout composer = UiKit.row(this);
        composer.setBackground(UiKit.rounded(this, UiKit.color(this, R.color.fn_surface), 14,
                UiKit.color(this, R.color.fn_border)));
        composer.setPadding(UiKit.dp(this, 14), UiKit.dp(this, 3),
                UiKit.dp(this, 5), UiKit.dp(this, 3));
        input = new EditText(this);
        input.setHint(openRoomMode()
                ? getString(R.string.open_room_input_hint)
                : getString(R.string.dm_input_hint));
        input.setSingleLine(false);
        input.setMaxLines(4);
        input.setTextSize(14.5f);
        input.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        input.setTextColor(UiKit.color(this, R.color.fn_text));
        input.setHintTextColor(UiKit.color(this, R.color.fn_faint));
        input.setBackground(null);
        input.setPadding(0, UiKit.dp(this, 10), 0, UiKit.dp(this, 10));
        composer.addView(input, UiKit.weighted());
        sendButton = UiKit.sendDisc(this);
        sendButton.setOnClickListener(view -> send());
        LinearLayout.LayoutParams sendParams = new LinearLayout.LayoutParams(
                UiKit.dp(this, 38), UiKit.dp(this, 38));
        sendParams.leftMargin = UiKit.dp(this, 8);
        composer.addView(sendButton, sendParams);
        inputRow.addView(composer, UiKit.matchWrap());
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
        String guard = null;
        if (openRoomMode()) {
            int others = controller.othersInRange();
            setSubtitle(getString(R.string.open_room_subtitle,
                    NearbyCopy.othersNearby(this, others)));
            canSend = others > 0 && !driving;
            if (!canSend && !controller.isOnline()) {
                guard = getString(R.string.guard_offline);
            }
        } else {
            PeerProfile profile = controller.profile(peerId);
            canSend = profile != null && profile.hasPublicKey() && !driving;
            setSubtitle(canSend
                    ? getString(R.string.dm_subtitle_ready)
                    : getString(R.string.dm_subtitle_nokey));
            if (controller.isBlocked(peerId)) {
                guard = getString(R.string.guard_blocked);
                canSend = false;
            } else if (!canSend) {
                guard = getString(R.string.guard_move_close);
            }
        }
        if (driving) {
            // Driving outranks the rest: the reason the input is disabled has to say so.
            guard = getString(R.string.guard_driving);
            canSend = false;
        }
        if (guard == null) {
            guardView.setVisibility(View.GONE);
        } else {
            guardView.setText(guard);
            guardView.setVisibility(View.VISIBLE);
        }
        boolean sendable = canSend;
        input.setEnabled(sendable);
        sendButton.setEnabled(sendable);
        // The disc keeps its shape when it cannot be pressed; only its weight changes.
        sendButton.setAlpha(sendable ? 1f : 0.4f);

        messagesContainer.removeAllViews();
        List<MessageRecord> messages = openRoomMode()
                ? controller.roomMessages() : controller.messagesWith(peerId);
        if (messages.isEmpty()) {
            String text = openRoomMode()
                    ? getString(R.string.empty_room)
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
                - UiKit.dp(this, 104);
        for (MessageRecord message : messages) {
            if (message.system()) {
                messagesContainer.addView(markerLine(message));
                continue;
            }
            boolean outgoing = !message.incoming();
            messagesContainer.addView(UiKit.bubbleView(this, message.text(), outgoing, null,
                    metaLabel(message), maxWidth, null));
        }
        UiKit.scrollToEnd(scrollView);
    }

    /** Rewrites the app bar's second line, dot included. */
    private void setSubtitle(CharSequence value) {
        subtitleView.setText(UiKit.live(this, value));
    }

    /** A presence marker: centred, quiet, and in the same order as the messages around it. */
    private View markerLine(MessageRecord message) {
        return UiKit.marker(this, UiKit.clock(message.createdAtMillis()), message.text());
    }

    /**
     * The line under the words: the clock, and for a message this phone sent, what became of it.
     * A message that arrived carries the clock alone, because a receipt is something the sender
     * waits for and the receiver is not owed.
     */
    private String metaLabel(MessageRecord message) {
        String clock = UiKit.clock(message.createdAtMillis());
        if (message.incoming()) {
            return clock;
        }
        String word = UiText.deliveryWord(message.state());
        if (MessageRecord.STATE_DELIVERED.equals(message.state())) {
            // Who confirmed is part of the receipt, not a guess: a private chat's receipt only
            // counts when it is signed by the phone the message was addressed to, so the name
            // beside "delivered" is the name of the phone that answered.
            return word + " \u00b7 " + controller.displayName(peerId) + " \u00b7 " + clock;
        }
        return word + " \u00b7 " + clock;
    }

    /**
     * Blocking or unblocking the one phone this conversation is with.
     */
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
                        // The conversation is over, so its screen is too.
                        finish();
                    }
                }))
                .show();
    }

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
                .setTitle(openRoomMode()
                        ? R.string.clear_room_title : R.string.clear_conversation_title)
                .setMessage(openRoomMode()
                        ? R.string.clear_room_message : R.string.clear_conversation_message)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.clear, (dialog, which) -> {
                    if (openRoomMode()) {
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
        if (openRoomMode()) {
            render();
        } else if (message.peerId().equals(peerId)) {
            render();
        }
    }
}
