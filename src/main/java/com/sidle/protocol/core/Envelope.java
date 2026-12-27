package com.sidle.protocol.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.util.Arrays;
import java.util.Base64;

/**
 * Immutable encrypted store-and-forward payload. Version 1 is retained for historical decoding;
 * version 2 adds an ML-KEM ciphertext and recipient key id to the classical ECDH envelope.
 */
public final class Envelope {
    public static final int MAGIC = 0x464E3101;
    public static final byte VERSION = 1;
    public static final byte HYBRID_VERSION = 2;
    public static final byte TYPE_MESSAGE = 1;
    public static final int MAX_WIRE_BYTES = 48 * 1024;
    public static final int KEM_KEY_ID_BYTES = 32;
    public static final int KEM_CIPHERTEXT_BYTES = 1088;

    private final byte version;
    private final long createdAtMillis;
    private final long expiresAtMillis;
    private final byte[] messageId;
    private final byte[] senderId;
    private final byte[] recipientId;
    private final byte[] senderPublicKey;
    private final byte[] ephemeralPublicKey;
    private final byte[] kemKeyId;
    private final byte[] kemCiphertext;
    private final byte[] iv;
    private final byte[] ciphertext;
    private final byte[] signature;

    public Envelope(long createdAtMillis, long expiresAtMillis, byte[] messageId,
                    byte[] senderId, byte[] recipientId, byte[] senderPublicKey,
                    byte[] ephemeralPublicKey, byte[] iv, byte[] ciphertext,
                    byte[] signature) {
        this(VERSION, createdAtMillis, expiresAtMillis, messageId, senderId, recipientId,
                senderPublicKey, ephemeralPublicKey, new byte[0], new byte[0], iv,
                ciphertext, signature);
    }

    public Envelope(byte version, long createdAtMillis, long expiresAtMillis, byte[] messageId,
                    byte[] senderId, byte[] recipientId, byte[] senderPublicKey,
                    byte[] ephemeralPublicKey, byte[] kemKeyId, byte[] kemCiphertext,
                    byte[] iv, byte[] ciphertext, byte[] signature) {
        if (version != VERSION && version != HYBRID_VERSION) {
            throw new IllegalArgumentException("Unsupported envelope version");
        }
        this.version = version;
        this.createdAtMillis = createdAtMillis;
        this.expiresAtMillis = expiresAtMillis;
        this.messageId = copy(messageId, 16, "messageId");
        this.senderId = copy(senderId, 32, "senderId");
        this.recipientId = copy(recipientId, 32, "recipientId");
        this.senderPublicKey = bounded(senderPublicKey, 512, "senderPublicKey");
        this.ephemeralPublicKey = bounded(ephemeralPublicKey, 512, "ephemeralPublicKey");
        this.kemKeyId = version == HYBRID_VERSION
                ? copy(kemKeyId, KEM_KEY_ID_BYTES, "kemKeyId") : empty(kemKeyId, "kemKeyId");
        this.kemCiphertext = version == HYBRID_VERSION
                ? copy(kemCiphertext, KEM_CIPHERTEXT_BYTES, "kemCiphertext")
                : empty(kemCiphertext, "kemCiphertext");
        this.iv = copy(iv, 12, "iv");
        this.ciphertext = bounded(ciphertext, MAX_WIRE_BYTES, "ciphertext");
        this.signature = bounded(signature, 512, "signature");
    }

    public byte version() {
        return version;
    }

    public boolean isHybrid() {
        return version == HYBRID_VERSION;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    public long expiresAtMillis() {
        return expiresAtMillis;
    }

    public byte[] messageId() {
        return messageId.clone();
    }

    public String messageIdHex() {
        return hex(messageId);
    }

    public byte[] senderId() {
        return senderId.clone();
    }

    public String senderIdHex() {
        return hex(senderId);
    }

    public byte[] recipientId() {
        return recipientId.clone();
    }

    public String recipientIdHex() {
        return hex(recipientId);
    }

    public byte[] senderPublicKey() {
        return senderPublicKey.clone();
    }

    public byte[] ephemeralPublicKey() {
        return ephemeralPublicKey.clone();
    }

    public byte[] kemKeyId() {
        return kemKeyId.clone();
    }

    public byte[] kemCiphertext() {
        return kemCiphertext.clone();
    }

    public byte[] iv() {
        return iv.clone();
    }

    public byte[] ciphertext() {
        return ciphertext.clone();
    }

    public byte[] signature() {
        return signature.clone();
    }

    /** Version 1 AAD is byte-for-byte unchanged; version 2 authenticates its complete header. */
    public byte[] aad() {
        if (version == VERSION) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            out.write(senderId, 0, senderId.length);
            out.write(recipientId, 0, recipientId.length);
            out.write(messageId, 0, messageId.length);
            writeLong(out, createdAtMillis);
            writeLong(out, expiresAtMillis);
            return out.toByteArray();
        }
        return encodeHybrid(false, false);
    }

    /** Bytes covered by the sender's signature (everything except the signature itself). */
    public byte[] signedBytes() {
        return encode(false);
    }

    public byte[] toBytes() {
        return encode(true);
    }

    public String toWire() {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(toBytes());
    }

    public static Envelope fromWire(String wire) {
        if (wire == null) {
            throw new IllegalArgumentException("Envelope is null");
        }
        if (wire.length() > MAX_WIRE_BYTES * 2) {
            throw new IllegalArgumentException("Envelope is too large");
        }
        byte[] decoded = Base64.getUrlDecoder().decode(wire);
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(decoded).equals(wire)) {
            throw new IllegalArgumentException("Envelope must use canonical unpadded base64url");
        }
        return fromBytes(decoded);
    }

    public static Envelope fromBytes(byte[] bytes) {
        if (bytes == null || bytes.length < 150 || bytes.length > MAX_WIRE_BYTES) {
            throw new IllegalArgumentException("Invalid envelope size");
        }
        try {
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(bytes));
            if (in.readInt() != MAGIC) {
                throw new IllegalArgumentException("Bad envelope magic");
            }
            byte version = in.readByte();
            if (version != VERSION && version != HYBRID_VERSION) {
                throw new IllegalArgumentException("Unsupported envelope version");
            }
            if (in.readByte() != TYPE_MESSAGE) {
                throw new IllegalArgumentException("Unsupported envelope type");
            }
            if (in.readShort() != 0) {
                throw new IllegalArgumentException("Unknown envelope flags");
            }
            long created = in.readLong();
            long expires = in.readLong();
            byte[] messageId = readExact(in, 16);
            byte[] senderId = readExact(in, 32);
            byte[] recipientId = readExact(in, 32);
            byte[] senderPublic = readSized(in, 512);
            byte[] ephemeralPublic = readSized(in, 512);
            byte[] kemKeyId = new byte[0];
            byte[] kemCiphertext = new byte[0];
            if (version == HYBRID_VERSION) {
                kemKeyId = readExact(in, KEM_KEY_ID_BYTES);
                kemCiphertext = readSized(in, KEM_CIPHERTEXT_BYTES);
            }
            byte[] iv = readExact(in, 12);
            byte[] ciphertext = readSized(in, MAX_WIRE_BYTES);
            byte[] signature = readSized(in, 512);
            if (in.read() != -1) {
                throw new IllegalArgumentException("Trailing envelope bytes");
            }
            return new Envelope(version, created, expires, messageId, senderId, recipientId,
                    senderPublic, ephemeralPublic, kemKeyId, kemCiphertext, iv,
                    ciphertext, signature);
        } catch (IllegalArgumentException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalArgumentException("Malformed envelope", failure);
        }
    }

    private byte[] encode(boolean includeSignature) {
        return encodeHybrid(includeSignature, true);
    }

    private byte[] encodeHybrid(boolean includeSignature, boolean includeCiphertext) {
        try {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            DataOutputStream out = new DataOutputStream(buffer);
            out.writeInt(MAGIC);
            out.writeByte(version);
            out.writeByte(TYPE_MESSAGE);
            out.writeShort(0);
            out.writeLong(createdAtMillis);
            out.writeLong(expiresAtMillis);
            out.write(messageId);
            out.write(senderId);
            out.write(recipientId);
            writeSized(out, senderPublicKey);
            writeSized(out, ephemeralPublicKey);
            if (version == HYBRID_VERSION) {
                out.write(kemKeyId);
                writeSized(out, kemCiphertext);
            }
            out.write(iv);
            if (includeCiphertext) {
                writeSized(out, ciphertext);
                if (includeSignature) {
                    writeSized(out, signature);
                }
            }
            out.flush();
            return buffer.toByteArray();
        } catch (Exception impossible) {
            throw new IllegalStateException("Envelope serialization failed", impossible);
        }
    }

    private static void writeSized(DataOutputStream out, byte[] value) throws Exception {
        out.writeShort(value.length);
        out.write(value);
    }

    private static byte[] readSized(DataInputStream in, int maximum) throws Exception {
        int length = in.readUnsignedShort();
        if (length > maximum) {
            throw new IllegalArgumentException("Envelope field is too large");
        }
        return readExact(in, length);
    }

    private static byte[] readExact(DataInputStream in, int length) throws Exception {
        byte[] value = new byte[length];
        in.readFully(value);
        return value;
    }

    private static byte[] copy(byte[] value, int expected, String name) {
        if (value == null || value.length != expected) {
            throw new IllegalArgumentException(name + " must be " + expected + " bytes");
        }
        return value.clone();
    }

    private static byte[] empty(byte[] value, String name) {
        if (value == null || value.length != 0) {
            throw new IllegalArgumentException(name + " is only present in hybrid envelopes");
        }
        return new byte[0];
    }

    private static byte[] bounded(byte[] value, int maximum, String name) {
        if (value == null || value.length == 0 || value.length > maximum) {
            throw new IllegalArgumentException(name + " has an invalid size");
        }
        return value.clone();
    }

    private static void writeLong(ByteArrayOutputStream out, long value) {
        out.write((int) (value >>> 56) & 0xff);
        out.write((int) (value >>> 48) & 0xff);
        out.write((int) (value >>> 40) & 0xff);
        out.write((int) (value >>> 32) & 0xff);
        out.write((int) (value >>> 24) & 0xff);
        out.write((int) (value >>> 16) & 0xff);
        out.write((int) (value >>> 8) & 0xff);
        out.write((int) value & 0xff);
    }

    public static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        final char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = alphabet[value >>> 4];
            out[i * 2 + 1] = alphabet[value & 0x0f];
        }
        return new String(out);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Envelope
                && Arrays.equals(messageId, ((Envelope) other).messageId);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(messageId);
    }
}
