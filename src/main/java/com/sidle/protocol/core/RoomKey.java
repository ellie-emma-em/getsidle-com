package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;

/**
 * One generation of a private room's symmetric key.
 *
 * <p>The key is 256 bits and it belongs to a room, never to a person: every accepted member holds the
 * same key for the same epoch, which is what lets {@code n} people read one conversation while the
 * phones that merely carry their frames cannot. Relaying is therefore blind by construction — a
 * relay forwards ciphertext it has no key for.
 *
 * <p>Keys rotate. Each membership change produces a new {@link #epoch()}, and the previous generations
 * are kept by the phones that already had them so old messages stay readable. A member who revokes
 * never receives the new generation, so everything said after they left is sealed against them while
 * the history they were part of remains theirs.
 *
 * <p>{@link #keyId()} is the public name of a generation: derived from the key, safe to put on the
 * wire, and enough for a receiver to know which key to try without revealing anything about it.
 */
public final class RoomKey {
    /** 256-bit key material. */
    public static final int KEY_BYTES = 32;

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private final int epoch;
    private final byte[] key;
    private final String keyId;

    private RoomKey(int epoch, byte[] key) {
        if (epoch < 0) {
            throw new IllegalArgumentException("Epoch must be non-negative");
        }
        if (key == null) {
            throw new NullPointerException("Key material must not be null");
        }
        if (key.length != KEY_BYTES) {
            throw new IllegalArgumentException("Room keys are " + KEY_BYTES + " bytes");
        }
        this.epoch = epoch;
        this.key = Arrays.copyOf(key, key.length);
        this.keyId = deriveKeyId(epoch, this.key);
    }

    /**
     * Derives a generation from shared entropy — the value the room hands to a newly accepted member,
     * wrapped to them individually. Deterministic, so every member holding the same entropy computes
     * the same key for the same epoch and no key ever has to be published.
     */
    public static RoomKey fromMaterial(byte[] material, int epoch) {
        if (material == null) {
            throw new NullPointerException("Material must not be null");
        }
        if (material.length == 0) {
            throw new IllegalArgumentException("Material must not be empty");
        }
        return new RoomKey(epoch, sha256(concat(material, epoch)));
    }

    /** Reconstitutes a stored generation, as needed to reopen history. */
    public static RoomKey restore(int epoch, byte[] key) {
        return new RoomKey(epoch, key);
    }

    /** Reconstitutes a generation read back from an export. */
    public static RoomKey decode(int epoch, String encodedKey) {
        byte[] decoded = base64UrlDecode(encodedKey);
        if (decoded.length != KEY_BYTES) {
            throw new IllegalArgumentException("Encoded room key must decode to " + KEY_BYTES + " bytes");
        }
        return new RoomKey(epoch, decoded);
    }

    /** The generation number: 0 at founding, incremented on every membership change. */
    public int epoch() {
        return epoch;
    }

    /** Public, key-derived name of this generation; safe to name on the wire. */
    public String keyId() {
        return keyId;
    }

    /** This generation's bytes as unpadded base64url, for writing into an export. */
    public String encodedKey() {
        return base64Url(key);
    }

    /** Key bytes for the encryption adapter. A copy, so a caller cannot mutate the value. */
    public byte[] key() {
        return Arrays.copyOf(key, key.length);
    }

    private static String deriveKeyId(int epoch, byte[] key) {
        byte[] digest = sha256(concat(key, epoch));
        StringBuilder hex = new StringBuilder(16);
        for (int i = 0; i < 8; i++) {
            int unsigned = digest[i] & 0xff;
            hex.append(HEX[unsigned >>> 4]);
            hex.append(HEX[unsigned & 0x0f]);
        }
        return hex.toString();
    }

    private static byte[] concat(byte[] material, int epoch) {
        byte[] epochBytes = new byte[4];
        epochBytes[0] = (byte) (epoch >>> 24);
        epochBytes[1] = (byte) (epoch >>> 16);
        epochBytes[2] = (byte) (epoch >>> 8);
        epochBytes[3] = (byte) epoch;
        byte[] joined = new byte[material.length + epochBytes.length];
        System.arraycopy(material, 0, joined, 0, material.length);
        System.arraycopy(epochBytes, 0, joined, material.length, epochBytes.length);
        return joined;
    }

    private static byte[] sha256(byte[] input) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RoomKey)) {
            return false;
        }
        RoomKey that = (RoomKey) other;
        return epoch == that.epoch && Arrays.equals(key, that.key);
    }

    @Override
    public int hashCode() {
        return 31 * epoch + Arrays.hashCode(key);
    }

    /** Never prints key material. */
    @Override
    public String toString() {
        return "RoomKey(epoch=" + epoch + ", keyId=" + keyId + ")";
    }

    /** Encodes bytes as unpadded base64url, for stored exports only. */
    static String base64Url(byte[] bytes) {
        String encoded = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        return encoded;
    }

    /** Decodes unpadded base64url produced by {@link #base64Url(byte[])}. */
    static byte[] base64UrlDecode(String value) {
        if (value == null) {
            throw new NullPointerException("Encoded value must not be null");
        }
        return java.util.Base64.getUrlDecoder().decode(value.trim().getBytes(StandardCharsets.UTF_8));
    }
}
