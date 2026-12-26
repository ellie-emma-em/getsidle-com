package com.sidle.app;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.graphics.drawable.Icon;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import com.sidle.protocol.core.MessageRecord;

/** Foreground-service and incoming-message notifications. */
public final class NotificationHelper {
    static final String CHANNEL_NEARBY = "nearby";
    static final String CHANNEL_MESSAGES = "messages";
    static final int ONGOING_ID = 4101;
    private static final int MESSAGE_BASE_ID = 5200;

    private NotificationHelper() {
    }

    public static void createChannels(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        NotificationChannel nearby = new NotificationChannel(CHANNEL_NEARBY,
                context.getString(R.string.notification_channel_nearby),
                NotificationManager.IMPORTANCE_LOW);
        nearby.setShowBadge(false);
        nearby.setSound(null, null);
        nearby.setVibrationPattern(null);
        manager.createNotificationChannel(nearby);

        NotificationChannel messages = new NotificationChannel(CHANNEL_MESSAGES,
                context.getString(R.string.notification_channel_messages),
                NotificationManager.IMPORTANCE_DEFAULT);
        messages.setShowBadge(true);
        manager.createNotificationChannel(messages);
    }

    public static Notification ongoing(Context context, String text) {
        Intent open = new Intent(context, MainActivity.class);
        open.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        PendingIntent openPending = PendingIntent.getActivity(context, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Intent stop = new Intent(context, MeshService.class)
                .setAction(MeshService.ACTION_STOP);
        PendingIntent stopPending = PendingIntent.getService(context, 1, stop,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

        Notification.Action stopAction = new Notification.Action.Builder(
                Icon.createWithResource(context, R.drawable.ic_stat_sidle),
                context.getString(R.string.turn_off), stopPending).build();
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_NEARBY)
                .setSmallIcon(R.drawable.ic_stat_sidle)
                .setContentTitle(context.getString(R.string.notification_title))
                .setContentText(text == null
                        ? context.getString(R.string.notification_text) : text)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_SERVICE)
                .addAction(stopAction);
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return builder.build();
    }

    public static void updateOngoing(Context context, String text) {
        if (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED && Build.VERSION.SDK_INT >= 33) {
            return;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) {
            manager.notify(ONGOING_ID, ongoing(context, text));
        }
    }

    public static void showMessage(Context context, MessageRecord message) {
        showMessage(context, message, null);
    }

    /**
     * The same notification, with the room's own name when it has one. A private room's line is
     * addressed by the room people named, not by the eight hex characters of whoever spoke: the
     * name is the thing the reader recognises.
     */
    public static void showMessage(Context context, MessageRecord message, String roomTitle) {
        if (Build.VERSION.SDK_INT >= 33
                && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            return;
        }
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null) {
            return;
        }
        // A room line opens the room, not a conversation with whoever happened to say it: the
        // transcript only reads correctly in the room it was written in.
        String target = message.inRoom() ? message.roomId() : message.peerId();
        Intent chat = new Intent(context, ChatActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (message.inRoom()) {
            chat.putExtra(ChatActivity.EXTRA_ROOM_ID, message.roomId());
        } else {
            chat.putExtra(ChatActivity.EXTRA_PEER_ID, message.peerId());
        }
        PendingIntent pending = PendingIntent.getActivity(context,
                target.hashCode(), chat,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        String shortId = message.peerId().length() >= 8
                ? message.peerId().substring(0, 8) : message.peerId();
        String title = message.inRoom()
                ? context.getString(R.string.notification_room_title,
                        roomTitle == null ? context.getString(R.string.nearby_title) : roomTitle,
                        shortId)
                : context.getString(R.string.notification_message_title, shortId);
        Notification.Builder builder = new Notification.Builder(context, CHANNEL_MESSAGES)
                .setSmallIcon(R.drawable.ic_stat_sidle)
                .setContentTitle(title)
                .setContentText(message.text())
                .setStyle(new Notification.BigTextStyle().bigText(message.text()))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_MESSAGE)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(new Notification.Builder(context, CHANNEL_MESSAGES)
                        .setSmallIcon(R.drawable.ic_stat_sidle)
                        .setContentTitle("Sidle message")
                        .setContentText("Open Sidle to read it")
                        .build());
        manager.notify(MESSAGE_BASE_ID + (target.hashCode() & 0x0fff),
                builder.build());
    }
}
