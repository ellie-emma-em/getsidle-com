package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The immutable identifier of a group conversation.
 *
 * <p>A group's identifier is created once and never changes. Membership, history, routing and the
 * receipts in {@link DeliveryLedger} all key on this value. The human-readable group name is
 * presentation only: any member may change it at any time and nothing in the protocol depends on
 * it, so a rename can never split or merge a group.
 *
 * <p>128 bits of hex is enough to name a room for the lifetime of this protocol and short enough to
 * sit inside a frame without crowding out the payload.
 */
public final class GroupId {
    private static final char[] HEX = "0123456789abcdef".toCharArray();
    private static final int CANONICAL_LENGTH = 32;

    private final String value;

    private GroupId(String value) {
        if (value == null) {
            throw new NullPointerException("Group id must not be null");
        }
        if (!value.matches("[0-9a-f]{" + CANONICAL_LENGTH + "}")) {
            throw new IllegalArgumentException(
                    "Group id must be " + CANONICAL_LENGTH + " lowercase hex characters");
        }
        this.value = value;
    }

    /** Reconstitutes a group identifier from its canonical wire token. */
    public static GroupId of(String canonical) {
        return new GroupId(canonical);
    }

    /**
     * Creates a group identifier from a seed that every founder would agree on, such as the creating
     * identity plus a creation nonce. Deterministic, so two phones that derive the same seed reach
     * the same room instead of forking it.
     */
    public static GroupId fromSeed(String seed) {
        if (seed == null) {
            throw new NullPointerException("Seed must not be null");
        }
        byte[] digest = sha256(seed.getBytes(StandardCharsets.UTF_8));
        StringBuilder hex = new StringBuilder(CANONICAL_LENGTH);
        for (int i = 0; i < CANONICAL_LENGTH / 2; i++) {
            int unsigned = digest[i] & 0xff;
            hex.append(HEX[unsigned >>> 4]);
            hex.append(HEX[unsigned & 0x0f]);
        }
        return new GroupId(hex.toString());
    }

    public String value() {
        return value;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof GroupId && value.equals(((GroupId) other).value);
    }

    @Override
    public int hashCode() {
        return value.hashCode();
    }

    @Override
    public String toString() {
        return "GroupId(" + value + ")";
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
    }
}
