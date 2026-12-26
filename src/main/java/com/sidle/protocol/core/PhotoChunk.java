package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * One piece of a JPEG on its way to the phone that asked for it.
 *
 * <p>A 150 KB photo does not fit in one envelope and would not survive one BLE connection anyway, so it
 * travels as numbered pieces of a named transfer. The transfer is named by the first 16 hex of the
 * image's digest, which makes a retry the same transfer rather than a second one: the receiver can tell
 * "this is piece 4 again" from "this is a different photo".
 *
 * <p>Pieces are padded to a fixed size except the last, and every piece carries the digest, the index and
 * the count. Nothing about the image is trusted: a receiver assembles the bytes, hashes them and compares,
 * so a piece that was altered in flight, or a whole transfer assembled out of two different images,
 * fails to arrive rather than arrives wrong.
 */
public final class PhotoChunk {

    /** Cannot appear in typed text, so a chunk can never be mistaken for a message. */
    public static final String MARKER = "\u0001PC1|";

    /** Raw bytes per piece before base64: 1024 becomes 1366 characters, one comfortable envelope. */
    public static final int CHUNK_BYTES = 1024;

    /** 260 pieces is 266 KB, which is every photo that can pass {@link PhotoMeta}. */
    public static final int MAX_CHUNKS = 260;

    /** Digest, transfer, index, count, data and separators. */
    public static final int MAX_FRAME_CHARS = 2400;

    private final String digest;
    private final String transfer;
    private final int index;
    private final int total;
    private final byte[] data;

    private PhotoChunk(String digest, String transfer, int index, int total, byte[] data) {
        this.digest = digest;
        this.transfer = transfer;
        this.index = index;
        this.total = total;
        this.data = data.clone();
    }

    /**
     * Splits one photo into the pieces that will be sent. The caller sends them in order and may stop at
     * any point: a transfer that never completes expires at the receiver and is dropped whole.
     */
    public static List<PhotoChunk> plan(byte[] jpeg) {
        PhotoMeta meta = PhotoMeta.inspect(jpeg);
        int total = (jpeg.length + CHUNK_BYTES - 1) / CHUNK_BYTES;
        if (total > MAX_CHUNKS) {
            throw new IllegalArgumentException("A photo fits in at most " + MAX_CHUNKS + " pieces");
        }
        String transfer = transferOf(meta.digest());
        ArrayList<PhotoChunk> pieces = new ArrayList<PhotoChunk>(total);
        for (int i = 0; i < total; i++) {
            int from = i * CHUNK_BYTES;
            int length = Math.min(CHUNK_BYTES, jpeg.length - from);
            byte[] piece = new byte[length];
            System.arraycopy(jpeg, from, piece, 0, length);
            pieces.add(new PhotoChunk(meta.digest(), transfer, i, total, piece));
        }
        return pieces;
    }

    public static String transferOf(String digest) {
        PhotoMeta.requireDigest(digest);
        return digest.substring(0, 16);
    }

    public static boolean looksLikeChunkFrame(String text) {
        return text != null && text.startsWith(MARKER);
    }

    public static PhotoChunk decode(String text) {
        if (text == null) {
            throw new NullPointerException("Frame must not be null");
        }
        if (text.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("A photo piece is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a photo piece");
        }
        String body = text.substring(MARKER.length());
        int first = body.indexOf('|');
        int second = first < 0 ? -1 : body.indexOf('|', first + 1);
        int third = second < 0 ? -1 : body.indexOf('|', second + 1);
        int fourth = third < 0 ? -1 : body.indexOf('|', third + 1);
        if (first < 0 || second < 0 || third < 0 || fourth < 0) {
            throw new IllegalArgumentException("A photo piece needs 5 fields");
        }
        if (body.indexOf('|', fourth + 1) >= 0) {
            throw new IllegalArgumentException("A photo piece needs 5 fields");
        }
        String digest = PhotoMeta.requireDigest(body.substring(0, first));
        String transfer = body.substring(first + 1, second);
        if (!transfer.equals(transferOf(digest))) {
            throw new IllegalArgumentException("A photo piece names a transfer that is not its digest");
        }
        int index = parseInt(body.substring(second + 1, third), "piece index");
        int total = parseInt(body.substring(third + 1, fourth), "piece count");
        if (total < 1 || total > MAX_CHUNKS) {
            throw new IllegalArgumentException("A photo is at most " + MAX_CHUNKS + " pieces");
        }
        if (index < 0 || index >= total) {
            throw new IllegalArgumentException("A photo piece index is inside its count");
        }
        byte[] data;
        try {
            data = Base64.getUrlDecoder().decode(body.substring(fourth + 1));
        } catch (IllegalArgumentException notBase64) {
            throw new IllegalArgumentException("A photo piece is not base64url", notBase64);
        }
        if (data.length == 0 || data.length > CHUNK_BYTES) {
            throw new IllegalArgumentException("A photo piece holds between 1 and " + CHUNK_BYTES + " bytes");
        }
        return new PhotoChunk(digest, transfer, index, total, data);
    }

    public String digest() {
        return digest;
    }

    public String transfer() {
        return transfer;
    }

    public int index() {
        return index;
    }

    public int total() {
        return total;
    }

    public byte[] data() {
        return data.clone();
    }

    public int length() {
        return data.length;
    }

    public String encode() {
        return MARKER + digest + "|" + transfer + "|" + index + "|" + total + "|"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof PhotoChunk)) {
            return false;
        }
        PhotoChunk that = (PhotoChunk) other;
        return index == that.index && total == that.total && digest.equals(that.digest)
                && transfer.equals(that.transfer) && java.util.Arrays.equals(data, that.data);
    }

    @Override
    public int hashCode() {
        return 31 * digest.hashCode() + 31 * index + total;
    }

    /** Never prints the bytes: a log line about a photo should not contain the photo. */
    @Override
    public String toString() {
        return "PhotoChunk(" + digest.substring(0, 12) + ", " + (index + 1) + "/" + total
                + ", " + data.length + " bytes)";
    }

    private static int parseInt(String value, String what) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("A photo " + what + " is a number", invalid);
        }
    }
}
