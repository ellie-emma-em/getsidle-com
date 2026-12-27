package com.sidle.protocol.core;

/**
 * Immutable gossip unit. Relay metadata is part of the value so loop prevention survives
 * transport round-trips. Origin cells have nonce 0 and their own identity as relay sender.
 */
public final class Cell {
    private final Identity identity;
    private final long observedAtMillis;
    private final BucketedDistance distance;
    private final Identity relaySender;
    private final long relayNonce;

    public Cell(Identity identity, long observedAtMillis, BucketedDistance distance) {
        this(identity, observedAtMillis, distance, identity, 0L);
    }

    public Cell(Identity identity, long observedAtMillis, Distance distance) {
        this(identity, observedAtMillis, new BucketedDistance(distance));
    }

    public Cell(Identity identity, long observedAtMillis, BucketedDistance distance,
                Identity relaySender, long relayNonce) {
        if (identity == null || distance == null || relaySender == null) {
            throw new NullPointerException("Cell fields must not be null");
        }
        if (observedAtMillis < 0L || relayNonce < 0L) {
            throw new IllegalArgumentException("Cell timestamps and nonces must be non-negative");
        }
        if (relayNonce == 0L && !identity.equals(relaySender)) {
            throw new IllegalArgumentException("An origin cell must use its own identity as sender");
        }
        this.identity = identity;
        this.observedAtMillis = observedAtMillis;
        this.distance = distance;
        this.relaySender = relaySender;
        this.relayNonce = relayNonce;
    }

    public Identity identity() {
        return identity;
    }

    public long observedAtMillis() {
        return observedAtMillis;
    }

    public BucketedDistance distance() {
        return distance;
    }

    public Identity relaySender() {
        return relaySender;
    }

    public long relayNonce() {
        return relayNonce;
    }

    public boolean isRelayed() {
        return relayNonce > 0L;
    }

    /** Returns a new Cell; this value is never mutated. */
    public Cell relayedBy(Identity sender, long nonce) {
        if (nonce <= 0L) {
            throw new IllegalArgumentException("Relay nonce must be positive");
        }
        return new Cell(identity, observedAtMillis, distance, sender, nonce);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Cell)) {
            return false;
        }
        Cell that = (Cell) other;
        return observedAtMillis == that.observedAtMillis
                && relayNonce == that.relayNonce
                && identity.equals(that.identity)
                && distance.equals(that.distance)
                && relaySender.equals(that.relaySender);
    }

    @Override
    public int hashCode() {
        int result = identity.hashCode();
        result = 31 * result + Long.valueOf(observedAtMillis).hashCode();
        result = 31 * result + distance.hashCode();
        result = 31 * result + relaySender.hashCode();
        return 31 * result + Long.valueOf(relayNonce).hashCode();
    }

    /** Readable value representation, also round-tripped by the test codec. */
    @Override
    public String toString() {
        return "Cell(identity=" + identity.identityHash()
                + ",observedAtMillis=" + observedAtMillis
                + ",distance=" + distance
                + ",relaySender=" + relaySender.identityHash()
                + ",relayNonce=" + relayNonce + ")";
    }
}
