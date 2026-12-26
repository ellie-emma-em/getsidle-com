package com.sidle.protocol.core;

import com.sidle.protocol.extension.Motion;

/** Classifies only Motion.speedMps(); the driving threshold belongs to core. */
public final class SpeedDetector {
    public static final double DEFAULT_DRIVING_THRESHOLD_MPS = 15.0d;

    private final double drivingThresholdMps;

    public SpeedDetector() {
        this(DEFAULT_DRIVING_THRESHOLD_MPS);
    }

    public SpeedDetector(double drivingThresholdMps) {
        if (Double.isNaN(drivingThresholdMps) || Double.isInfinite(drivingThresholdMps)
                || drivingThresholdMps <= 0.0d) {
            throw new IllegalArgumentException("Driving threshold must be finite and positive");
        }
        this.drivingThresholdMps = drivingThresholdMps;
    }

    public SelfGating.State detect(Motion motion) {
        if (motion == null) {
            throw new NullPointerException("motion");
        }
        return classify(motion.speedMps());
    }

    public SelfGating.State classify(Double speedMps) {
        if (speedMps == null) {
            return SelfGating.State.IDLE;
        }
        double speed = speedMps.doubleValue();
        if (Double.isNaN(speed) || Double.isInfinite(speed) || speed < 0.0d) {
            throw new IllegalArgumentException("Speed must be finite and non-negative");
        }
        if (speed >= drivingThresholdMps) {
            return SelfGating.State.DRIVING;
        }
        return speed == 0.0d ? SelfGating.State.IDLE : SelfGating.State.MOVING;
    }

    public double drivingThresholdMps() {
        return drivingThresholdMps;
    }
}
