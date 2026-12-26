package com.sidle.protocol.test;

import com.sidle.protocol.extension.Motion;

final class FakeMotion implements Motion {
    private final Double speedMps;
    private final boolean deviceDrivingHint;

    FakeMotion(Double speedMps, boolean deviceDrivingHint) {
        this.speedMps = speedMps;
        this.deviceDrivingHint = deviceDrivingHint;
    }

    @Override
    public Double speedMps() {
        return speedMps;
    }

    @Override
    public boolean isDriving() {
        return deviceDrivingHint;
    }
}
