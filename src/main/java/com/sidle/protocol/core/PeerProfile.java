package com.sidle.protocol.core;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/** Public, wire-visible information learned from a peer. */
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
    private final byte[] kemPublicKey;
    private final long kemGeneration;
    private final String kemSignature;

    /** What a phone learns from hearing somebody, before any signed profile arrives. */
    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct) {
        this(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis, distanceBucket,
                direct, "", "", 0L, null, 0L, "");
    }

    /**
     * A peer whose name and portrait digest arrived in a profile this phone verified.
     *
     * <p>The name reached here only after the signature checked out. Callers must not use these
     * constructors for a name they have merely received.
     */
    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct, String username, String photoDigest,
                       long profileAtMillis) {
        this(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis, distanceBucket,
                direct, username, photoDigest, profileAtMillis, null, 0L, "");
    }

    /** A peer with an authenticated hybrid-confidentiality capability, when one is known. */
    public PeerProfile(String identityHash, byte[] publicKey, Set<String> interests,
                       long observedAtMillis, long lastSeenMillis, int distanceBucket,
                       boolean direct, String username, String photoDigest,
                       long profileAtMillis, byte[] kemPublicKey, long kemGeneration,
                       String kemSignature) {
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
        this.kemPublicKey = kemPublicKey == null ? null : kemPublicKey.clone();
        this.kemGeneration = kemPublicKey == null ? 0L : kemGeneration;
        this.kemSignature = kemSignature == null ? "" : kemSignature;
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

    public byte[] kemPublicKey() {
        return kemPublicKey == null ? null : kemPublicKey.clone();
    }

    public boolean hasHybridKey() {
        return kemPublicKey != null && kemPublicKey.length > 0 && kemGeneration > 0;
    }

    public long kemGeneration() {
        return kemGeneration;
    }

    public String kemSignature() {
        return kemSignature;
    }

    public PeerProfile withHybridKey(byte[] newPublicKey, long generation, String signature) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis,
                distanceBucket, direct, username, photoDigest, profileAtMillis,
                newPublicKey, generation, signature);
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
                bucket, isDirect, username, photoDigest, profileAtMillis,
                kemPublicKey, kemGeneration, kemSignature);
    }

    public PeerProfile withInterests(Set<String> newInterests, long seenAt, int bucket) {
        return new PeerProfile(identityHash, publicKey, newInterests, observedAtMillis, seenAt,
                bucket, direct, username, photoDigest, profileAtMillis,
                kemPublicKey, kemGeneration, kemSignature);
    }

    /**
     * The same peer with the name and portrait from a verified profile.
     *
     * <p>Name and portrait travel as a pair: a profile that changed one but kept the other would
     * let an old name sit beside a new face, so both are replaced together at the stated time.
     */
    public PeerProfile withName(String signedName, String portraitDigest, long setAtMillis) {
        return new PeerProfile(identityHash, publicKey, interests, observedAtMillis, lastSeenMillis,
                distanceBucket, direct, signedName, portraitDigest, setAtMillis,
                kemPublicKey, kemGeneration, kemSignature);
    }

    /** Whether a signed name has been accepted for this peer, as opposed to a bare address. */
    public boolean hasVerifiedName() {
        return !username.isEmpty();
    }

    /** The verified name, or the empty string when none has been proven. */
    public String username() {
        return username;
    }

    /** Digest of the portrait that belongs with the verified name; empty when there is none. */
    public String photoDigest() {
        return photoDigest;
    }

    /** When the verified profile was signed, so an older one cannot overwrite a newer one. */
    public long profileAtMillis() {
        return profileAtMillis;
    }
}
