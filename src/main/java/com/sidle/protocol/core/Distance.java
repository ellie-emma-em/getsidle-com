package com.sidle.protocol.core;

/** Canonical coarse distance buckets. Only bucket indices are ever placed on the wire. */
public enum Distance {
    NEAR(0, 0, 50),
    MEDIUM(1, 50, 100),
    FAR(2, 100, 500),
    BOTHERSOME(3, 500, Integer.MAX_VALUE);

    private final int bucketIndex;
    private final int lowerBoundInclusiveMeters;
    private final int upperBoundExclusiveMeters;

    Distance(int bucketIndex, int lowerBoundInclusiveMeters, int upperBoundExclusiveMeters) {
        this.bucketIndex = bucketIndex;
        this.lowerBoundInclusiveMeters = lowerBoundInclusiveMeters;
        this.upperBoundExclusiveMeters = upperBoundExclusiveMeters;
    }

    /** Pure boundary helper; the supplied metre value is not retained. */
    public static Distance bucketOf(int meters) {
        if (meters < 0) {
            throw new IllegalArgumentException("Distance must be non-negative");
        }
        for (Distance distance : values()) {
            if (meters >= distance.lowerBoundInclusiveMeters
                    && meters < distance.upperBoundExclusiveMeters) {
                return distance;
            }
        }
        return BOTHERSOME;
    }

    public static Distance fromBucketIndex(int bucketIndex) {
        for (Distance distance : values()) {
            if (distance.bucketIndex == bucketIndex) {
                return distance;
            }
        }
        throw new IllegalArgumentException("Unknown distance bucket: " + bucketIndex);
    }

    public int bucketIndex() {
        return bucketIndex;
    }

    public boolean isNear() {
        return this == NEAR;
    }

    /** FAR and BOTHERSOME are both outside the medium range. */
    public boolean isFar() {
        return bucketIndex >= FAR.bucketIndex;
    }
}
