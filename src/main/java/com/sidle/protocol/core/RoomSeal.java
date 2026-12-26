package com.sidle.protocol.core;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The room key's real work: sealing the conversation so that only the members of one room can read it.
 *
 * <p>Every message already travels inside an envelope sealed to one phone with ECDH, which is enough to
 * stop a relay reading it — but not enough to make a room private, because it cannot tell a member from
 * an invited guest from somebody who was removed last week and kept the old state. The room layer fixes
 * that: the message body is sealed a second time, under the room's current key generation, and that
 * generation is only ever handed to phones that are members right now (see {@code RoomKeyFrame}). An
 * envelope is therefore addressed to a person; a room message is readable only by people.
 *
 * <p>Two layers, two jobs. The outer envelope answers "may this phone receive it"; the inner key answers
 * "may this phone read it". A removed member can still be addressed by mistake — a stale profile, a
 * relay that has not heard the news — and the inner layer makes that mistake harmless.
 *
 * <p>The line looks like this, and everything in it is authenticated as associated data, so a header
 * cannot be edited to point at another room or another generation:
 *
 * <pre>
 *   \u0001RS1:&lt;room&gt;:&lt;epoch&gt;:&lt;keyId&gt;:&lt;base64url(iv‖ciphertext‖tag)&gt;
 * </pre>
 *
 * <p>Older peers send the plain {@code RoomMessage} line, and this app still reads it: a room does not
 * become unreadable because one phone has not updated. Sending upgrades only when a key is held, so a
 * phone that has never received a generation keeps working exactly as it did in 1.3.0.
 */
public final class RoomSeal {

    /** Marks a room body sealed under a room key. Cannot occur in typed text. */
    public static final String MARKER = "\u0001RS1:";

    /** Room id, epoch, key id, and a body far smaller than any message this app accepts. */
    public static final int MAX_SEALED_CHARS = 8 * 1024;

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final SecureRandom RANDOM = new SecureRandom();

    private RoomSeal() {
    }

    /** True when this text is a room body sealed under a room key rather than a plain message. */
    public static boolean looksSealed(String text) {
        return text != null && text.startsWith(MARKER);
    }

    /**
     * Seals one message body under one generation.
     *
     * @param room      the room the body belongs to, carried in the header so the receiver knows which
     *                  key ring to reach for without trying every room it knows
     * @param plaintext the {@code RoomMessage} line, already built by the core
     * @param key       the room's current generation
     */
    public static String seal(GroupId room, String plaintext, RoomKey key) {
        if (room == null || key == null) {
            throw new IllegalArgumentException("Sealing a room message needs a room and a key");
        }
        String header = MARKER + room.value() + ":" + key.epoch() + ":" + key.keyId();
        byte[] iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key.key(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(header.getBytes(StandardCharsets.US_ASCII));
            byte[] sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            ByteArrayOutputStream joined = new ByteArrayOutputStream(iv.length + sealed.length);
            joined.write(iv, 0, iv.length);
            joined.write(sealed, 0, sealed.length);
            return header + ":" + base64Url(joined.toByteArray());
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException("This phone cannot seal with AES-GCM", failure);
        }
    }

    /**
     * Which room a sealed body belongs to, without opening it. Used to look up the right key ring; the
     * caller still has to open it, which is what actually authenticates the contents.
     */
    public static GroupId roomOf(String text) {
        String[] parts = split(text);
        return GroupId.of(parts[0]);
    }

    /**
     * Opens a sealed body with any generation this phone holds.
     *
     * <p>The header names a generation, which is the fast path, but the generation is never trusted on
     * its own: AES-GCM authenticates, so trying a few keys is safe and a wrong guess simply fails. That
     * makes the reader forgiving about a stale epoch and unforgiving about a forged body, which is the
     * right way round.
     */
    public static String open(String text, RoomKeyRing ring) {
        if (ring == null) {
            throw new IllegalStateException("This phone holds no key for that room yet");
        }
        String[] parts = split(text);
        int epoch = parseEpoch(parts[1]);
        String keyId = parts[2];
        byte[] joined;
        try {
            joined = java.util.Base64.getUrlDecoder().decode(parts[3].getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException notBase64) {
            throw new IllegalStateException("A sealed room body is not base64url", notBase64);
        }
        if (joined.length <= IV_BYTES) {
            throw new IllegalStateException("A sealed room body is too short to hold anything");
        }
        String header = MARKER + parts[0] + ":" + parts[1] + ":" + keyId;
        RoomKey named = ring.keyFor(epoch);
        if (named != null && named.keyId().equals(keyId)) {
            String opened = tryOpen(joined, header, named);
            if (opened != null) {
                return opened;
            }
        }
        // The header disagreed with what this phone holds — a relay or an old peer may have re-wrapped
        // it. Try the generations held, newest first, and let the tag decide.
        for (int candidate = ring.currentEpoch(); candidate >= 0; candidate--) {
            RoomKey key = ring.keyFor(candidate);
            if (key == null || (key.epoch() == epoch && key.keyId().equals(keyId))) {
                continue;
            }
            String opened = tryOpen(joined, header, key);
            if (opened != null) {
                return opened;
            }
        }
        throw new IllegalStateException("This phone holds no generation that opens that message");
    }

    /**
     * The same attempt, but "this phone cannot open it" is an answer rather than an exception.
     *
     * <p>A held body is not an error: it is an envelope waiting for a key. Only a caller that has already
     * decided it should be able to read something is helped by an exception; a caller that is trying bodies
     * against the keys it happens to hold wants a null back and to keep waiting.
     */
    public static String tryOpen(String text, RoomKeyRing ring) {
        try {
            return open(text, ring);
        } catch (IllegalStateException noGenerationOpens) {
            return null;
        }
    }

    private static String tryOpen(byte[] joined, String header, RoomKey key) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key.key(), "AES"),
                    new GCMParameterSpec(TAG_BITS, joined, 0, IV_BYTES));
            cipher.updateAAD(header.getBytes(StandardCharsets.US_ASCII));
            byte[] plain = cipher.doFinal(joined, IV_BYTES, joined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (GeneralSecurityException wrongKey) {
            return null;
        }
    }

    private static String[] split(String text) {
        if (text == null) {
            throw new IllegalArgumentException("A sealed room body must not be null");
        }
        if (text.length() > MAX_SEALED_CHARS) {
            throw new IllegalArgumentException("A sealed room body is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a sealed room body");
        }
        String body = text.substring(MARKER.length());
        String[] parts = body.split(":", -1);
        if (parts.length != 4) {
            throw new IllegalArgumentException("A sealed room body has 4 fields, found " + parts.length);
        }
        return parts;
    }

    private static int parseEpoch(String value) {
        try {
            int epoch = Integer.parseInt(value);
            if (epoch < 0) {
                throw new IllegalArgumentException("An epoch is never negative");
            }
            return epoch;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("A sealed room body has no usable epoch", invalid);
        }
    }

    private static String base64Url(byte[] bytes) {
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
