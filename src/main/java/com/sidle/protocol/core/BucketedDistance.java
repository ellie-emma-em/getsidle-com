package com.sidle.protocol.core;

/** Immutable value containing only a canonical Distance bucket. */
public final class BucketedDistance {
    public static final BucketedDistance NEAR = new BucketedDistance(Distance.NEAR);
    public static final BucketedDistance MEDIUM = new BucketedDistance(Distance.MEDIUM);
    public static final BucketedDistance FAR = new BucketedDistance(Distance.FAR);
    public static final BucketedDistance BOTHERSOME = new BucketedDistance(Distance.BOTHERSOME);

    private final Distance distance;

    public BucketedDistance(Distance distance) {
        if (distance == null) {
            throw new NullPointerException("distance");
        }
        this.distance = distance;
    }

    /** Delegates all boundary decisions to Distance; the metre value is not retained. */
    public static BucketedDistance bucketOf(int meters) {
        return new BucketedDistance(Distance.bucketOf(meters));
    }

    public static BucketedDistance fromBucketIndex(int bucketIndex) {
        return new BucketedDistance(Distance.fromBucketIndex(bucketIndex));
    }

    public Distance distance() {
        return distance;
    }

    public int bucketIndex() {
        return distance.bucketIndex();
    }

    public boolean isNear() {
        return distance.isNear();
    }

    public boolean isFar() {
        return distance.isFar();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof BucketedDistance
                && distance == ((BucketedDistance) other).distance;
    }

    @Override
    public int hashCode() {
        return distance.hashCode();
    }

    @Override
    public String toString() {
        return distance.name();
    }
}
