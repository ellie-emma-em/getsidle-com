package com.sidle.protocol.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Outbound invite bookkeeping, one deep by construction.
 *
 * <p>An invite is a small frame that can arrive twice: the sender retries when an exchange is lost,
 * and a relaying phone may forward a copy. Without a ledger the invitee would be asked again and
 * again, which is exactly the spam the group model forbids. So every outstanding invite is
 * remembered per {@code (group, invitee)} and offered at most once while it is outstanding; the
 * second attempt is dropped by {@link #isPending} before a frame is ever built.
 *
 * <p>An invite stops being outstanding when the invitee joins or refuses ({@link #without}) or when
 * it has been pending for {@link #PENDING_TTL_MS} without an answer, so a genuinely lost invite can
 * be retried later without the retry itself becoming spam. {@link GroupChat} keeps the durable
 * membership; this ledger only remembers what is in flight.
 */
public final class InviteLedger {
    /** How long one unanswered invite stays "outstanding". Long enough to ride out a lost exchange. */
    public static final long PENDING_TTL_MS = 30L * 60L * 1000L;

    private final Map<String, Long> pending;

    private InviteLedger(Map<String, Long> pending) {
        this.pending = pending;
    }

    public static InviteLedger empty() {
        return new InviteLedger(Collections.<String, Long>emptyMap());
    }

    /**
     * True when the same invite is already outstanding, i.e. this attempt must be dropped. Expired
     * entries are treated as not pending: the invitee never answered, so the invite may be retried.
     */
    public boolean isPending(GroupId group, Identity invitee, long nowMillis) {
        Long sentAt = pending.get(keyOf(group, invitee));
        if (sentAt == null) {
            return false;
        }
        return nowMillis - sentAt.longValue() < PENDING_TTL_MS;
    }

    /** Records that an invite was sent now; a duplicate call refreshes the timestamp, never adds. */
    public InviteLedger withInvite(GroupId group, Identity invitee, long nowMillis) {
        if (group == null || invitee == null) {
            throw new NullPointerException("Invite fields must not be null");
        }
        if (nowMillis < 0L) {
            throw new IllegalArgumentException("Timestamp must be non-negative");
        }
        if (isPending(group, invitee, nowMillis)) {
            return this;
        }
        Map<String, Long> updated = new LinkedHashMap<String, Long>(pending);
        updated.put(keyOf(group, invitee), Long.valueOf(nowMillis));
        return new InviteLedger(Collections.unmodifiableMap(updated));
    }

    /** The invitee joined, or refused, or was invited by someone else: nothing is outstanding now. */
    public InviteLedger without(GroupId group, Identity invitee) {
        String key = keyOf(group, invitee);
        if (!pending.containsKey(key)) {
            return this;
        }
        Map<String, Long> updated = new LinkedHashMap<String, Long>(pending);
        updated.remove(key);
        return new InviteLedger(Collections.unmodifiableMap(updated));
    }

    /** Everything for one room was answered or abandoned at once. */
    public InviteLedger withoutGroup(GroupId group) {
        String prefix = group.value() + ":";
        Map<String, Long> updated = new LinkedHashMap<String, Long>(pending);
        boolean removed = false;
        for (String key : pending.keySet()) {
            if (key.startsWith(prefix)) {
                updated.remove(key);
                removed = true;
            }
        }
        if (!removed) {
            return this;
        }
        return new InviteLedger(Collections.unmodifiableMap(updated));
    }

    /** Outstanding invites, ignoring expired ones. */
    public int pendingCount(long nowMillis) {
        int count = 0;
        for (Long sentAt : pending.values()) {
            if (nowMillis - sentAt.longValue() < PENDING_TTL_MS) {
                count++;
            }
        }
        return count;
    }

    private static String keyOf(GroupId group, Identity invitee) {
        return group.value() + ":" + invitee.identityHash();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof InviteLedger && pending.equals(((InviteLedger) other).pending);
    }

    @Override
    public int hashCode() {
        return pending.hashCode();
    }

    @Override
    public String toString() {
        return "InviteLedger(pending=" + pending.size() + ")";
    }
}
