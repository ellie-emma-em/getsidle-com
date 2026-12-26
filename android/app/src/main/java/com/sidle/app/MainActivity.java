package com.sidle.app;

import android.Manifest;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.drawable.GradientDrawable;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.util.Log;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import com.sidle.protocol.core.AffinityGroup;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.UiText;
import com.sidle.protocol.core.RoomDirectory;
import com.sidle.protocol.core.RoomRecord;

/** Main screen: Nearby mode, peers, interests, driving guard, diagnostics. */
public final class MainActivity extends android.app.Activity implements MeshController.Listener {
    private static final String TAG = "Sidle";
    private static final int RC_BLE = 100;
    private static final int RC_LOCATION = 101;
    /** Document pickers for the backup: the file lives wherever the owner puts it. */
    private static final int RC_EXPORT = 102;
    private static final int RC_IMPORT = 103;
    /** Picker for a portrait: any image the phone can show, cropped and shrunk before it is stored. */
    private static final int RC_PHOTO = 104;
    /** Picked images bigger than this are refused before they are decoded, so a bad pick cannot crash. */
    private static final int MAX_PICK_BYTES = 24 * 1024 * 1024;
    /** The longest edge of a portrait at the size this screen draws it, so a thumbnail is not a full decode. */
    private static final int THUMB_EDGE = 512;
    /** How long a switch-on may stay unconfirmed before it is reported instead of guessed. */
    private static final long START_CONFIRM_TIMEOUT_MS = 15_000L;

    private MeshController controller;
    private AndroidBattery battery;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());

    private Switch onlineSwitch;
    private TextView statusText;
    private TextView metricsText;
    private TextView drivingText;
    private CheckBox drivingCheck;
    private LinearLayout nearbyContainer;
    private LinearLayout conversationsContainer;
    private LinearLayout interestContainer;
    private EditText interestInput;
    private TextView diagnosticsText;
    private TextView identityFooter;
    private TextView nameLine;
    private ImageView myPhotoView;
    private TextView myPhotoLine;
    private Button myPhotoRemove;
    private LinearLayout selectionBar;
    private TextView selectionSummary;
    /**
     * True while the nearby list is being picked from rather than read.
     *
     * <p>Selecting is a mode because the list is also how a conversation is opened: a row that both starts
     * a chat and toggles a tick would make every attempt to say hello a way to invite somebody by mistake.
     */
    private boolean selectingNearby;
    /** Identity hashes ticked in Nearby, cleared whenever the mode ends. */
    private final Set<String> selectedNearby = new LinkedHashSet<String>();
    private boolean pendingEnable;
    /** True between flipping the switch on and the mesh reporting itself online or failed. */
    private boolean starting;
    private long startingSinceMillis;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        SidleApp app = SidleApp.get(this);
        if (app.fatalError() != null) {
            showFatal(app.fatalError());
            return;
        }
        controller = app.controller();
        battery = new AndroidBattery(this);
        prefs = getSharedPreferences("sidle.settings", MODE_PRIVATE);
        controller.addListener(this);
        setContentView(buildUi());
        updateState();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (controller != null) {
            controller.setUiVisible(true);
            controller.addListener(this);
            updateState();
            handler.removeCallbacks(ticker);
            handler.post(ticker);
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        if (controller != null) {
            controller.setUiVisible(false);
            controller.removeListener(this);
        }
        handler.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        if (controller != null) {
            controller.removeListener(this);
        }
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    private void showFatal(String message) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(this, 24), UiKit.dp(this, 48),
                UiKit.dp(this, 24), UiKit.dp(this, 24));
        root.setBackgroundColor(UiKit.color(this, R.color.fn_background));
        TextView title = UiKit.text(this, "Sidle couldn't start", 26f,
                UiKit.color(this, R.color.fn_text), true);
        root.addView(title);
        TextView detail = UiKit.text(this, message, 15f,
                UiKit.color(this, R.color.fn_muted), false);
        detail.setPadding(0, UiKit.dp(this, 14), 0, 0);
        detail.setTextIsSelectable(true);
        root.addView(detail);

        Button copy = UiKit.button(this, getString(R.string.copy_details), false);
        copy.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                ClipboardManager clipboard =
                        (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                clipboard.setPrimaryClip(ClipData.newPlainText(
                        getString(R.string.startup_failure_clip), detail.getText()));
                copy.setText(R.string.copied);
            }
        });
        root.addView(copy);

        Button selfTest = UiKit.button(this, getString(R.string.run_device_diagnostics), true);
        selfTest.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View view) {
                detail.setText(Diagnostics.report(MainActivity.this));
            }
        });
        root.addView(selfTest);
        TextView help = UiKit.text(this, getString(R.string.startup_help), 14f,
                UiKit.color(this, R.color.fn_warning), false);
        help.setPadding(0, UiKit.dp(this, 20), 0, 0);
        root.addView(help);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(UiKit.color(this, R.color.fn_background));
        scroll.addView(root);
        SafeArea.apply(this, scroll);
        setContentView(scroll);
    }

    private View buildUi() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(UiKit.color(this, R.color.fn_background));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(UiKit.dp(this, 20), UiKit.dp(this, 22),
                UiKit.dp(this, 20), UiKit.dp(this, 36));
        scroll.addView(root, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout header = UiKit.row(this);
        LinearLayout headerText = new LinearLayout(this);
        headerText.setOrientation(LinearLayout.VERTICAL);
        headerText.addView(UiKit.wordmark(this, "Sidle"));
        TextView subtitle = UiKit.text(this, "Nearby. Private. Encrypted.",
                12.5f, UiKit.color(this, R.color.fn_muted), false);
        subtitle.setPadding(0, UiKit.dp(this, 2), 0, 0);
        headerText.addView(subtitle);
        header.addView(headerText, UiKit.weighted());
        TextView badge = UiKit.chip(this, "BLE mesh");
        header.addView(badge);
        root.addView(header);
        root.addView(UiKit.space(this, 16));

        LinearLayout nearbyCard = UiKit.card(this);
        LinearLayout nearbyHeader = UiKit.row(this);
        LinearLayout nearbyTitles = new LinearLayout(this);
        nearbyTitles.setOrientation(LinearLayout.VERTICAL);
        nearbyTitles.addView(UiKit.heading(this, "Nearby mode"));
        nearbyTitles.addView(UiKit.text(this, "Discover and relay without a server",
                13f, UiKit.color(this, R.color.fn_muted), false));
        nearbyHeader.addView(nearbyTitles, UiKit.weighted());
        onlineSwitch = new Switch(this);
        onlineSwitch.setShowText(false);
        onlineSwitch.setOnCheckedChangeListener((button, checked) -> onToggleOnline(checked));
        nearbyHeader.addView(onlineSwitch);
        nearbyCard.addView(nearbyHeader);
        statusText = UiKit.text(this, "", 14f, UiKit.color(this, R.color.fn_accent), false);
        statusText.setPadding(0, UiKit.dp(this, 8), 0, 0);
        nearbyCard.addView(statusText);
        metricsText = UiKit.text(this, "", 13f, UiKit.color(this, R.color.fn_muted), false);
        metricsText.setPadding(0, UiKit.dp(this, 6), 0, 0);
        nearbyCard.addView(metricsText);
        root.addView(nearbyCard);

        LinearLayout guardCard = UiKit.card(this);
        guardCard.addView(UiKit.heading(this, "Driving guard"));
        drivingText = UiKit.text(this, "", 13f, UiKit.color(this, R.color.fn_muted), false);
        drivingText.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 8));
        guardCard.addView(drivingText);
        drivingCheck = new CheckBox(this);
        drivingCheck.setText(R.string.driving_switch);
        drivingCheck.setTextColor(UiKit.color(this, R.color.fn_text));
        drivingCheck.setOnCheckedChangeListener((button, checked) -> {
            if (controller != null) {
                controller.setManualDriving(checked);
            }
        });
        guardCard.addView(drivingCheck);
        root.addView(guardCard);

        LinearLayout peersCard = UiKit.card(this);
        LinearLayout peersHeader = UiKit.row(this);
        LinearLayout peersTitles = new LinearLayout(this);
        peersTitles.setOrientation(LinearLayout.VERTICAL);
        peersTitles.addView(UiKit.heading(this, "Nearby people"));
        peersTitles.addView(UiKit.text(this,
                "Identity is a short hash. Exact location is never shown or transmitted.",
                13f, UiKit.color(this, R.color.fn_muted), false));
        peersHeader.addView(peersTitles, UiKit.weighted());
        Button select = UiKit.button(this, getString(R.string.select_people), false);
        select.setOnClickListener(view -> setSelectingNearby(!selectingNearby));
        peersHeader.addView(select);
        peersCard.addView(peersHeader);

        selectionBar = new LinearLayout(this);
        selectionBar.setOrientation(LinearLayout.VERTICAL);
        selectionBar.setPadding(0, UiKit.dp(this, 8), 0, 0);
        selectionBar.setVisibility(View.GONE);
        selectionSummary = UiKit.text(this, "", 13f,
                UiKit.color(this, R.color.fn_accent), false);
        selectionBar.addView(selectionSummary);
        LinearLayout selectionTop = UiKit.row(this);
        Button selectionRoom = UiKit.button(this, getString(R.string.selection_room), true);
        selectionRoom.setOnClickListener(view -> createRoomFromSelection());
        selectionTop.addView(selectionRoom);
        Button selectionPrivate = UiKit.button(this, getString(R.string.selection_private_chat),
                false);
        selectionPrivate.setOnClickListener(view -> createPrivateChatFromSelection());
        LinearLayout.LayoutParams selectionPrivateParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        selectionPrivateParams.leftMargin = UiKit.dp(this, 6);
        selectionTop.addView(selectionPrivate, selectionPrivateParams);
        Button selectionGroup = UiKit.button(this, getString(R.string.selection_group), false);
        selectionGroup.setOnClickListener(view -> saveSelectionAsGroup());
        LinearLayout.LayoutParams selectionGroupParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        selectionGroupParams.leftMargin = UiKit.dp(this, 6);
        selectionTop.addView(selectionGroup, selectionGroupParams);
        selectionBar.addView(selectionTop);
        LinearLayout selectionBottom = UiKit.row(this);
        Button selectionInvite = UiKit.button(this, getString(R.string.selection_invite), false);
        selectionInvite.setOnClickListener(view -> inviteSelectionToRoom());
        selectionBottom.addView(selectionInvite);
        Button selectionCancel = UiKit.button(this, getString(R.string.cancel), false);
        selectionCancel.setOnClickListener(view -> {
            selectedNearby.clear();
            setSelectingNearby(false);
        });
        LinearLayout.LayoutParams selectionCancelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        selectionCancelParams.leftMargin = UiKit.dp(this, 6);
        selectionBottom.addView(selectionCancel, selectionCancelParams);
        selectionBar.addView(selectionBottom);
        peersCard.addView(selectionBar);

        nearbyContainer = new LinearLayout(this);
        nearbyContainer.setOrientation(LinearLayout.VERTICAL);
        nearbyContainer.setPadding(0, UiKit.dp(this, 8), 0, 0);
        peersCard.addView(nearbyContainer);
        root.addView(peersCard);

        LinearLayout conversationsCard = UiKit.card(this);
        conversationsCard.addView(UiKit.heading(this, "Conversations"));
        Button newRoom = UiKit.button(this, getString(R.string.new_room), false);
        newRoom.setOnClickListener(view -> promptNewRoom());
        LinearLayout.LayoutParams newRoomParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        newRoomParams.topMargin = UiKit.dp(this, 4);
        conversationsCard.addView(newRoom, newRoomParams);
        // The two things a conversation can be, said once, where both of them start.
        conversationsCard.addView(UiKit.text(this, getString(R.string.rooms_note), 12f,
                UiKit.color(this, R.color.fn_muted), false));

        conversationsContainer = new LinearLayout(this);
        conversationsContainer.setOrientation(LinearLayout.VERTICAL);
        conversationsContainer.setPadding(0, UiKit.dp(this, 8), 0, 0);
        conversationsCard.addView(conversationsContainer);
        root.addView(conversationsCard);

        LinearLayout interestsCard = UiKit.card(this);
        interestsCard.addView(UiKit.heading(this, "Your interests"));
        interestsCard.addView(UiKit.text(this,
                "Shared only with directly connected peers. Up to 12 short labels.",
                13f, UiKit.color(this, R.color.fn_muted), false));
        interestContainer = new LinearLayout(this);
        interestContainer.setOrientation(LinearLayout.VERTICAL);
        interestContainer.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 6));
        interestsCard.addView(interestContainer);

        LinearLayout interestRow = UiKit.row(this);
        interestInput = new EditText(this);
        interestInput.setHint("e.g. cycling");
        interestInput.setSingleLine(true);
        interestInput.setTextSize(15f);
        interestInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        interestInput.setTextColor(UiKit.color(this, R.color.fn_text));
        interestInput.setHintTextColor(UiKit.color(this, R.color.fn_muted));
        interestRow.addView(interestInput, UiKit.weighted());
        android.widget.Button addInterest = UiKit.button(this, "Add", true);
        addInterest.setOnClickListener(view -> addInterest());
        LinearLayout.LayoutParams addParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        addParams.leftMargin = UiKit.dp(this, 8);
        interestRow.addView(addInterest, addParams);
        interestsCard.addView(interestRow);
        root.addView(interestsCard);

        LinearLayout diagnosticsCard = UiKit.card(this);
        diagnosticsCard.addView(UiKit.heading(this, "Diagnostics"));
        diagnosticsText = UiKit.text(this, "", 12f,
                UiKit.color(this, R.color.fn_muted), false);
        diagnosticsText.setPadding(0, UiKit.dp(this, 6), 0, 0);
        diagnosticsText.setTypeface(android.graphics.Typeface.MONOSPACE);
        diagnosticsCard.addView(diagnosticsText);
        root.addView(diagnosticsCard);

        LinearLayout backupCard = UiKit.card(this);
        backupCard.addView(UiKit.heading(this, getString(R.string.backup_heading)));
        backupCard.addView(UiKit.text(this, getString(R.string.backup_note), 13f,
                UiKit.color(this, R.color.fn_muted), false));
        LinearLayout backupRow = UiKit.row(this);
        backupRow.setPadding(0, UiKit.dp(this, 8), 0, 0);
        Button export = UiKit.button(this, getString(R.string.export_backup), false);
        export.setOnClickListener(view -> askExport());
        backupRow.addView(export);
        Button restore = UiKit.button(this, getString(R.string.restore_backup), false);
        restore.setOnClickListener(view -> askRestore());
        LinearLayout.LayoutParams restoreParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        restoreParams.leftMargin = UiKit.dp(this, 8);
        backupRow.addView(restore, restoreParams);
        backupCard.addView(backupRow);
        root.addView(backupCard);

        // Who this phone is, said in the one place a person can also decide how to be called. The name is
        // a claim like any other phone's, and the footer underneath always keeps the hash: a name is a
        // courtesy, the hash is the identity.
        LinearLayout youCard = UiKit.card(this);
        youCard.addView(UiKit.heading(this, getString(R.string.you_heading)));
        nameLine = UiKit.text(this, "", 15f, UiKit.color(this, R.color.fn_text), true);
        youCard.addView(nameLine);
        youCard.addView(UiKit.text(this, getString(R.string.you_note), 13f,
                UiKit.color(this, R.color.fn_muted), false));
        LinearLayout nameRow = UiKit.row(this);
        nameRow.setPadding(0, UiKit.dp(this, 8), 0, 0);
        Button setName = UiKit.button(this, getString(R.string.name_button), false);
        setName.setOnClickListener(view -> askName());
        nameRow.addView(setName);
        youCard.addView(nameRow);

        // The portrait is the one thing on this phone that travels as bytes, so it is the one thing that
        // says whether it left, and offers the two ways to take it back.
        LinearLayout photoRow = UiKit.row(this);
        photoRow.setPadding(0, UiKit.dp(this, 12), 0, 0);
        myPhotoView = new ImageView(this);
        myPhotoView.setScaleType(ImageView.ScaleType.CENTER_CROP);
        int thumb = UiKit.profileSize(this);
        LinearLayout.LayoutParams thumbParams = new LinearLayout.LayoutParams(thumb, thumb);
        myPhotoView.setLayoutParams(thumbParams);
        myPhotoView.setBackground(UiKit.rounded(this, UiKit.color(this, R.color.fn_surface), 12,
                UiKit.color(this, R.color.fn_border)));
        myPhotoView.setVisibility(View.GONE);
        photoRow.addView(myPhotoView);
        LinearLayout photoColumn = new LinearLayout(this);
        photoColumn.setOrientation(LinearLayout.VERTICAL);
        photoColumn.setPadding(UiKit.dp(this, 12), 0, 0, 0);
        myPhotoLine = UiKit.text(this, "", 13f, UiKit.color(this, R.color.fn_muted), false);
        photoColumn.addView(myPhotoLine);
        LinearLayout photoButtons = UiKit.row(this);
        Button choosePhoto = UiKit.button(this, getString(R.string.photo_choose), false);
        choosePhoto.setOnClickListener(view -> askPhoto());
        photoButtons.addView(choosePhoto);
        myPhotoRemove = UiKit.button(this, getString(R.string.photo_remove), false);
        myPhotoRemove.setOnClickListener(view -> {
            controller.clearMyPhoto();
            updateState();
        });
        LinearLayout.LayoutParams removeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        removeParams.leftMargin = UiKit.dp(this, 6);
        photoButtons.addView(myPhotoRemove, removeParams);
        photoColumn.addView(photoButtons);
        photoRow.addView(photoColumn, UiKit.weighted());
        youCard.addView(photoRow);
        root.addView(youCard);

        identityFooter = UiKit.text(this, "", 12f,
                UiKit.color(this, R.color.fn_muted), false);
        identityFooter.setGravity(Gravity.CENTER);
        identityFooter.setPadding(0, UiKit.dp(this, 4), 0, 0);
        root.addView(identityFooter);

        // Above the status bar and, at the other end, above the navigation bar.
        SafeArea.apply(this, scroll);
        return scroll;
    }

    private void onToggleOnline(boolean checked) {
        if (controller == null) {
            return;
        }
        Log.i(TAG, "nearby switch " + (checked ? "on" : "off") + " (online="
                + controller.isOnline() + ")");
        if (!checked) {
            pendingEnable = false;
            starting = false;
            controller.stop();
            controller.clearFailure();
            MeshService.stop(this);
            updateState();
            return;
        }
        if (!prefs.getBoolean("disclosure_accepted", false)) {
            showDisclosure();
            return;
        }
        enableNearby();
    }

    private void showDisclosure() {
        new AlertDialog.Builder(this)
                .setTitle("Before Nearby mode")
                .setMessage("Sidle uses Bluetooth to discover nearby phones and exchange "
                        + "encrypted messages through them.\n\n"
                        + "Optional precise location is read only for your speed, so messaging "
                        + "and relaying pause while you drive. Coordinates are never stored, "
                        + "logged, or transmitted. No account or cloud server is used.\n\n"
                        + "You can turn Nearby mode off at any time.")
                .setNegativeButton("Not now", (dialog, which) -> {
                    onlineSwitch.setChecked(false);
                })
                .setPositiveButton("Continue", (dialog, which) -> {
                    prefs.edit().putBoolean("disclosure_accepted", true).apply();
                    enableNearby();
                })
                .setOnCancelListener(dialog -> onlineSwitch.setChecked(false))
                .show();
    }

    private void enableNearby() {
        if (!BleMesh.hasPermissions(this)) {
            Log.i(TAG, "nearby switch on: Bluetooth permission missing, asking");
            pendingEnable = true;
            requestBlePermissions();
            return;
        }
        pendingEnable = false;
        starting = true;
        startingSinceMillis = System.currentTimeMillis();
        Log.i(TAG, "nearby switch on: starting mesh service");
        statusText.setText(R.string.status_starting);
        try {
            MeshService.start(this);
        } catch (RuntimeException refused) {
            // startForegroundService can be refused outright (background start restrictions,
            // service type mismatch). Say so instead of leaving a switch that snapped back.
            starting = false;
            Log.e(TAG, "mesh service refused to start", refused);
            controller.onFailure("Nearby mode could not start the background service: "
                    + refused.getClass().getSimpleName());
            updateState();
            return;
        }
        maybeRequestLocation();
    }

    private void requestBlePermissions() {
        ArrayList<String> permissions = new ArrayList<String>();
        if (Build.VERSION.SDK_INT >= 31) {
            permissions.add(Manifest.permission.BLUETOOTH_SCAN);
            permissions.add(Manifest.permission.BLUETOOTH_ADVERTISE);
            permissions.add(Manifest.permission.BLUETOOTH_CONNECT);
        } else {
            permissions.add(Manifest.permission.ACCESS_FINE_LOCATION);
        }
        if (Build.VERSION.SDK_INT >= 33) {
            permissions.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        requestPermissions(permissions.toArray(new String[0]), RC_BLE);
    }

    private void maybeRequestLocation() {
        if (Build.VERSION.SDK_INT < 31) {
            return;
        }
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED) {
            controller.refreshLocationPermission();
            return;
        }
        if (prefs.getBoolean("location_asked", false)) {
            return;
        }
        prefs.edit().putBoolean("location_asked", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("Automatic driving guard")
                .setMessage("Allow precise location so Sidle can read your speed and pause "
                        + "messaging and relaying while you drive? Sidle never stores or "
                        + "transmits coordinates. If you decline, use the manual driving switch.")
                .setNegativeButton("Not now", null)
                .setPositiveButton("Allow", (dialog, which) -> requestPermissions(
                        new String[]{Manifest.permission.ACCESS_FINE_LOCATION}, RC_LOCATION))
                .show();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions,
                                           int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == RC_BLE) {
            if (BleMesh.hasPermissions(this)) {
                if (pendingEnable) {
                    enableNearby();
                }
                updateState();
            } else {
                pendingEnable = false;
                starting = false;
                Log.w(TAG, "nearby switch on: Bluetooth permission denied");
                // Retained by the controller so the 2 s redraw cannot replace it with
                // "Nearby mode is off" before the user has read it.
                controller.onFailure("Nearby mode needs the Nearby devices permission. "
                        + "Turn the switch off and on to ask again, or allow Nearby devices for "
                        + "Sidle in Settings > Apps > Permissions.");
                updateState();
            }
        } else if (requestCode == RC_LOCATION) {
            controller.refreshLocationPermission();
            updateState();
        }
    }

    /**
     * Asks for a name, signs it and publishes it.
     *
     * <p>The dialog carries the whole rule: the reason a name was refused is shown as it is, because the
     * same refusal would come back from every phone that received it. Nothing is published until the
     * phone has signed it, and the hash is never replaced anywhere that decides anything.
     */
    private void askName() {
        if (controller == null) {
            return;
        }
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(R.string.name_hint);
        input.setText(controller.myName());
        input.setSelection(input.getText().length());
        new AlertDialog.Builder(this)
                .setTitle(R.string.name_title)
                .setMessage(R.string.name_note)
                .setView(input)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.name_save, (dialog, which) -> {
                    try {
                        controller.setMyName(input.getText().toString());
                    } catch (RuntimeException refused) {
                        Toast.makeText(this, refused.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    private void addInterest() {
        String value = interestInput.getText().toString().trim();
        if (value.isEmpty()) {
            return;
        }
        try {
            controller.addInterest(value);
            interestInput.getText().clear();
        } catch (RuntimeException failure) {
            Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
        }
    }

    private void updateState() {
        if (controller == null || onlineSwitch == null) {
            return;
        }
        boolean online = controller.isOnline();
        if (starting) {
            if (controller.failure() != null) {
                // A recorded failure is authoritative: stop pretending the start is in flight.
                starting = false;
            } else if (online) {
                starting = false;
            } else if (System.currentTimeMillis() - startingSinceMillis
                    > START_CONFIRM_TIMEOUT_MS) {
                // Off and never confirmed: report that rather than silently snapping the switch
                // back, which is the "it bounces back to off" symptom with no explanation.
                starting = false;
                if (controller.failure() == null) {
                    controller.onFailure("Nearby mode did not start within 15 seconds. "
                            + "Check that Bluetooth is on, Nearby devices permission is granted, "
                            + "and the phone is not blocking foreground services.");
                }
            }
        }
        // The switch follows intent while a start is in flight, and reality afterwards. Without
        // this the 2 s redraw below flipped it back off during the first second of every start.
        onlineSwitch.setOnCheckedChangeListener(null);
        onlineSwitch.setChecked(online || starting);
        onlineSwitch.setOnCheckedChangeListener((button, checked) -> onToggleOnline(checked));

        String failure = online ? null : controller.failure();
        if (failure == null && starting && !online) {
            statusText.setText(R.string.status_starting);
            statusText.setTextColor(UiKit.color(this, R.color.fn_muted));
        } else if (failure != null) {
            // Say why, instead of letting the switch look like it turned itself off.
            statusText.setText(failure);
            statusText.setTextColor(UiKit.color(this, R.color.fn_warning));
        } else {
            statusText.setText(controller.status());
            statusText.setTextColor(UiKit.color(this,
                    online ? R.color.fn_accent : R.color.fn_muted));
        }

        List<MeshController.NearbyPeer> peers = controller.nearbyPeers();
        int fresh = 0;
        for (MeshController.NearbyPeer peer : peers) {
            if (!peer.stale) {
                fresh++;
            }
        }
        int queued = controller.pendingEnvelopeCount();
        int relays = controller.relayQueueSize();
        metricsText.setText(getString(R.string.metrics_line,
                getResources().getQuantityString(R.plurals.fresh_peers, fresh, fresh),
                getResources().getQuantityString(R.plurals.relays_queued, relays, relays),
                getResources().getQuantityString(R.plurals.queued_envelopes, queued, queued),
                batteryLabel()));

        boolean driving = controller.isDriving();
        if (driving) {
            drivingText.setText(R.string.driving_active);
            drivingText.setTextColor(UiKit.color(this, R.color.fn_warning));
        } else if (controller.isSpeedAvailable()) {
            Double speed = controller.currentSpeedMps();
            drivingText.setText(getString(R.string.driving_speed,
                    String.format(java.util.Locale.US, "%.1f", speed == null ? 0.0 : speed)));
            drivingText.setTextColor(UiKit.color(this, R.color.fn_muted));
        } else {
            drivingText.setText(R.string.driving_manual_only);
            drivingText.setTextColor(UiKit.color(this, R.color.fn_warning));
        }

        drivingCheck.setOnCheckedChangeListener(null);
        drivingCheck.setChecked(controller.isManualDriving());
        drivingCheck.setOnCheckedChangeListener((button, checked) ->
                controller.setManualDriving(checked));

        renderNearby(peers);
        renderConversations();
        renderInterests();
        renderMyPhoto();
        renderDiagnostics(online);

        String myName = controller.myName();
        nameLine.setText(myName.isEmpty()
                ? getString(R.string.you_unnamed, SidleApp.get(this).vault().shortId())
                : getString(R.string.you_named, myName, SidleApp.get(this).vault().shortId()));
        identityFooter.setText(getString(R.string.identity_footer,
                SidleApp.get(this).vault().shortId()));
    }

    private String batteryLabel() {
        return UiText.battery(battery.levelFraction(), battery.timeToEmptyMinutes());
    }

    private void renderNearby(List<MeshController.NearbyPeer> peers) {
        nearbyContainer.removeAllViews();
        if (peers.isEmpty()) {
            nearbyContainer.addView(UiKit.text(this, UiText.emptyNearby(controller.isOnline()),
                    14f, UiKit.color(this, R.color.fn_muted), false));
            return;
        }
        for (int index = 0; index < peers.size(); index++) {
            MeshController.NearbyPeer peer = peers.get(index);
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 9), 0, UiKit.dp(this, 9));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            String title = controller.displayName(peer.identityHash);
            TextView id = UiKit.text(this, title, 15f,
                    UiKit.color(this, R.color.fn_text), true);
            labels.addView(id);
            String meta = UiText.meta(peer.direct, !peer.direct && !peer.hasPublicKey,
                    peer.distanceLabel(), peer.freshnessLabel(), peer.interestCount);
            TextView metaView = UiKit.text(this, meta, 12f,
                    UiKit.color(this, R.color.fn_muted), false);
            labels.addView(metaView);
            String shared = UiText.shared(peer.matches);
            if (!shared.isEmpty()) {
                TextView match = UiKit.text(this, shared, 12f,
                        UiKit.color(this, R.color.fn_accent), false);
                match.setPadding(0, UiKit.dp(this, 2), 0, 0);
                labels.addView(match);
            }
            // One sentence for the whole row: without it a screen reader reads a bare name and the
            // facts underneath it are reachable only by swiping through three separate lines.
            labels.setContentDescription(UiText.rowDescription(title, meta, shared, false));
            row.addView(labels, UiKit.weighted());
            if (selectingNearby) {
                // In this mode the row is a tick, not a door: the same tap must not do both.
                CheckBox tick = new CheckBox(this);
                tick.setChecked(selectedNearby.contains(peer.identityHash));
                tick.setContentDescription(getString(R.string.selection_tick, peer.identityHash));
                tick.setOnCheckedChangeListener((button, checked) -> {
                    if (checked) {
                        selectedNearby.add(peer.identityHash);
                    } else {
                        selectedNearby.remove(peer.identityHash);
                    }
                    updateSelectionSummary();
                });
                row.addView(tick);
            } else {
                Button info = UiKit.button(this, getString(R.string.peer_info), false);
                info.setContentDescription(getString(R.string.info_about, title));
                info.setOnClickListener(view -> showPeerSheet(peer.identityHash));
                row.addView(info);
                if (peer.hasPublicKey) {
                    Button chat = UiKit.button(this, getString(R.string.chat), false);
                    chat.setContentDescription(getString(R.string.chat_with, title));
                    chat.setOnClickListener(view -> openChat(peer.identityHash));
                    LinearLayout.LayoutParams chatParams = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT);
                    chatParams.leftMargin = UiKit.dp(this, 6);
                    row.addView(chat, chatParams);
                }
            }
            nearbyContainer.addView(row);
            if (index < peers.size() - 1) {
                View divider = new View(this);
                divider.setBackgroundColor(UiKit.color(this, R.color.fn_border));
                LinearLayout.LayoutParams dividerParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 1));
                dividerParams.topMargin = UiKit.dp(this, 3);
                divider.setLayoutParams(dividerParams);
                nearbyContainer.addView(divider);
            }
        }
    }

    private void renderConversations() {
        conversationsContainer.removeAllViews();
        addOpenRoomRow();
        addAvailableRoomRows();
        addRoomRows();
        List<PeerProfile> profiles = controller.knownProfiles();
        boolean any = false;
        for (PeerProfile profile : profiles) {
            MessageRecord latest = SidleApp.get(this).store()
                    .latestMessageWith(profile.identityHash());
            if (latest == null) {
                continue;
            }
            any = true;
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 8), 0, UiKit.dp(this, 8));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(UiKit.text(this, controller.displayName(profile.identityHash()), 15f,
                    UiKit.color(this, R.color.fn_text), true));
            String preview = (latest.incoming() ? "" : "You: ") + latest.text();
            if (preview.length() > 64) {
                preview = preview.substring(0, 61) + "...";
            }
            labels.addView(UiKit.text(this, preview + " · " + UiKit.clock(latest.createdAtMillis()),
                    12f, UiKit.color(this, R.color.fn_muted), false));
            row.addView(labels, UiKit.weighted());
            if (profile.hasPublicKey()) {
                android.widget.Button open = UiKit.button(this, "Open", false);
                open.setOnClickListener(view -> openChat(profile.identityHash()));
                row.addView(open);
            }
            conversationsContainer.addView(row);
        }
        if (!any) {
            conversationsContainer.addView(UiKit.text(this,
                    getString(R.string.no_conversations),
                    14f, UiKit.color(this, R.color.fn_muted), false));
        }
        addBlockedRows();
        addGroupRows();
    }

    // ---- groups: a local shortlist, never announced ----

    /**
     * Lists the groups this phone keeps.
     *
     * <p>A group is a local list of identity hashes with a name on it. It is not a room, not a broadcast
     * and not something other phones can see; it exists so that inviting the same six people is one tap.
     * The row says how many people are in it because that count is the whole promise of the feature.
     */
    private void addGroupRows() {
        List<AffinityGroup> groups = controller.affinityGroups();
        if (groups.isEmpty()) {
            return;
        }
        conversationsContainer.addView(UiKit.text(this, getString(R.string.groups_heading), 13f,
                UiKit.color(this, R.color.fn_text), true));
        for (final AffinityGroup group : groups) {
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 4));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(UiKit.text(this, group.name(), 14f,
                    UiKit.color(this, R.color.fn_text), true));
            labels.addView(UiKit.text(this,
                    getResources().getQuantityString(R.plurals.group_people, group.size(),
                            group.size()),
                    11f, UiKit.color(this, R.color.fn_muted), false));
            row.addView(labels, UiKit.weighted());
            Button invite = UiKit.button(this, getString(R.string.group_invite), false);
            invite.setOnClickListener(view -> pickRoomForGroup(group));
            row.addView(invite);
            Button remove = UiKit.button(this, getString(R.string.group_remove), false);
            remove.setOnClickListener(view -> confirmRemoveGroup(group));
            LinearLayout.LayoutParams removeParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            removeParams.leftMargin = UiKit.dp(this, 6);
            row.addView(remove, removeParams);
            conversationsContainer.addView(row);
        }
    }

    /** Asks which room, then invites the group to it in one action. */
    private void pickRoomForGroup(final AffinityGroup group) {
        String self = SidleApp.get(this).vault().identityHash();
        final ArrayList<String> ids = new ArrayList<String>();
        ArrayList<String> titles = new ArrayList<String>();
        for (RoomRecord room : controller.rooms()) {
            if (room.isMember(self)) {
                ids.add(room.id());
                titles.add(room.title());
            }
        }
        if (ids.isEmpty()) {
            Toast.makeText(this, getString(R.string.group_no_room), Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(getString(R.string.group_pick_room, group.name()))
                .setItems(titles.toArray(new String[0]), (dialog, which) -> {
                    try {
                        int sent = controller.inviteGroupToRoom(ids.get(which), group.id());
                        Toast.makeText(this, getString(R.string.group_invited, sent),
                                Toast.LENGTH_LONG).show();
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                    updateState();
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    private void confirmRemoveGroup(final AffinityGroup group) {
        new AlertDialog.Builder(this)
                .setTitle(R.string.group_remove_title)
                .setMessage(getString(R.string.group_remove_note, group.name()))
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.group_remove, (dialog, which) -> {
                    controller.removeAffinityGroup(group.id());
                    updateState();
                })
                .show();
    }

    // ---- selecting people ----

    private void setSelectingNearby(boolean selecting) {
        selectingNearby = selecting;
        if (!selecting) {
            selectedNearby.clear();
        }
        if (selectionBar != null) {
            selectionBar.setVisibility(selecting ? View.VISIBLE : View.GONE);
        }
        updateSelectionSummary();
        updateState();
    }

    private void updateSelectionSummary() {
        if (selectionSummary == null) {
            return;
        }
        selectionSummary.setText(getResources().getQuantityString(R.plurals.selection_count,
                selectedNearby.size(), selectedNearby.size()));
    }

    /** Names a room, creates it and invites everybody ticked. */
    /**
     * A room somebody else announced, with a way in.
     *
     * <p>The list is what this phone heard recently, not a subscription: a room whose members have all
     * gone quiet drops off after a quarter of an hour, and the same room announced by five people is
     * one line with the newest name.
     */
    private void addAvailableRoomRows() {
        List<RoomDirectory.Entry> offered = controller.availableRooms();
        if (offered.isEmpty()) {
            return;
        }
        conversationsContainer.addView(UiKit.text(this, getString(R.string.rooms_in_range), 13f,
                UiKit.color(this, R.color.fn_text), true));
        conversationsContainer.addView(UiKit.text(this,
                getString(R.string.rooms_in_range_note), 12f,
                UiKit.color(this, R.color.fn_muted), false));
        for (final RoomDirectory.Entry entry : offered) {
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 4));
            LinearLayout labels = new LinearLayout(this);
            labels.setOrientation(LinearLayout.VERTICAL);
            labels.addView(UiKit.text(this, entry.name(), 15f,
                    UiKit.color(this, R.color.fn_text), true));
            labels.addView(UiKit.text(this, getString(R.string.room_announced_by,
                    controller.displayName(entry.fromId()), UiKit.clock(entry.seenAtMillis())),
                    12f, UiKit.color(this, R.color.fn_muted), false));
            row.addView(labels, UiKit.weighted());
            Button join = UiKit.button(this, getString(R.string.join), false);
            join.setOnClickListener(view -> {
                try {
                    controller.joinRoom(entry.id(), entry.name(), entry.fromId());
                    openRoom(entry.id());
                } catch (RuntimeException failure) {
                    Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                }
            });
            row.addView(join);
            conversationsContainer.addView(row);
        }
    }

    /** A private chat: two people, an invitation, an answer, a key. Exactly one person is selected. */
    private void createPrivateChatFromSelection() {
        if (selectedNearby.size() != 1) {
            Toast.makeText(this, R.string.selection_private_one, Toast.LENGTH_SHORT).show();
            return;
        }
        final String peerId = selectedNearby.iterator().next();
        try {
            String roomId = controller.createPrivateChat(controller.displayName(peerId), peerId);
            setSelectingNearby(false);
            Toast.makeText(this, getString(R.string.selection_private_sent), Toast.LENGTH_LONG)
                    .show();
            openRoom(roomId);
        } catch (RuntimeException failure) {
            Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void createRoomFromSelection() {
        if (selectedNearby.isEmpty()) {
            Toast.makeText(this, R.string.selection_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        EditText name = new EditText(this);
        name.setHint(R.string.room_name_hint);
        name.setSingleLine(true);
        name.setTextSize(15f);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        new AlertDialog.Builder(this)
                .setTitle(R.string.selection_room_title)
                .setView(name)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.create, (dialog, which) -> {
                    try {
                        String roomId = controller.createRoom(name.getText().toString().trim());
                        int sent = inviteAll(roomId);
                        setSelectingNearby(false);
                        Toast.makeText(this, getString(R.string.selection_room_created, sent),
                                Toast.LENGTH_LONG).show();
                        openRoom(roomId);
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }

    /** Invites everybody ticked to a room that already exists. */
    private void inviteSelectionToRoom() {
        if (selectedNearby.isEmpty()) {
            Toast.makeText(this, R.string.selection_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        String self = SidleApp.get(this).vault().identityHash();
        final ArrayList<String> ids = new ArrayList<String>();
        ArrayList<String> titles = new ArrayList<String>();
        for (RoomRecord room : controller.rooms()) {
            if (room.isMember(self)) {
                ids.add(room.id());
                titles.add(room.title());
            }
        }
        if (ids.isEmpty()) {
            Toast.makeText(this, getString(R.string.group_no_room), Toast.LENGTH_LONG).show();
            return;
        }
        new AlertDialog.Builder(this)
                .setTitle(R.string.selection_invite_title)
                .setItems(titles.toArray(new String[0]), (dialog, which) -> {
                    try {
                        int sent = inviteAll(ids.get(which));
                        setSelectingNearby(false);
                        Toast.makeText(this, getString(R.string.selection_invited, sent),
                                Toast.LENGTH_LONG).show();
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .setNegativeButton(R.string.cancel, null)
                .show();
    }

    /** Invites every ticked phone, counting the ones that could be invited. */
    private int inviteAll(String roomId) {
        int sent = 0;
        for (String peer : new ArrayList<String>(selectedNearby)) {
            try {
                controller.inviteToRoom(roomId, peer);
                sent++;
            } catch (RuntimeException refused) {
                Log.w(TAG, "Could not invite a selected phone", refused);
            }
        }
        return sent;
    }

    /** Names a group and saves the ticks under it. Local only: nothing is sent by saving. */
    private void saveSelectionAsGroup() {
        if (selectedNearby.isEmpty()) {
            Toast.makeText(this, R.string.selection_empty, Toast.LENGTH_SHORT).show();
            return;
        }
        EditText name = new EditText(this);
        name.setHint(R.string.group_name_hint);
        name.setSingleLine(true);
        name.setTextSize(15f);
        name.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        new AlertDialog.Builder(this)
                .setTitle(R.string.selection_group_title)
                .setView(name)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.selection_group_save, (dialog, which) -> {
                    try {
                        controller.createAffinityGroup(name.getText().toString().trim(),
                                new ArrayList<String>(selectedNearby));
                        setSelectingNearby(false);
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                })
                .show();
    }


    /**
     * Phones this one refuses. They stay listed so unblocking never requires remembering a hash:
     * a block that cannot be undone from the screen is a trap, not a setting.
     */
    private void addBlockedRows() {
        Set<String> blocked = controller.blocked();
        if (blocked.isEmpty()) {
            return;
        }
        conversationsContainer.addView(UiKit.text(this, getString(R.string.blocked_heading), 13f,
                UiKit.color(this, R.color.fn_warning), true));
        for (String id : blocked) {
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 4), 0, UiKit.dp(this, 4));
            row.addView(UiKit.text(this, controller.displayName(id), 14f,
                    UiKit.color(this, R.color.fn_muted), false), UiKit.weighted());
            Button unblock = UiKit.button(this, getString(R.string.unblock), false);
            unblock.setOnClickListener(view -> {
                controller.unblock(id);
                updateState();
            });
            row.addView(unblock);
            conversationsContainer.addView(row);
        }
    }

    // ---- one person's sheet: their name, their hash, their photo, and the two ways to answer ----

    /**
     * What one phone is, in one place.
     *
     * <p>The sheet is where a photo is asked for and where a request for this phone's own photo is
     * answered, so the two permissions are side by side and neither is implied: holding a profile is not
     * permission to see a photo, and having a photo is not permission to send it.
     */
    private void showPeerSheet(final String peerId) {
        final PeerProfile profile = controller.profile(peerId);
        final AlertDialog[] holder = new AlertDialog[1];
        final String name = controller.displayName(peerId);
        final byte[] photo = controller.photoOf(peerId);
        final String digest = profile == null ? "" : profile.photoDigest();
        final boolean blocked = controller.blocked().contains(peerId);

        ScrollView scroll = new ScrollView(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(UiKit.dp(this, 18), UiKit.dp(this, 12),
                UiKit.dp(this, 18), UiKit.dp(this, 8));

        // A face, or the letter of a name nobody signed: one circle either way, at the size this
        // phone uses for its own, so the two cards read as the same fact about two people.
        LinearLayout faceRow = UiKit.row(this);
        faceRow.setGravity(Gravity.CENTER_HORIZONTAL);
        int face = UiKit.dp(this, 72);
        if (photo != null) {
            ImageView portrait = new ImageView(this);
            portrait.setScaleType(ImageView.ScaleType.CENTER_CROP);
            portrait.setLayoutParams(new LinearLayout.LayoutParams(face, face));
            portrait.setImageBitmap(decodePhoto(photo));
            GradientDrawable disc = new GradientDrawable();
            disc.setShape(GradientDrawable.OVAL);
            disc.setColor(UiKit.color(this, R.color.fn_surface));
            disc.setStroke(UiKit.dp(this, 1), UiKit.color(this, R.color.fn_border));
            portrait.setBackground(disc);
            portrait.setClipToOutline(true);
            faceRow.addView(portrait);
        } else {
            faceRow.addView(UiKit.avatar(this, name, 72));
        }
        body.addView(faceRow);

        TextView nameView = UiKit.text(this, name, 20f, UiKit.color(this, R.color.fn_text), true);
        nameView.setGravity(Gravity.CENTER);
        nameView.setPadding(0, UiKit.dp(this, 12), 0, 0);
        body.addView(nameView);

        // The hash is the identity and the name is a courtesy, so both are here, and the hash is
        // grouped four characters at a time: short enough for a sheet, long enough to read aloud
        // when two people are checking it against two screens.
        TextView hashView = UiKit.text(this, groupedHash(peerId), 11.5f,
                UiKit.color(this, R.color.fn_faint), false);
        hashView.setGravity(Gravity.CENTER);
        hashView.setLetterSpacing(0.02f);
        hashView.setPadding(0, UiKit.dp(this, 4), 0, 0);
        body.addView(hashView);

        // Two facts, and no more: whether the name is signed, and where the portrait stands.
        LinearLayout facts = UiKit.facts(this);
        LinearLayout.LayoutParams factsParams = UiKit.matchWrap();
        factsParams.topMargin = UiKit.dp(this, 16);
        body.addView(facts, factsParams);

        boolean signed = profile != null && profile.hasVerifiedName();
        UiKit.addFact(this, facts, getString(R.string.sheet_name),
                signed ? profile.username() : getString(R.string.sheet_name_none), signed);

        String photoState;
        boolean photoHere = false;
        if (digest.isEmpty()) {
            photoState = getString(R.string.sheet_photo_none);
        } else if (photo != null) {
            photoState = getString(R.string.sheet_photo_here);
            photoHere = true;
        } else {
            int arrived = controller.photoIncomingPieces(peerId);
            int total = controller.photoIncomingTotal(peerId);
            if (total > 0) {
                photoState = getString(R.string.sheet_photo_arriving,
                        Integer.valueOf(arrived), Integer.valueOf(total));
                photoHere = true;
            } else {
                photoState = getString(R.string.sheet_photo_not_sent);
            }
        }
        UiKit.addFact(this, facts, getString(R.string.sheet_photo), photoState, photoHere);

        // What this phone has been told about the person, and nothing else: an interest travels only
        // over a direct connection, so an empty list means nothing was heard here.
        body.addView(UiKit.space(this, 18));
        body.addView(UiKit.eyebrow(this, InterestCopy.heading(this)));
        Set<String> theirs = profile == null ? new LinkedHashSet<String>() : profile.interests();
        for (String line : InterestCopy.lines(this, theirs, controller.localInterests())) {
            TextView interest = UiKit.text(this, line, 13f,
                    UiKit.color(this, R.color.fn_text), false);
            interest.setPadding(0, UiKit.dp(this, 3), 0, 0);
            body.addView(interest);
        }

        // The answers are stacked and the width of the sheet, because each one asks a different
        // question and none of them is the obvious default: a photo is asked for, given, or declined,
        // one at a time, and blocking is never announced to the phone it applies to.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.VERTICAL);
        actions.setPadding(0, UiKit.dp(this, 18), 0, 0);
        body.addView(actions);

        if (controller.photoRequestPending(peerId)) {
            Button send = stackAction(getString(R.string.peer_send_photo), true, false);
            send.setOnClickListener(view -> {
                try {
                    controller.sendPhotoTo(peerId);
                } catch (RuntimeException failure) {
                    Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                }
                holder[0].dismiss();
                updateState();
            });
            actions.addView(send);
            Button notNow = stackAction(getString(R.string.peer_not_now), false, false);
            notNow.setOnClickListener(view -> {
                controller.declinePhotoRequest(peerId);
                holder[0].dismiss();
                updateState();
            });
            actions.addView(notNow);
        } else {
            if (!digest.isEmpty() && photo == null) {
                Button ask = stackAction(getString(R.string.peer_request_photo), true, false);
                ask.setOnClickListener(view -> {
                    try {
                        controller.requestPhoto(peerId);
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                    holder[0].dismiss();
                    updateState();
                });
                actions.addView(ask);
            }
            if (!controller.myPhotoDigest().isEmpty()) {
                // No request is outstanding, so this is an offer rather than an answer: the photo is
                // sent only if the button is pressed, and the peer still has to ask before anything
                // is shown on their phone.
                Button send = stackAction(getString(R.string.peer_send_photo), false, false);
                send.setOnClickListener(view -> {
                    try {
                        controller.sendPhotoTo(peerId);
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_LONG).show();
                    }
                    holder[0].dismiss();
                    updateState();
                });
                actions.addView(send);
            }
        }

        if (profile != null && profile.hasPublicKey() && !blocked) {
            Button chat = stackAction(getString(R.string.chat), false, false);
            chat.setOnClickListener(view -> {
                holder[0].dismiss();
                openChat(peerId);
            });
            actions.addView(chat);
        }
        Button block = stackAction(
                blocked ? getString(R.string.unblock) : getString(R.string.peer_block),
                false, true);
        block.setOnClickListener(view -> {
            if (blocked) {
                controller.unblock(peerId);
            } else {
                controller.block(peerId);
            }
            holder[0].dismiss();
            updateState();
        });
        actions.addView(block);

        body.addView(UiKit.note(this, getString(R.string.sheet_note)));

        scroll.addView(body);
        holder[0] = new AlertDialog.Builder(this)
                .setView(scroll)
                .setNegativeButton(R.string.close, null)
                .create();
        holder[0].show();
    }

    /** One answer, the width of the sheet. Muted is for the action that takes something away. */
    private Button stackAction(String label, boolean primary, boolean muted) {
        Button button = UiKit.button(this, label, primary);
        if (muted) {
            button.setTextColor(UiKit.color(this, R.color.fn_faint));
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = UiKit.dp(this, 8);
        button.setLayoutParams(params);
        return button;
    }

    /** The hash four characters at a time, which is how it gets read out loud. */
    private String groupedHash(String identityHash) {
        String head = identityHash.length() <= 20 ? identityHash : identityHash.substring(0, 20);
        StringBuilder grouped = new StringBuilder();
        for (int start = 0; start < head.length(); start += 4) {
            if (grouped.length() > 0) {
                grouped.append('\u00b7');
            }
            grouped.append(head, start, Math.min(head.length(), start + 4));
        }
        return grouped.toString();
    }

    /** The first eight characters of an identity hash, which is what fits on a row. */
    private String shortHash(String identityHash) {
        return identityHash.length() <= 8 ? identityHash : identityHash.substring(0, 8);
    }

    // ---- portraits ----

    /** Draws what this phone publishes about itself, and whether it is still able to publish it. */
    private void renderMyPhoto() {
        if (myPhotoView == null) {
            return;
        }
        String digest = controller.myPhotoDigest();
        byte[] photo = digest.isEmpty() ? null : controller.myPhoto();
        if (photo != null) {
            myPhotoView.setImageBitmap(decodePhoto(photo));
            myPhotoView.setVisibility(View.VISIBLE);
            myPhotoLine.setText(R.string.photo_published);
        } else if (!digest.isEmpty()) {
            myPhotoView.setImageDrawable(null);
            myPhotoView.setVisibility(View.VISIBLE);
            myPhotoLine.setText(getString(R.string.photo_missing));
        } else {
            myPhotoView.setVisibility(View.GONE);
            myPhotoLine.setText(getString(R.string.photo_none));
        }
        myPhotoRemove.setEnabled(!digest.isEmpty());
    }

    /** Opens the system picker. Sidle never asks for the photo library itself. */
    private void askPhoto() {
        if (controller.myName().isEmpty()) {
            Toast.makeText(this, R.string.photo_needs_name, Toast.LENGTH_LONG).show();
            askName();
            return;
        }
        Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(intent, RC_PHOTO);
    }

    /**
     * Reads the picked image, shrinks it off the main thread, and publishes it.
     *
     * <p>The decode and the JPEG ladder are the slow part, so they run on a worker thread and only the
     * signed profile comes back to the UI. A pick that is not an image, or one that cannot be squeezed
     * under the mesh's ceiling, is refused with a reason rather than stored as a photo nobody can load.
     */
    private void readPhoto(final Uri source) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                byte[] picked = null;
                try {
                    InputStream in = getContentResolver().openInputStream(source);
                    if (in == null) {
                        throw new java.io.IOException("The chosen image could not be opened");
                    }
                    ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                    byte[] chunk = new byte[8192];
                    int read;
                    try {
                        while ((read = in.read(chunk)) > 0) {
                            buffer.write(chunk, 0, read);
                            if (buffer.size() > MAX_PICK_BYTES) {
                                throw new java.io.IOException("That image is too large to open");
                            }
                        }
                    } finally {
                        in.close();
                    }
                    picked = buffer.toByteArray();
                } catch (java.io.IOException | RuntimeException failure) {
                    Log.w(TAG, "Reading the picked image failed", failure);
                }
                final byte[] original = picked;
                handler.post(new Runnable() {
                    @Override
                    public void run() {
                        if (original == null) {
                            Toast.makeText(MainActivity.this, R.string.photo_unreadable,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        byte[] jpeg = PhotoFiles.transcode(original);
                        if (jpeg == null) {
                            Toast.makeText(MainActivity.this, R.string.photo_refused,
                                    Toast.LENGTH_LONG).show();
                            return;
                        }
                        try {
                            controller.setMyPhoto(jpeg);
                            Toast.makeText(MainActivity.this, R.string.photo_saved,
                                    Toast.LENGTH_LONG).show();
                        } catch (RuntimeException failure) {
                            Toast.makeText(MainActivity.this, failure.getMessage(),
                                    Toast.LENGTH_LONG).show();
                        }
                        updateState();
                    }
                });
            }
        }, "sidle-photo").start();
    }

    /** Decodes a stored portrait small enough to draw, so a sheet does not hold a full size bitmap. */
    private static Bitmap decodePhoto(byte[] bytes) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = 1;
        int longest = Math.max(bounds.outWidth, bounds.outHeight);
        while (longest / (options.inSampleSize * 2) >= THUMB_EDGE) {
            options.inSampleSize *= 2;
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
    }

    // ---- backup: a document the owner chooses, not a file this app hides ----

    private void askExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        intent.putExtra(Intent.EXTRA_TITLE, "sidle-backup.json");
        startActivityForResult(intent, RC_EXPORT);
    }

    private void askRestore() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("application/json");
        startActivityForResult(intent, RC_IMPORT);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            return;
        }
        if (requestCode == RC_EXPORT) {
            writeBackup(data.getData());
        } else if (requestCode == RC_IMPORT) {
            readBackup(data.getData());
        } else if (requestCode == RC_PHOTO) {
            readPhoto(data.getData());
        }
    }

    /** Writes the backup the controller builds to the file the user picked. */
    private void writeBackup(Uri target) {
        try {
            String json = controller.exportBackup();
            OutputStream out = getContentResolver().openOutputStream(target, "wt");
            if (out == null) {
                throw new java.io.IOException("The chosen file could not be opened");
            }
            try {
                out.write(json.getBytes(StandardCharsets.UTF_8));
                out.flush();
            } finally {
                out.close();
            }
            Toast.makeText(this, R.string.backup_exported, Toast.LENGTH_LONG).show();
        } catch (Exception failure) {
            Log.w(TAG, "Backup export failed", failure);
            Toast.makeText(this, R.string.backup_export_failed, Toast.LENGTH_LONG).show();
        }
    }

    /** Merges the chosen backup in. Union, not replacement: see LocalStore.importJson. */
    private void readBackup(Uri source) {
        try {
            InputStream in = getContentResolver().openInputStream(source);
            if (in == null) {
                throw new java.io.IOException("The chosen file could not be opened");
            }
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            byte[] chunk = new byte[8192];
            int read;
            try {
                while ((read = in.read(chunk)) > 0) {
                    buffer.write(chunk, 0, read);
                }
            } finally {
                in.close();
            }
            String summary = controller.restoreBackup(
                    new String(buffer.toByteArray(), StandardCharsets.UTF_8));
            Toast.makeText(this, getString(R.string.backup_restored, summary), Toast.LENGTH_LONG)
                    .show();
            updateState();
        } catch (RuntimeException | java.io.IOException failure) {
            Log.w(TAG, "Backup restore failed", failure);
            Toast.makeText(this, R.string.backup_restore_failed, Toast.LENGTH_LONG).show();
        }
    }

    /**
     * The open room, always first: everyone in range is already in it, so there is nothing to
     * accept, no invite to send, and no name to change. It is the one room this app will not let
     * anybody rename, which is why the row says so instead of offering an edit.
     */
    private void addOpenRoomRow() {
        int others = controller.othersInRange();
        MessageRecord latest = SidleApp.get(this).store().latestInRoom(controller.openRoomId());
        LinearLayout row = UiKit.row(this);
        row.setPadding(0, UiKit.dp(this, 6), 0, UiKit.dp(this, 6));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(UiKit.text(this, getString(R.string.nearby_title), 15f,
                UiKit.color(this, R.color.fn_text), true));
        String preview;
        if (latest == null) {
            preview = getString(R.string.open_room_preview);
        } else if (latest.system()) {
            preview = latest.text();
        } else {
            preview = (latest.incoming()
                    ? controller.displayName(latest.peerId()) + ": " : "You: ") + latest.text();
        }
        if (preview.length() > 64) {
            preview = preview.substring(0, 61) + "...";
        }
        labels.addView(UiKit.text(this, preview, 12f,
                UiKit.color(this, R.color.fn_muted), false));
        labels.addView(UiKit.text(this,
                getString(R.string.open_room_row_subtitle,
                        NearbyCopy.othersNearby(this, others)),
                11f, UiKit.color(this, R.color.fn_accent), false));
        row.addView(labels, UiKit.weighted());
        android.widget.Button open = UiKit.button(this, getString(R.string.open), false);
        open.setOnClickListener(view -> openRoom(controller.openRoomId()));
        row.addView(open);
        conversationsContainer.addView(row);

        View divider = new View(this);
        divider.setBackgroundColor(UiKit.color(this, R.color.fn_border));
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, UiKit.dp(this, 1))));
        conversationsContainer.addView(divider);
    }

    /**
     * Private rooms, listed under the open room.
     *
     * <p>An unanswered invitation is the only row here that asks something of the reader, so it says
     * who asked and carries the two answers. Rooms this phone has left are not listed: they remain in
     * storage, and the transcript is still there if it is opened by name, but a row that cannot be
     * spoken in is a row that only looks like a room.
     */
    private void addRoomRows() {
        String self = SidleApp.get(this).vault().identityHash();
        for (RoomRecord room : controller.rooms()) {
            if (room.awaitingAnswer(self)) {
                addInvitationRow(room);
            } else if (room.isMember(self)) {
                addRoomRow(room);
            }
        }
    }

    private void addInvitationRow(RoomRecord room) {
        LinearLayout row = UiKit.row(this);
        row.setPadding(0, UiKit.dp(this, 8), 0, UiKit.dp(this, 8));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(UiKit.text(this, room.title(), 15f,
                UiKit.color(this, R.color.fn_text), true));
        labels.addView(UiKit.text(this,
                getString(R.string.invitation_from, controller.displayName(room.invitedBy())),
                12f, UiKit.color(this, R.color.fn_accent), false));
        row.addView(labels, UiKit.weighted());

        Button accept = UiKit.button(this, getString(R.string.accept), true);
        accept.setOnClickListener(view -> {
            try {
                controller.acceptInvite(room.id());
                openRoom(room.id());
            } catch (RuntimeException failure) {
                Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
            }
        });
        Button decline = UiKit.button(this, getString(R.string.decline), false);
        decline.setOnClickListener(view -> {
            try {
                controller.declineInvite(room.id());
            } catch (RuntimeException failure) {
                Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
            }
            renderConversations();
        });
        LinearLayout.LayoutParams declineParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        declineParams.leftMargin = UiKit.dp(this, 6);
        row.addView(accept);
        row.addView(decline, declineParams);
        conversationsContainer.addView(row);
    }

    private void addRoomRow(RoomRecord room) {
        MessageRecord latest = SidleApp.get(this).store().latestInRoom(room.id());
        LinearLayout row = UiKit.row(this);
        row.setPadding(0, UiKit.dp(this, 8), 0, UiKit.dp(this, 8));
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        labels.addView(UiKit.text(this, room.title(), 15f,
                UiKit.color(this, R.color.fn_text), true));
        String preview;
        if (latest == null) {
            preview = getString(R.string.no_messages_yet);
        } else if (latest.system()) {
            preview = latest.text();
        } else {
            preview = (latest.incoming()
                    ? controller.displayName(latest.peerId()) + ": " : "You: ") + latest.text();
        }
        if (preview.length() > 64) {
            preview = preview.substring(0, 61) + "...";
        }
        labels.addView(UiKit.text(this, preview, 12f,
                UiKit.color(this, R.color.fn_muted), false));
        int joined = room.joinedIds().size();
        labels.addView(UiKit.text(this,
                getResources().getQuantityString(R.plurals.room_members, joined, joined),
                11f, UiKit.color(this, R.color.fn_accent), false));
        // An invitation that was never answered is worth saying out loud: silence is not a no.
        String waiting = waitingNote(room);
        if (waiting != null) {
            labels.addView(UiKit.text(this, waiting, 11f,
                    UiKit.color(this, R.color.fn_warning), false));
        }
        row.addView(labels, UiKit.weighted());
        Button open = UiKit.button(this, getString(R.string.open), false);
        open.setOnClickListener(view -> openRoom(room.id()));
        row.addView(open);
        conversationsContainer.addView(row);
    }

    /**
     * What to say about invitations this phone sent and nobody answered. Once the ledger's window
     * has passed the row says so, because an invitation that quietly vanished looks like a bug.
     */
    private String waitingNote(RoomRecord room) {
        String note = null;
        for (String id : room.invitedIds()) {
            if (controller.inviteExpired(room.id(), id)) {
                return getString(R.string.invite_lost);
            }
            note = getString(R.string.invite_still_waiting);
        }
        return note;
    }

    /** Names a new room, then opens it. A room with one member is still worth naming. */
    private void promptNewRoom() {
        EditText name = new EditText(this);
        name.setHint(R.string.room_name_hint);
        name.setSingleLine(true);
        name.setTextSize(15f);
        name.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        new AlertDialog.Builder(this)
                .setTitle(R.string.new_room_title)
                .setView(name)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.create, (dialog, which) -> {
                    try {
                        openRoom(controller.createRoom(name.getText().toString().trim()));
                    } catch (RuntimeException failure) {
                        Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    private void renderInterests() {
        interestContainer.removeAllViews();
        Set<String> interests = controller.localInterests();
        if (interests.isEmpty()) {
            interestContainer.addView(UiKit.text(this,
                    "Add a few labels to find people with shared interests.",
                    14f, UiKit.color(this, R.color.fn_muted), false));
            return;
        }
        for (String interest : interests) {
            LinearLayout row = UiKit.row(this);
            row.setPadding(0, UiKit.dp(this, 2), 0, UiKit.dp(this, 2));
            TextView chip = UiKit.chip(this, interest);
            row.addView(chip, UiKit.weighted());
            TextView remove = UiKit.text(this, "Remove", 12f,
                    UiKit.color(this, R.color.fn_warning), false);
            remove.setPadding(UiKit.dp(this, 10), UiKit.dp(this, 6),
                    UiKit.dp(this, 4), UiKit.dp(this, 6));
            remove.setOnClickListener(view -> {
                try {
                    controller.removeInterest(interest);
                } catch (RuntimeException failure) {
                    Toast.makeText(this, failure.getMessage(), Toast.LENGTH_SHORT).show();
                }
            });
            row.addView(remove);
            interestContainer.addView(row);
        }
    }

    private void renderDiagnostics(boolean online) {
        StringBuilder builder = new StringBuilder();
        builder.append(online ? "online" : "offline");
        String failure = controller.failure();
        if (failure != null) {
            builder.append("\nlast failure: ").append(failure);
        }
        if (controller.lastSyncAtMillis() > 0L) {
            builder.append(" · last sync ")
                    .append(Math.max(0L, (System.currentTimeMillis()
                            - controller.lastSyncAtMillis()) / 1000L))
                    .append("s ago");
        }
        builder.append('\n');
        List<String> events = controller.recentEvents();
        int start = Math.max(0, events.size() - 8);
        for (int i = start; i < events.size(); i++) {
            builder.append("· ").append(events.get(i)).append('\n');
        }
        String crash = SidleApp.readCrashLog(this);
        if (crash != null) {
            builder.append("\nlast crash:\n").append(head(crash, 8)).append('\n');
        }
        diagnosticsText.setText(builder.toString().trim());
    }

    private void openChat(String peerId) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_PEER_ID, peerId);
        startActivity(intent);
    }

    private void openRoom(String roomId) {
        Intent intent = new Intent(this, ChatActivity.class);
        intent.putExtra(ChatActivity.EXTRA_ROOM_ID, roomId);
        startActivity(intent);
    }

    /** First {@code lines} lines of a recorded crash, so the card stays readable. */
    private static String head(String text, int lines) {
        int seen = 0;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                seen++;
                if (seen == lines) {
                    return text.substring(0, i);
                }
            }
        }
        return text;
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            updateState();
            handler.postDelayed(this, 2000L);
        }
    };

    @Override
    public void onStateChanged() {
        updateState();
    }

    @Override
    public void onIncomingMessage(MessageRecord message) {
        updateState();
    }
}
