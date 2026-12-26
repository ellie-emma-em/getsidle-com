package com.sidle.app;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * Reads speed only (never coordinates) from the platform location service while Sidle is
 * online. This is a best-effort driving guard; the manual driving switch is the guaranteed
 * fallback when location permission or a speed fix is unavailable.
 */
public final class MotionMonitor {
    interface Listener {
        void onSpeed(Double speedMps, boolean available);
    }

    private static final String TAG = "Sidle";
    private static final long STALE_FIX_MILLIS = 15_000L;

    private final Context context;
    private final Listener listener;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private LocationManager locationManager;
    private LocationListener locationListener;
    private Double lastSpeed;
    private long lastFixAt;
    private boolean started;

    public MotionMonitor(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
    }

    public boolean hasPermission() {
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
    }

    public synchronized void start() {
        if (started) {
            return;
        }
        if (!hasPermission()) {
            listener.onSpeed(null, false);
            return;
        }
        locationManager = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
        if (locationManager == null) {
            listener.onSpeed(null, false);
            return;
        }
        locationListener = new LocationListener() {
            @Override
            public void onLocationChanged(Location location) {
                if (location.hasSpeed()) {
                    lastSpeed = Double.valueOf(location.getSpeed());
                    lastFixAt = System.currentTimeMillis();
                    listener.onSpeed(lastSpeed, true);
                }
            }

            @Override
            public void onProviderEnabled(String provider) {
            }

            @Override
            public void onProviderDisabled(String provider) {
            }
        };
        try {
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER,
                        2000L, 1.0f, locationListener, Looper.getMainLooper());
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(LocationManager.NETWORK_PROVIDER,
                        5000L, 5.0f, locationListener, Looper.getMainLooper());
            }
            started = true;
            handler.postDelayed(staleCheck, STALE_FIX_MILLIS + 1000L);
        } catch (SecurityException denied) {
            // Grant revoked between the check above and this call.
            Log.w(TAG, "speed guard permission revoked", denied);
            listener.onSpeed(null, false);
            started = false;
        } catch (RuntimeException unavailable) {
            // IllegalArgumentException when a provider disappears mid-call, and anything else a
            // vendor location service throws. The speed guard is optional and must never be able
            // to propagate out of Nearby mode, let alone kill the process.
            Log.w(TAG, "speed guard unavailable", unavailable);
            listener.onSpeed(null, false);
            started = false;
        }
    }

    public synchronized void stop() {
        if (locationManager != null && locationListener != null) {
            try {
                locationManager.removeUpdates(locationListener);
            } catch (SecurityException ignored) {
            }
        }
        handler.removeCallbacks(staleCheck);
        locationManager = null;
        locationListener = null;
        lastSpeed = null;
        started = false;
    }

    public synchronized boolean hasRecentSpeed() {
        return lastSpeed != null && System.currentTimeMillis() - lastFixAt < STALE_FIX_MILLIS;
    }

    private final Runnable staleCheck = new Runnable() {
        @Override
        public void run() {
            synchronized (MotionMonitor.this) {
                if (!started) {
                    return;
                }
                if (lastSpeed == null || System.currentTimeMillis() - lastFixAt
                        >= STALE_FIX_MILLIS) {
                    listener.onSpeed(null, false);
                }
            }
            handler.postDelayed(this, 5000L);
        }
    };
}
