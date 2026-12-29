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
    private final String username;
    private final String photoDigest;
    private final long profileAtMillis;

    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct) {
        this(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis, distanceBucket,
                direct, "", "", 0L);
    }

    /**
     * The same peer, plus whatever it has said about its own name.
     *
     * <p>A name reaches this constructor only after its signature was checked against the key this
     * phone learned from that peer directly, so holding a name here means holding a name that passed.
     * A name that failed the check is never stored, and there is no half-verified state to carry
     * across a restart.
     */
    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct, String username, String photoDigest,
                       long profileAtMillis) {
        this.identityHash = identityHash;
        this.publicKey = publicKey == null ? null : publicKey.clone();
        this.interests = Collections.unmodifiableSet(new LinkedHashSet<String>(interests));
        this.observedAtMillis = observedAtMillis;
        this.lastSeenMillis = lastSeenMillis;
        this.distanceBucket = distanceBucket;
        this.direct = direct;
        this.username = username == null ? "" : username;
        this.photoDigest = photoDigest == null ? "" : photoDigest;
        this.profileAtMillis = profileAtMillis;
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
                observedAtMillis, lastSeenMillis, distanceBucket, direct, username, photoDigest,
                profileAtMillis);
    }

    public PeerProfile withSeen(long seenAt, int bucket, boolean isDirect) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, seenAt,
                bucket, isDirect, username, photoDigest, profileAtMillis);
    }

    public PeerProfile withInterests(Set<String> newInterests, long seenAt, int bucket) {
        return new PeerProfile(identityHash, publicKey, newInterests, observedAtMillis, seenAt,
                bucket, direct, username, photoDigest, profileAtMillis);
    }

    /**
     * The name this peer signed for itself, with the instant it was set.
     *
     * <p>The caller has already checked the signature; this method only records the result, and there is
     * no unverified name to record.
     */
    public PeerProfile withName(String signedName, String portraitDigest, long setAtMillis) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis,
                distanceBucket, direct, signedName, portraitDigest, setAtMillis);
    }

    /** True when a name has been checked and may be shown; the hash is shown otherwise. */
    public boolean hasVerifiedName() {
        return !username.isEmpty();
    }

    /** The name this peer signed for itself. Empty when it has said nothing. */
    public String username() {
        return username;
    }

    /** The digest of the portrait this peer announced, or empty. No image pipeline exists yet. */
    public String photoDigest() {
        return photoDigest;
    }

    /** When the name was set, by the peer's own clock; zero when it has never said. */
    public long profileAtMillis() {
        return profileAtMillis;
    }
}
