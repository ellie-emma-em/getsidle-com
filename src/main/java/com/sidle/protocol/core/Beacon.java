package com.sidle.protocol.core;

/** Immutable inbound peer observation; distinct from the Cell gossip unit. */
public final class Beacon {
    private final Identity sender;
    private final long observedAtMillis;
    private final BucketedDistance distance;
    private final InterestSet interests;

    public Beacon(Identity sender, long observedAtMillis, BucketedDistance distance) {
        this(sender, observedAtMillis, distance, InterestSet.empty());
    }

    public Beacon(Identity sender, long observedAtMillis, BucketedDistance distance,
                  InterestSet interests) {
        if (sender == null || distance == null || interests == null) {
            throw new NullPointerException("Beacon fields must not be null");
        }
        if (observedAtMillis < 0L) {
            throw new IllegalArgumentException("Observation timestamp must be non-negative");
        }
        this.sender = sender;
        this.observedAtMillis = observedAtMillis;
        this.distance = distance;
        this.interests = interests;
    }

    public Identity sender() {
        return sender;
    }

    public Identity identity() {
        return sender;
    }

    public long observedAtMillis() {
        return observedAtMillis;
    }

    public BucketedDistance distance() {
        return distance;
    }

    public InterestSet interests() {
        return interests;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Beacon)) {
            return false;
        }
        Beacon that = (Beacon) other;
        return observedAtMillis == that.observedAtMillis
                && sender.equals(that.sender)
                && distance.equals(that.distance)
                && interests.equals(that.interests);
    }

    @Override
    public int hashCode() {
        int result = sender.hashCode();
        result = 31 * result + Long.valueOf(observedAtMillis).hashCode();
        result = 31 * result + distance.hashCode();
        return 31 * result + interests.hashCode();
    }

    @Override
    public String toString() {
        return "Beacon(identity=" + sender.identityHash()
                + ",observedAtMillis=" + observedAtMillis
                + ",distance=" + distance
                + ",interests=" + interests + ")";
    }
}
