package com.sidle.app;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/** Keeps BLE discovery and the foreground notification alive while Nearby mode is on. */
public final class MeshService extends Service {
    public static final String ACTION_START = "com.sidle.app.START";
    public static final String ACTION_STOP = "com.sidle.app.STOP";

    private static final String TAG = "Sidle";

    private MeshController controller;

    public static void start(Context context) {
        Intent intent = new Intent(context, MeshService.class).setAction(ACTION_START);
        context.startForegroundService(intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, MeshService.class).setAction(ACTION_STOP);
        context.startService(intent);
    }

    @Override
    public void onCreate() {
        super.onCreate();
        NotificationHelper.createChannels(this);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            return handleStartCommand(intent);
        } catch (RuntimeException failure) {
            // A foreground service that throws here is destroyed with its process, which is
            // indistinguishable from "Nearby mode turned itself off". Log it and step down.
            Log.e(TAG, "Nearby mode could not start", failure);
            SidleApp app = SidleApp.get(this);
            MeshController active = app == null ? null : app.controller();
            if (active != null) {
                active.onFailure("Nearby mode could not start: "
                        + failure.getClass().getSimpleName()
                        + (failure.getMessage() == null ? "" : " (" + failure.getMessage() + ")"));
            }
            try {
                stopForeground(STOP_FOREGROUND_REMOVE);
            } catch (RuntimeException ignored) {
                // Already not in the foreground.
            }
            stopSelf();
            return START_NOT_STICKY;
        }
    }

    private int handleStartCommand(Intent intent) {
        String action = intent == null ? ACTION_START : intent.getAction();
        Log.i(TAG, "service command " + action);
        if (ACTION_STOP.equals(action)) {
            // "Turn off" in the ongoing notification starts this service from the background.
            // Posting the notification first keeps the call valid whether the system delivered
            // it as a normal or a foreground service start, then everything is torn down.
            try {
                startInForeground();
            } catch (RuntimeException ignored) {
                // Permission was revoked before the stop arrived, so the system refuses the
                // foreground type. There is nothing to keep alive; carry on tearing down.
                Log.i(TAG, "stop: foreground notification refused, stopping anyway");
            }
            if (controller != null) {
                controller.stop();
            }
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }

        startInForeground();
        SidleApp app = SidleApp.get(this);
        controller = app.controller();
        if (controller == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        boolean started = controller.start();
        if (!started) {
            Log.w(TAG, "Nearby mode did not start: " + controller.failure());
            stopForeground(STOP_FOREGROUND_REMOVE);
            stopSelf();
            return START_NOT_STICKY;
        }
        NotificationHelper.updateOngoing(this, "Discovering nearby peers securely");
        // Sticky so the system brings the mesh back if the process is killed while the user still
        // has Nearby mode on. Turning it off stops the service, which cancels the restart.
        return START_STICKY;
    }

    private void startInForeground() {
        android.app.Notification notification = NotificationHelper.ongoing(this,
                "Discovering nearby peers securely");
        if (Build.VERSION.SDK_INT >= 29) {
            int types = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                    == PackageManager.PERMISSION_GRANTED) {
                types |= ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
            }
            startForeground(NotificationHelper.ONGOING_ID, notification, types);
        } else {
            startForeground(NotificationHelper.ONGOING_ID, notification);
        }
    }

    @Override
    public void onDestroy() {
        // Only tear down a mesh this service actually owns: a start failure already reported its
        // reason, and stopping again would overwrite it with "Nearby mode is off".
        if (controller != null && controller.isOnline()) {
            controller.stop();
        }
        Log.i(TAG, "service destroyed");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
