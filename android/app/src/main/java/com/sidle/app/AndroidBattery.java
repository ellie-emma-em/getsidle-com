package com.sidle.app;

import com.sidle.protocol.extension.Battery;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;

/** Battery telemetry adapter. Does not start any timers or polling loops. */
public final class AndroidBattery implements Battery {
    private final Context context;

    public AndroidBattery(Context context) {
        this.context = context.getApplicationContext();
    }

    @Override
    public Double levelFraction() {
        BatteryManager manager = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        if (manager == null) {
            return null;
        }
        int level = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
        if (level < 0 || level > 100) {
            return null;
        }
        return level / 100.0d;
    }

    @Override
    public Integer timeToEmptyMinutes() {
        BatteryManager manager = (BatteryManager) context.getSystemService(Context.BATTERY_SERVICE);
        if (manager == null) {
            return null;
        }
        Intent status = context.registerReceiver(null,
                new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (status == null) {
            return null;
        }
        int plugged = status.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
        if (plugged != 0) {
            return null;
        }
        long chargeMicroAmpHours = manager.getLongProperty(
                BatteryManager.BATTERY_PROPERTY_CHARGE_COUNTER);
        long currentMicroAmps = manager.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);
        if (chargeMicroAmpHours <= 0L || currentMicroAmps >= 0L) {
            return null;
        }
        long minutes = (-chargeMicroAmpHours * 60L) / currentMicroAmps;
        if (minutes <= 0L || minutes > Integer.MAX_VALUE) {
            return null;
        }
        return (int) minutes;
    }
}
