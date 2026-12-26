package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The out-of-range rule, as a value: who this phone can still reach, and since when.
 *
 * <p>Nothing here knows about groups. A group is a set of identities plus this watch; falling out of
 * range removes a member from the reachable set without touching the group, its history or its
 * member list, which is exactly the "temporary removal" the group model needs. When contact
 * resumes the member is simply reachable again — no rejoin handshake is required, because the
 * group never forgot them.
 *
 * <p>The rule: a member this phone has not heard from for {@link #OUT_OF_RANGE_AFTER_MS} is out of
 * range until something arrives from them. 180 s is three ordinary ping intervals, so a single
 * dropped ping cannot flip a member out of range, and a real departure is noticed within a quarter
 * of a minute of the ping where it matters.
 *
 * <p>Immutable: every call returns a new instance. The Android layer keeps the current value and
 * swaps it on each ping or receipt.
 */
public final class RangeWatch {
    /** Silence after which a member is considered out of range. */
    public static final long OUT_OF_RANGE_AFTER_MS = 180_000L;

    /** Ping interval the rule is sized against. Also the cadence the service schedules. */
    public static final long PING_INTERVAL_MS = 45_000L;

    private final Map<Identity, Long> lastContactMillis;

    private RangeWatch(Map<Identity, Long> lastContactMillis) {
        this.lastContactMillis = lastContactMillis;
    }

    public static RangeWatch empty() {
        return new RangeWatch(Collections.<Identity, Long>emptyMap());
    }

    /**
     * Records that something was heard from {@code member} at {@code nowMillis}: a ping, a frame, a
     * message, a receipt. Any traffic counts as presence; the rule never needs a dedicated packet.
     */
    public RangeWatch withContact(Identity member, long nowMillis) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        if (nowMillis < 0L) {
            throw new IllegalArgumentException("Timestamp must be non-negative");
        }
        Long previous = lastContactMillis.get(member);
        if (previous != null && previous.longValue() >= nowMillis) {
            return this;
        }
        Map<Identity, Long> updated = new LinkedHashMap<Identity, Long>(lastContactMillis);
        updated.put(member, Long.valueOf(nowMillis));
        return new RangeWatch(Collections.unmodifiableMap(updated));
    }

    /**
     * Forgets a member entirely, as when they leave a group or are blocked. Their presence is no
     * longer anyone's business on this phone.
     */
    public RangeWatch withoutContact(Identity member) {
        if (!lastContactMillis.containsKey(member)) {
            return this;
        }
        Map<Identity, Long> updated = new LinkedHashMap<Identity, Long>(lastContactMillis);
        updated.remove(member);
        return new RangeWatch(Collections.unmodifiableMap(updated));
    }

    public boolean isReachable(Identity member, long nowMillis) {
        return presenceOf(member, nowMillis).isReachable();
    }

    /** Full snapshot for one member, including the instant the current state began. */
    public Presence presenceOf(Identity member, long nowMillis) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        Long last = lastContactMillis.get(member);
        if (last == null) {
            return Presence.unreachable(member, Presence.NEVER_SEEN, Long.MAX_VALUE);
        }
        long silent = Math.max(0L, nowMillis - last.longValue());
        if (silent < OUT_OF_RANGE_AFTER_MS) {
            return Presence.reachable(member, last.longValue(), silent);
        }
        return Presence.unreachable(member, last.longValue() + OUT_OF_RANGE_AFTER_MS, silent);
    }

    /** Members currently reachable, in the order they were first heard from. */
    public List<Identity> reachableAt(long nowMillis) {
        List<Identity> reachable = new ArrayList<Identity>();
        for (Identity member : lastContactMillis.keySet()) {
            if (presenceOf(member, nowMillis).isReachable()) {
                reachable.add(member);
            }
        }
        return Collections.unmodifiableList(reachable);
    }

    /** Members still in the watch but currently silent for too long. */
    public List<Identity> unreachableAt(long nowMillis) {
        List<Identity> unreachable = new ArrayList<Identity>();
        for (Identity member : lastContactMillis.keySet()) {
            if (!presenceOf(member, nowMillis).isReachable()) {
                unreachable.add(member);
            }
        }
        return Collections.unmodifiableList(unreachable);
    }

    /** Every member this watch knows about, in the order they were first heard from. */
    public List<Identity> members() {
        return Collections.unmodifiableList(new ArrayList<Identity>(lastContactMillis.keySet()));
    }

    public int size() {
        return lastContactMillis.size();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RangeWatch
                && lastContactMillis.equals(((RangeWatch) other).lastContactMillis);
    }

    @Override
    public int hashCode() {
        return lastContactMillis.hashCode();
    }

    @Override
    public String toString() {
        return "RangeWatch(members=" + lastContactMillis.size() + ")";
    }
}
