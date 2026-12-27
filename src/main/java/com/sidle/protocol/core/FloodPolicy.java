package com.sidle.protocol.core;

/**
 * The forwarding rule, in one place: managed flooding with duplicate suppression.
 *
 * <p>Four questions decide whether a phone passes a message on, and every one of them is a
 * question about the message rather than about the phone holding it:
 *
 * <ul>
 *   <li>Has this identity already been seen? It is a repeat, so it stops here.</li>
 *   <li>How many forwards are left? At zero the line is kept and no longer offered.</li>
 *   <li>How old is it? Past its lifetime it is dropped, so nothing lives in a queue forever.</li>
 *   <li>When should this phone offer it? A jitter derived from the message id, so a street full
 *       of phones does not all transmit the same line in the same instant.</li>
 * </ul>
 *
 * <p>Nothing here consults who is in a room or who is awake. That is the point: a phone that
 * hears a message for someone else carries it anyway, which is what makes a mesh a mesh.
 */
public final class FloodPolicy {
    /** How far a message may travel, in forwards. Beyond this a carrier keeps it and stops. */
    public static final int MAX_HOPS = 3;

    /** How long a message is worth carrying. Rooms are open, so this is a bound, not a promise. */
    public static final long MAX_AGE_MILLIS = 3L * 24L * 60L * 60L * 1000L;

    /** Small clock differences are tolerated; arbitrarily future-dated traffic is not. */
    public static final long MAX_FUTURE_SKEW_MILLIS = 5L * 60L * 1000L;

    /** The widest delay a carrier waits before offering a line it is only passing on. */
    public static final long MAX_JITTER_MILLIS = 250L;

    private FloodPolicy() {
    }

    /** The hop count a carrier passes on, which is one less than the count it received. */
    public static int nextTtl(int ttlRemaining) {
        return ttlRemaining <= 0 ? 0 : ttlRemaining - 1;
    }

    /** True while the message is still worth carrying. Age is measured against the author's clock. */
    public static boolean withinLifetime(long createdMillis, long nowMillis) {
        if (createdMillis <= 0L || nowMillis < 0L) {
            return false;
        }
        // Compare before subtracting so extreme, non-negative clocks cannot overflow.
        if (nowMillis >= createdMillis) {
            return nowMillis - createdMillis <= MAX_AGE_MILLIS;
        }
        return createdMillis - nowMillis <= MAX_FUTURE_SKEW_MILLIS;
    }

    /** The same age/future rule plus the sender's explicit expiry for an envelope. */
    public static boolean withinLifetime(long createdMillis, long expiresMillis, long nowMillis) {
        return withinLifetime(createdMillis, nowMillis)
                && expiresMillis >= createdMillis
                && expiresMillis - createdMillis <= MAX_AGE_MILLIS
                && nowMillis <= expiresMillis;
    }

    /** True when this phone should offer the message onwards. */
    public static boolean shouldForward(boolean alreadySeen, int ttlRemaining, long createdMillis,
                                        long nowMillis) {
        if (alreadySeen) {
            return false;
        }
        if (ttlRemaining <= 0) {
            return false;
        }
        return withinLifetime(createdMillis, nowMillis);
    }

    /**
     * A delay, in milliseconds, derived only from the message id.
     *
     * <p>Two phones that hear the same line therefore wait different amounts, and every phone
     * makes the same choice twice. Deriving it from the id rather than from randomness means a
     * phone that restarts does not reset its place in the crowd.
     */
    public static long jitterMillis(String messageId) {
        if (messageId == null) {
            return 0L;
        }
        return Math.floorMod(messageId.hashCode(), (int) MAX_JITTER_MILLIS);
    }
}
