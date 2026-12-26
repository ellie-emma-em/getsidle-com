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
    private final boolean profileVerified;

    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct) {
        this(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis, distanceBucket,
                direct, "", "", 0L, false);
    }

    /**
     * The same peer, plus whatever it has said about its own name.
     *
     * <p>{@code profileVerified} is stored because it is a fact worth remembering across a restart: the
     * signature was checked against this peer's key when the frame arrived. A name that failed the check is
     * never stored at all, so a stored name with a false flag is a name from an older release, and the
     * screens treat both the same way — they show the hash instead.
     */
    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct, String username, String photoDigest,
                       long profileAtMillis, boolean profileVerified) {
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
        this.profileVerified = profileVerified;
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

    public PeerProfile withSeen(long seenAt, int bucket, boolean isDirect) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, seenAt,
                bucket, isDirect, username, photoDigest, profileAtMillis, profileVerified);
    }

    public PeerProfile withInterests(Set<String> newInterests, long seenAt, int bucket) {
        return new PeerProfile(identityHash, publicKey, newInterests, observedAtMillis, seenAt,
                bucket, direct, username, photoDigest, profileAtMillis, profileVerified);
    }

    /**
     * The name this peer signed for itself, with the instant it was set.
     *
     * <p>The caller has already checked the signature; this method only records the result. A name with
     * {@code verified == false} is kept rather than dropped so that an upgrade from an older release can
     * fill the flag in once a fresh frame arrives, but no screen shows it.
     */
    public PeerProfile withName(String signedName, String portraitDigest, long setAtMillis,
            boolean verified) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis,
                distanceBucket, direct, signedName, portraitDigest, setAtMillis, verified);
    }

    /** True when a name has been checked and may be shown; the hash is shown otherwise. */
    public boolean hasVerifiedName() {
        return profileVerified && !username.isEmpty();
    }

    /** The name this peer claims, whether or not it has been checked. Empty when it claims none. */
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

    public boolean profileVerified() {
        return profileVerified;
    }
}
