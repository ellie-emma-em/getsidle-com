package com.sidle.protocol.core;

/**
 * One sentence a phone is allowed to say: "I would like the portrait with this digest".
 *
 * <p>A request is not a promise and not a permission. It names an image by its digest, says when it was
 * asked for, and does nothing else: the owner decides whether to answer, and a request that is not
 * answered produces no frame at all. Refusing silently is the point -- a refusal that announced itself
 * would tell the owner which strangers are collecting portraits.
 *
 * <p>Requests age out in ten minutes for the same reason invitations do: a frame that can be replayed a
 * week later is a frame that asks the same question forever, and a phone cannot keep every unanswered
 * question in memory to recognise a duplicate.
 */
public final class PhotoRequest {

    /** Cannot appear in typed text, so a request can never be mistaken for a message. */
    public static final String MARKER = "\u0001PQ1|";

    /** Digest, instant and separators fit comfortably inside this. */
    public static final int MAX_FRAME_CHARS = 128;

    /** Long enough to answer across a slow sync, short enough that a replay is useless. */
    public static final long EXPIRY_MILLIS = 10L * 60L * 1000L;

    private final String digest;
    private final long requestedAtMillis;

    private PhotoRequest(String digest, long requestedAtMillis) {
        this.digest = digest;
        this.requestedAtMillis = requestedAtMillis;
    }

    public static PhotoRequest of(String digest, long requestedAtMillis) {
        PhotoMeta.requireDigest(digest);
        requireInstant(requestedAtMillis);
        return new PhotoRequest(digest, requestedAtMillis);
    }

    public static boolean looksLikeRequestFrame(String text) {
        return text != null && text.startsWith(MARKER);
    }

    public static PhotoRequest decode(String text) {
        if (text == null) {
            throw new NullPointerException("Frame must not be null");
        }
        if (text.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("A photo request is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a photo request");
        }
        String body = text.substring(MARKER.length());
        int split = body.indexOf('|');
        if (split < 0) {
            throw new IllegalArgumentException("A photo request needs 2 fields");
        }
        if (body.indexOf('|', split + 1) >= 0) {
            throw new IllegalArgumentException("A photo request needs 2 fields");
        }
        String digest = PhotoMeta.requireDigest(body.substring(0, split));
        long at;
        try {
            at = Long.parseLong(body.substring(split + 1));
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("A photo request instant is a number", invalid);
        }
        requireInstant(at);
        return new PhotoRequest(digest, at);
    }

    public String digest() {
        return digest;
    }

    public long requestedAtMillis() {
        return requestedAtMillis;
    }

    /** True once the question is too old to answer, including when the clock moved backwards. */
    public boolean isExpired(long nowMillis) {
        return nowMillis < requestedAtMillis || nowMillis - requestedAtMillis >= EXPIRY_MILLIS;
    }

    public String encode() {
        return MARKER + digest + "|" + requestedAtMillis;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof PhotoRequest
                && digest.equals(((PhotoRequest) other).digest)
                && requestedAtMillis == ((PhotoRequest) other).requestedAtMillis;
    }

    @Override
    public int hashCode() {
        return 31 * digest.hashCode() + (int) (requestedAtMillis ^ (requestedAtMillis >>> 32));
    }

    @Override
    public String toString() {
        return "PhotoRequest(" + digest.substring(0, 12) + ", at " + requestedAtMillis + ")";
    }

    private static void requireInstant(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("A photo request instant is never negative");
        }
    }
}
