package com.sidle.protocol.core;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Decides when a transport adapter may spend one connection attempt on a discovered peer.
 *
 * <p>This is pure policy: peer keys are opaque strings (a BLE address, a token, anything), the
 * clock is passed in, and nothing here knows what a device or a radio is. Adapters own the
 * stack; this owns the decision, so the decision can be tested on a stock JDK.
 *
 * <p>The rule is deliberately one-directional: a peer becomes ineligible only when an attempt is
 * actually recorded, and only for {@code retryAfterMillis} afterwards. Recording an attempt at
 * discovery time instead of at connection time makes every peer permanently ineligible, which is
 * the failure this type exists to prevent.
 */
public final class ConnectPolicy {
    private final long retryAfterMillis;
    private final long urgentRetryAfterMillis;
    private final Map<String, Long> lastAttemptMillis = new HashMap<String, Long>();

    public ConnectPolicy(long retryAfterMillis) {
        this(retryAfterMillis, retryAfterMillis);
    }

    /**
     * @param retryAfterMillis       quiet window for a discovery-driven attempt
     * @param urgentRetryAfterMillis shorter window used when this node is holding frames the peer
     *                               still has to receive, so a message is not parked for a minute
     *                               behind an attempt that already finished
     */
    public ConnectPolicy(long retryAfterMillis, long urgentRetryAfterMillis) {
        this.retryAfterMillis = retryAfterMillis;
        this.urgentRetryAfterMillis = Math.max(0L,
                Math.min(urgentRetryAfterMillis, retryAfterMillis));
    }

    /** True when a peer may be attempted now: never tried, or tried at least the window ago. */
    public boolean mayAttempt(String peerKey, long nowMillis) {
        return mayAttempt(peerKey, nowMillis, false);
    }

    /**
     * @param urgent true when this node has data waiting for that peer, which shortens the window
     *               instead of waiting out the discovery-driven one
     */
    public boolean mayAttempt(String peerKey, long nowMillis, boolean urgent) {
        if (peerKey == null || peerKey.isEmpty()) {
            return false;
        }
        Long previous = lastAttemptMillis.get(peerKey);
        if (previous == null) {
            return true;
        }
        long elapsed = nowMillis - previous.longValue();
        if (elapsed < 0L) {
            // A clock that jumped backwards must never lock a peer out forever.
            return true;
        }
        return elapsed >= (urgent ? urgentRetryAfterMillis : retryAfterMillis);
    }

    /** Starts the retry window for a peer. Call this when the attempt is made, not on sight. */
    public void recordAttempt(String peerKey, long nowMillis) {
        if (peerKey == null || peerKey.isEmpty()) {
            return;
        }
        lastAttemptMillis.put(peerKey, Long.valueOf(nowMillis));
    }

    /** First candidate that may be attempted, in the order given, or null. Does not mutate. */
    public String nextCandidate(List<String> candidates, long nowMillis) {
        if (candidates == null) {
            return null;
        }
        for (String candidate : candidates) {
            if (mayAttempt(candidate, nowMillis)) {
                return candidate;
            }
        }
        return null;
    }

    /**
     * First candidate that may be attempted, with the attempt recorded, or null.
     * Successive calls inside the retry window therefore never return the same peer twice.
     */
    public String beginNext(List<String> candidates, long nowMillis) {
        String chosen = nextCandidate(candidates, nowMillis);
        if (chosen != null) {
            recordAttempt(chosen, nowMillis);
        }
        return chosen;
    }

    /** Forgets one peer, so it may be attempted again immediately. */
    public void forget(String peerKey) {
        if (peerKey != null) {
            lastAttemptMillis.remove(peerKey);
        }
    }

    public void clear() {
        lastAttemptMillis.clear();
    }

    public int trackedPeers() {
        return lastAttemptMillis.size();
    }

    public long retryAfterMillis() {
        return retryAfterMillis;
    }

    public long urgentRetryAfterMillis() {
        return urgentRetryAfterMillis;
    }
}
