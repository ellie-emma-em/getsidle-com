package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Privacy-preserving identity. Raw inputs are hashed immediately and never retained.
 * Only identityHash() is exposed for equality, logs, and wire payloads.
 */
public final class Identity {
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final String identityHash;

    public Identity(String ownIdentity, String peerIdentity) {
        if (ownIdentity == null || peerIdentity == null) {
            throw new NullPointerException("Identity inputs must not be null");
        }
        String ownHash = sha256(ownIdentity);
        String peerHash = sha256(peerIdentity);
        this.identityHash = sha256(ownHash.length() + ":" + ownHash + peerHash);
    }

    private Identity(String identityHash) {
        if (identityHash == null || !identityHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Identity hash must be 64 lowercase hex characters");
        }
        this.identityHash = identityHash;
    }

    public static Identity of(String ownIdentity, String peerIdentity) {
        return new Identity(ownIdentity, peerIdentity);
    }

    /** Reconstitutes an identity from its canonical wire token. */
    public static Identity fromIdentityHash(String identityHash) {
        return new Identity(identityHash);
    }

    public String identityHash() {
        return identityHash;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Identity
                && identityHash.equals(((Identity) other).identityHash);
    }

    @Override
    public int hashCode() {
        return identityHash.hashCode();
    }

    /** Privacy-preserving: never includes either raw identity input. */
    @Override
    public String toString() {
        return "Identity(hash=" + identityHash + ")";
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] bytes = digest.digest(value.getBytes(StandardCharsets.UTF_8));
            char[] encoded = new char[bytes.length * 2];
            for (int i = 0; i < bytes.length; i++) {
                int unsigned = bytes[i] & 0xff;
                encoded[i * 2] = HEX[unsigned >>> 4];
                encoded[i * 2 + 1] = HEX[unsigned & 0x0f];
            }
            return new String(encoded);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the Java platform", impossible);
        }
    }
}
