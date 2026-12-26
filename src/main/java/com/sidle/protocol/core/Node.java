package com.sidle.protocol.core;

/** Immutable local snapshot of a peer. */
public final class Node {
    private final Identity identity;
    private final InterestSet interests;
    private final Freshness freshness;

    public Node(Identity identity, InterestSet interests, Freshness freshness) {
        if (identity == null || interests == null || freshness == null) {
            throw new NullPointerException("Node fields must not be null");
        }
        this.identity = identity;
        this.interests = interests;
        this.freshness = freshness;
    }

    public Identity identity() {
        return identity;
    }

    public InterestSet interests() {
        return interests;
    }

    /** Alias that makes the peer-record intent explicit at call sites. */
    public InterestSet interestSet() {
        return interests;
    }

    public Freshness freshness() {
        return freshness;
    }

    public Node withInterests(InterestSet newInterests) {
        return new Node(identity, newInterests, freshness);
    }

    public Node withFreshness(Freshness newFreshness) {
        return new Node(identity, interests, newFreshness);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Node)) {
            return false;
        }
        Node that = (Node) other;
        return identity.equals(that.identity)
                && interests.equals(that.interests)
                && freshness.equals(that.freshness);
    }

    @Override
    public int hashCode() {
        int result = identity.hashCode();
        result = 31 * result + interests.hashCode();
        return 31 * result + freshness.hashCode();
    }

    @Override
    public String toString() {
        return "Node(identity=" + identity.identityHash()
                + ",interests=" + interests + ",freshness=" + freshness + ")";
    }
}
