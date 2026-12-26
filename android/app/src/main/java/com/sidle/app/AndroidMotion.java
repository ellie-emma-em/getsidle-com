package com.sidle.app;

import com.sidle.protocol.extension.Motion;

/** Motion snapshot consumed by SpeedDetector. Speed comes from GPS/local sensor only. */
public final class AndroidMotion implements Motion {
    private final Double speedMps;
    private final boolean manualDriving;

    public AndroidMotion(Double speedMps, boolean manualDriving) {
        this.speedMps = speedMps;
        this.manualDriving = manualDriving;
    }

    @Override
    public Double speedMps() {
        if (manualDriving) {
            return 30.0d;
        }
        return speedMps;
    }

    @Override
    public boolean isDriving() {
        return manualDriving || (speedMps != null && speedMps.doubleValue() >= 15.0d);
    }
}
