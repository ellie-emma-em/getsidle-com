package com.sidle.protocol.extension;

/** Privacy-preserving proximity seam; no coordinates or exact distance enter core. */
public interface Geolocation {
    /**
     * Returns Distance bucket index 0 (NEAR), 1 (MEDIUM), 2 (FAR), or 3 (BOTHERSOME),
     * or null when unavailable. Despite the historical method name, this is a bucket index,
     * not an exact metre measurement.
     */
    Integer bucketedDistanceMeters();
}
