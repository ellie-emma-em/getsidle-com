package com.sidle.protocol.core;

/** Immutable staleness configuration. The inclusive boundary lives here. */
public final class StalenessThreshold {
    public static final long STALE_THRESHOLD_MILLIS = 30_000L;

    private static final StalenessThreshold DEFAULT =
            new StalenessThreshold(STALE_THRESHOLD_MILLIS);

    private final long millis;

    public StalenessThreshold(long millis) {
        if (millis < 0L) {
            throw new IllegalArgumentException("Staleness threshold must be non-negative");
        }
        this.millis = millis;
    }

    public static StalenessThreshold defaultThreshold() {
        return DEFAULT;
    }

    public long millis() {
        return millis;
    }

    /** Staleness is inclusive: age == threshold is stale. */
    public boolean isStale(long ageMillis) {
        if (ageMillis < 0L) {
            throw new IllegalArgumentException("Age must be non-negative");
        }
        return ageMillis >= millis;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StalenessThreshold
                && millis == ((StalenessThreshold) other).millis;
    }

    @Override
    public int hashCode() {
        return Long.valueOf(millis).hashCode();
    }

    @Override
    public String toString() {
        return "StalenessThreshold(millis=" + millis + ")";
    }
}
