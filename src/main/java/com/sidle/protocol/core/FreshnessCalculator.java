package com.sidle.protocol.core;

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
}
