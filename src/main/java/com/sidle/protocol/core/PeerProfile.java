package com.sidle.protocol.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Public, wire-visible information learned directly from a peer. */
public final class PeerProfile {
    private final String identityHash;
    private final byte[] publicKey;
    private final Set<String> interests;
    private final long observedAtMillis;
    private final long lastSeenMillis;
    private final int distanceBucket;
    private final boolean direct;

    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct) {
        this.identityHash = identityHash;
        this.publicKey = publicKey == null ? null : publicKey.clone();
        this.interests = Collections.unmodifiableSet(new LinkedHashSet<String>(interests));
        this.observedAtMillis = observedAtMillis;
        this.lastSeenMillis = lastSeenMillis;
        this.distanceBucket = distanceBucket;
        this.direct = direct;
    }

    public String identityHash() {
        return identityHash;
    }

    public String shortId() {
        return identityHash.substring(0, 8);
    }

    public byte[] publicKey() {
        return publicKey == null ? null : publicKey.clone();
    }

    public boolean hasPublicKey() {
        return publicKey != null && publicKey.length > 0;
    }

    public Set<String> interests() {
        return interests;
    }

    public long observedAtMillis() {
        return observedAtMillis;
    }

    public long lastSeenMillis() {
        return lastSeenMillis;
    }

    public int distanceBucket() {
        return distanceBucket;
    }

    public boolean direct() {
        return direct;
    }

    /**
     * Fills in a key that was missing at first sighting but arrived on a later frame, and is otherwise
     * a no-op: a key this phone already holds is never overwritten by a second copy.
     */
    public PeerProfile withKey(byte[] key) {
        return new PeerProfile(identityHash, key == null ? null : key.clone(), interests,
                observedAtMillis, lastSeenMillis, distanceBucket, direct);
    }

    public PeerProfile withSeen(long seenAt, int bucket, boolean isDirect) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, seenAt,
                bucket, isDirect);
    }

    public PeerProfile withInterests(Set<String> newInterests, long seenAt, int bucket) {
        return new PeerProfile(identityHash, publicKey, newInterests, observedAtMillis, seenAt,
                bucket, direct);
    }
}
