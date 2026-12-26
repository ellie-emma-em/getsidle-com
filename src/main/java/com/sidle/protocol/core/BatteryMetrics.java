package com.sidle.protocol.core;

import com.sidle.protocol.extension.Battery;
import com.sidle.protocol.extension.Radio;

/** Immutable battery telemetry snapshot. The idle model has no polling and exactly zero cost. */
public final class BatteryMetrics {
    public static final double IDLE_COST_FRACTION = 0.0d;

    private final Double levelFraction;
    private final Integer timeToEmptyMinutes;
    private final Object transmissionCost;

    private BatteryMetrics(Double levelFraction, Integer timeToEmptyMinutes,
                           Object transmissionCost) {
        if (levelFraction != null && (levelFraction.doubleValue() < 0.0d
                || levelFraction.doubleValue() > 1.0d
                || Double.isNaN(levelFraction.doubleValue()))) {
            throw new IllegalArgumentException("Battery level must be in [0.0, 1.0]");
        }
        if (timeToEmptyMinutes != null && timeToEmptyMinutes.intValue() < 0) {
            throw new IllegalArgumentException("Time to empty must be non-negative");
        }
        this.levelFraction = levelFraction;
        this.timeToEmptyMinutes = timeToEmptyMinutes;
        this.transmissionCost = transmissionCost;
    }

    public static BatteryMetrics read(Battery battery) {
        if (battery == null) {
            throw new NullPointerException("battery");
        }
        return new BatteryMetrics(battery.levelFraction(), battery.timeToEmptyMinutes(), null);
    }

    public static BatteryMetrics read(Battery battery, Radio radio, Object transmittedFrame) {
        if (radio == null) {
            throw new NullPointerException("radio");
        }
        BatteryMetrics snapshot = read(battery);
        return new BatteryMetrics(snapshot.levelFraction, snapshot.timeToEmptyMinutes,
                radio.onTransmit(transmittedFrame));
    }

    public Double levelFraction() {
        return levelFraction;
    }

    public Integer timeToEmptyMinutes() {
        return timeToEmptyMinutes;
    }

    /** No timers, scans, or background work are initiated by this model. */
    public double idleCostFraction() {
        return IDLE_COST_FRACTION;
    }

    /** Transport-defined cost value, or null when not measured. */
    public Object transmissionCost() {
        return transmissionCost;
    }

    public boolean isBatteryLow(double thresholdFraction) {
        if (Double.isNaN(thresholdFraction) || thresholdFraction < 0.0d
                || thresholdFraction > 1.0d) {
            throw new IllegalArgumentException("Battery threshold must be in [0.0, 1.0]");
        }
        return levelFraction != null && levelFraction.doubleValue() <= thresholdFraction;
    }

    @Override
    public String toString() {
        return "BatteryMetrics(levelFraction=" + levelFraction
                + ",timeToEmptyMinutes=" + timeToEmptyMinutes
                + ",idleCostFraction=" + IDLE_COST_FRACTION
                + ",transmissionCost=" + transmissionCost + ")";
    }
}
