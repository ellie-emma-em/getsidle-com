package com.sidle.protocol.core;

/** Immutable freshness snapshot evaluated against an injected clock reading. */
public final class Freshness {
    public static final long STALE_THRESHOLD_MILLIS =
            StalenessThreshold.STALE_THRESHOLD_MILLIS;

    private final long observedAtMillis;
    private final long evaluatedAtMillis;
    private final long ageMillis;
    private final StalenessThreshold threshold;

    public Freshness(long observedAtMillis, Time time) {
        this(observedAtMillis, requireTime(time).nowMillis(),
                StalenessThreshold.defaultThreshold());
    }

    public Freshness(long observedAtMillis, long evaluatedAtMillis,
                     StalenessThreshold threshold) {
        if (observedAtMillis < 0L || evaluatedAtMillis < 0L) {
            throw new IllegalArgumentException("Timestamps must be non-negative");
        }
        if (threshold == null) {
            throw new NullPointerException("threshold");
        }
        this.observedAtMillis = observedAtMillis;
        this.evaluatedAtMillis = evaluatedAtMillis;
        this.threshold = threshold;
        this.ageMillis = nonNegativeAge(observedAtMillis, evaluatedAtMillis);
    }

    public long observedAtMillis() {
        return observedAtMillis;
    }

    public long evaluatedAtMillis() {
        return evaluatedAtMillis;
    }

    public long ageMillis() {
        return ageMillis;
    }

    public long thresholdMillis() {
        return threshold.millis();
    }

    public boolean isStale() {
        return threshold.isStale(ageMillis);
    }

    private static long nonNegativeAge(long observedAt, long evaluatedAt) {
        if (evaluatedAt <= observedAt) {
            return 0L;
        }
        long age = evaluatedAt - observedAt;
        // Subtraction overflow can only produce a negative value here.
        return age < 0L ? Long.MAX_VALUE : age;
    }

    private static Time requireTime(Time time) {
        if (time == null) {
            throw new NullPointerException("time");
        }
        return time;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Freshness)) {
            return false;
        }
        Freshness that = (Freshness) other;
        return observedAtMillis == that.observedAtMillis
                && evaluatedAtMillis == that.evaluatedAtMillis
                && threshold.equals(that.threshold);
    }

    @Override
    public int hashCode() {
        int result = Long.valueOf(observedAtMillis).hashCode();
        result = 31 * result + Long.valueOf(evaluatedAtMillis).hashCode();
        return 31 * result + threshold.hashCode();
    }

    @Override
    public String toString() {
        return "Freshness(ageMillis=" + ageMillis + ",stale=" + isStale() + ")";
    }
}
