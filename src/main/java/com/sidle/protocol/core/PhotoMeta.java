package com.sidle.protocol.core;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * What a portrait is allowed to be, and what a phone is allowed to store about it.
 *
 * <p>The rules live here rather than in the app because they are the privacy decision: a photo that
 * travelled is a photo somebody asked for, it is a JPEG, its long edge is at most 1280 px, and it is
 * small enough that one transfer is a few dozen frames rather than a thousand. The digest is the
 * identity of the image -- the same bytes always hash the same -- so a profile can announce a portrait
 * before anybody has it, and a receiver can prove that what arrived is what was announced.
 *
 * <p>Dimensions are read out of the JPEG frame header, which means a 6000 px photo is refused without
 * ever being decoded into a bitmap. That matters on a phone: the check has to cost less than the
 * mistake it is preventing.
 */
public final class PhotoMeta {

    /** Long edge in pixels. A 720p-ish portrait is recognisable on a 6-inch screen. */
    public static final int MAX_LONG_EDGE = 1280;

    /** Bytes after transcoding. Roughly 200 KB of JPEG at quality 82 for a busy 1280 px photo. */
    public static final int MAX_BYTES = 220_000;

    /** Below this it is not a photo, it is a header or a mistake. */
    public static final int MIN_BYTES = 256;

    /** SHA-256 in lowercase hex, the same shape the identity hash uses. */
    public static final int DIGEST_HEX = 64;

    private static final int[] START_OF_FRAME = {
            0xc0, 0xc1, 0xc2, 0xc3, 0xc5, 0xc6, 0xc7, 0xc9, 0xca, 0xcb, 0xcd, 0xce, 0xcf
    };

    private final String digest;
    private final int width;
    private final int height;
    private final int byteLength;

    private PhotoMeta(String digest, int width, int height, int byteLength) {
        this.digest = digest;
        this.width = width;
        this.height = height;
        this.byteLength = byteLength;
    }

    /**
     * The one door a photo goes through: bytes in, a digest and a size out, or a refusal naming the rule
     * that was broken. A caller that stores an image without calling this has stored an unbounded one.
     */
    public static PhotoMeta inspect(byte[] jpeg) {
        if (jpeg == null) {
            throw new NullPointerException("Photo bytes must not be null");
        }
        if (jpeg.length < MIN_BYTES) {
            throw new IllegalArgumentException("A photo is at least " + MIN_BYTES + " bytes");
        }
        if (jpeg.length > MAX_BYTES) {
            throw new IllegalArgumentException("A photo is at most " + MAX_BYTES + " bytes");
        }
        if (!looksLikeJpeg(jpeg)) {
            throw new IllegalArgumentException("A photo starts with the JPEG marker");
        }
        int[] edges = dimensions(jpeg);
        int longEdge = Math.max(edges[0], edges[1]);
        if (longEdge > MAX_LONG_EDGE) {
            throw new IllegalArgumentException("A photo's long edge is at most " + MAX_LONG_EDGE + " px");
        }
        return new PhotoMeta(digestOf(jpeg), edges[0], edges[1], jpeg.length);
    }

    /** True when these bytes are a JPEG at all: the first three bytes decide, before anything is read. */
    public static boolean looksLikeJpeg(byte[] bytes) {
        return bytes != null && bytes.length >= 3
                && (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
    }

    /** SHA-256 over the exact bytes, lowercase hex. Nothing else identifies an image on the wire. */
    public static String digestOf(byte[] bytes) {
        if (bytes == null) {
            throw new NullPointerException("Bytes must not be null");
        }
        return hex(sha256(bytes));
    }

    /** True when this digest is the one these bytes hash to, which is how a transfer proves itself. */
    public static boolean matches(String digest, byte[] bytes) {
        return digest != null && !digest.isEmpty() && digestOf(bytes).equals(digest);
    }

    public static boolean looksLikeDigest(String value) {
        if (value == null || value.length() != DIGEST_HEX) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    /** A refusal for a digest that is not a digest, rather than a silent empty string. */
    public static String requireDigest(String value) {
        if (!looksLikeDigest(value)) {
            throw new IllegalArgumentException("A photo digest is 64 lowercase hex characters");
        }
        return value;
    }

    public String digest() {
        return digest;
    }

    public int width() {
        return width;
    }

    public int height() {
        return height;
    }

    public int longEdge() {
        return Math.max(width, height);
    }

    public int byteLength() {
        return byteLength;
    }

    /** True when the image is portrait. Screens size the sheet from this, not from the pixels. */
    public boolean isPortrait() {
        return height > width;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PhotoMeta && digest.equals(((PhotoMeta) other).digest);
    }

    @Override
    public int hashCode() {
        return digest.hashCode();
    }

    /** Never prints pixels or bytes; the digest and the size are all a log line needs. */
    @Override
    public String toString() {
        return "PhotoMeta(" + digest.substring(0, 12) + ", " + width + "x" + height + ", "
                + byteLength + " bytes)";
    }

    private static int[] dimensions(byte[] bytes) {
        int at = 2;
        while (at + 1 < bytes.length) {
            if ((bytes[at] & 0xff) != 0xff) {
                throw new IllegalArgumentException("A JPEG segment starts with 0xFF");
            }
            int marker = bytes[at + 1] & 0xff;
            at += 2;
            if (marker == 0xff) {
                // A fill byte: the marker is the next 0xFF.
                at -= 1;
                continue;
            }
            if (marker == 0xd8 || marker == 0x01 || (marker >= 0xd0 && marker <= 0xd7)) {
                continue;
            }
            if (marker == 0xd9 || marker == 0xda) {
                break;
            }
            if (at + 1 >= bytes.length) {
                break;
            }
            int length = ((bytes[at] & 0xff) << 8) | (bytes[at + 1] & 0xff);
            if (length < 2) {
                throw new IllegalArgumentException("A JPEG segment declares a length below two");
            }
            if (isStartOfFrame(marker)) {
                if (at + 6 >= bytes.length) {
                    break;
                }
                int height = ((bytes[at + 3] & 0xff) << 8) | (bytes[at + 4] & 0xff);
                int width = ((bytes[at + 5] & 0xff) << 8) | (bytes[at + 6] & 0xff);
                if (width <= 0 || height <= 0) {
                    throw new IllegalArgumentException("A photo has a width and a height");
                }
                return new int[]{width, height};
            }
            at += length;
        }
        throw new IllegalArgumentException("No JPEG frame header, so no dimensions to check");
    }

    private static boolean isStartOfFrame(int marker) {
        for (int candidate : START_OF_FRAME) {
            if (candidate == marker) {
                return true;
            }
        }
        return false;
    }

    private static byte[] sha256(byte[] bytes) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(bytes);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    private static String hex(byte[] bytes) {
        char[] out = new char[bytes.length * 2];
        final char[] alphabet = "0123456789abcdef".toCharArray();
        for (int i = 0; i < bytes.length; i++) {
            int value = bytes[i] & 0xff;
            out[i * 2] = alphabet[value >>> 4];
            out[i * 2 + 1] = alphabet[value & 0x0f];
        }
        return new String(out);
    }
}
