package com.sidle.protocol.core;

import com.sidle.protocol.extension.Radio;

/** Pure freshness calculation over an injected Time and StalenessThreshold. */
public final class FreshnessCalculator {
    private final Time time;
    private final StalenessThreshold threshold;

    public FreshnessCalculator(Time time) {
        this(time, StalenessThreshold.defaultThreshold());
    }

    public FreshnessCalculator(Time time, StalenessThreshold threshold) {
        if (time == null || threshold == null) {
            throw new NullPointerException("FreshnessCalculator dependencies must not be null");
        }
        this.time = time;
        this.threshold = threshold;
    }

    public Freshness calculate(long observedAtMillis) {
        return new Freshness(observedAtMillis, time.nowMillis(), threshold);
    }

    public Freshness from(Cell cell) {
        if (cell == null) {
            throw new NullPointerException("cell");
        }
        return calculate(cell.observedAtMillis());
    }

    public Freshness from(Beacon beacon) {
        if (beacon == null) {
            throw new NullPointerException("beacon");
        }
        return calculate(beacon.observedAtMillis());
    }

    public Freshness from(Message message) {
        if (message == null) {
            throw new NullPointerException("message");
        }
        return calculate(message.observedAtMillis());
    }

    /**
     * Optional transport telemetry hook. No timer, thread, or background polling is started,
     * so checking freshness has zero ongoing idle cost.
     */
    public Long receiveDelayMillis(Radio radio, Object frame) {
        if (radio == null) {
            throw new NullPointerException("radio");
        }
        Object delay = radio.onReceiveDelayMs(frame);
        if (delay == null) {
            return null;
        }
        if (!(delay instanceof Number)) {
            throw new IllegalArgumentException("Receive delay must be numeric or null");
        }
        long value = ((Number) delay).longValue();
        if (value < 0L) {
            throw new IllegalArgumentException("Receive delay must be non-negative");
        }
        return Long.valueOf(value);
    }
}
