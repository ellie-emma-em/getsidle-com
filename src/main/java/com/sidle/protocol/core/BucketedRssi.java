package com.sidle.protocol.core;

import com.sidle.protocol.extension.Geolocation;

/**
 * BLE proximity is measured from the connected peer's RSSI at the transport boundary.
 * The core only ever sees a bucket.
 */
public final class BucketedRssi implements Geolocation {
    private volatile int bucketIndex = 0;

    public void update(int bucketIndex) {
        this.bucketIndex = Math.max(0, Math.min(3, bucketIndex));
    }

    @Override
    public Integer bucketedDistanceMeters() {
        return bucketIndex;
    }

    /** Coarse RSSI ranges; exact RSSI never enters the protocol core. */
    public static int bucketForRssi(int rssi) {
        if (rssi >= -65) {
            return 0;
        }
        if (rssi >= -80) {
            return 1;
        }
        if (rssi >= -95) {
            return 2;
        }
        return 3;
    }
}
