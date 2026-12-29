package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Membership of the one open room, as a value.
 *
 * <p>The protocol has a single room — the one every phone shares with its neighbourhood. It has no
 * invites, no departures, no rename and no key: membership is proximity, not agreement. Anyone
 * reachable is in it, so there is nothing to join, leave or admit. This class therefore tracks only
 * who this phone currently knows to be reachable, and never needs a private or named-room variant.
 *
 * <p>Private conversations are not rooms and are not made from this class at all. A private chat is a
 * sealed exchange between two people with no independent wire id, no roster and no invitation ledger;
 * it is plain peer-to-peer traffic on the wire, with the only membership control being a local block.
 * That is why this class is open-room-only: a room of two was once mistaken for a private chat, and
 * counting members is how the two got confused.
 *
 * <p>Three states are carefully distinguished and must never be conflated:
 * <ul>
 *   <li><b>out of range</b> — a fact about radio proximity, held in {@link RangeWatch}. Nothing is
 *       removed from this ledger and history is untouched; the person is still considered a member.
 *   <li><b>blocking</b> — a private, local decision about what to show, in {@link VisibilityRules}.
 *       A blocked person's room line is dropped, never stored, never shown, never passed on. It never
 *       leaves the phone and never affects the room itself.
 *   <li><b>joined</b> — the only state this ledger records: this phone has seen the person in range.
 * </ul>
 */
public final class GroupChat {
    /** Longest display name accepted; long enough for a sentence, short enough for one line. */
    public static final int MAX_NAME_LENGTH = 64;

    /** Display name of the open room. Fixed: nobody renames the room everyone is in. */
    public static final String BROADCAST_NAME = "Nearby";

    /**
     * The open room every phone shares with its neighbourhood. The founder joins implicitly; anyone
     * else joins by being reachable ({@link #withJoin}), and there is nothing to accept.
     */
    public static GroupChat broadcastRoom(GroupId id, Identity self) {
        if (id == null || self == null) {
            throw new NullPointerException("Room fields must not be null");
        }
        Map<Identity, Membership> members = new LinkedHashMap<Identity, Membership>();
        members.put(self, Membership.JOINED);
        return new GroupChat(id, BROADCAST_NAME,
                Collections.unmodifiableMap(members));
    }

    /** Rebuilds the open room from stored state; the constructor is private so this is the only door. */
    public static GroupChat restore(GroupId id, String name,
            Map<Identity, Membership> members) {
        if (id == null || name == null || members == null) {
            throw new NullPointerException("Room fields must not be null");
        }
        return new GroupChat(id, BROADCAST_NAME,
                Collections.unmodifiableMap(new LinkedHashMap<Identity, Membership>(members)));
    }

    public GroupId id() {
        return id;
    }

    public String name() {
        return name;
    }

    /** True for the open room, where everything said is readable by everyone in range. */
    public boolean isOpen() {
        return true;
    }

    /**
     * Adds a member who this phone has heard in range. There is no invite and no permission: a person
     * joins simply by being reachable, and leaving the range is not a decision this ledger records.
     * Re-adding someone who is already counted is a no-op, so a repeated sighting cannot grow the room.
     */
    public GroupChat withJoin(Identity member) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        if (members.get(member) == Membership.JOINED) {
            return this;
        }
        Map<Identity, Membership> updated = new LinkedHashMap<Identity, Membership>(members);
        updated.put(member, Membership.JOINED);
        return new GroupChat(id, name, Collections.unmodifiableMap(updated));
    }

    public Membership membershipOf(Identity member) {
        return members.get(member);
    }

    /** True when the identity has been heard in range and so is part of the room. */
    public boolean isMember(Identity member) {
        return members.get(member) == Membership.JOINED;
    }

    /**
     * Who an outbound room line is addressed to: every member this phone knows except the sender and
     * anyone the sender blocked. The open room has no key, so a line travels to everyone in range;
     * blocking only removes that person from the audience this phone chooses to send to.
     */
    public List<Identity> broadcastAudience(Identity sender, VisibilityRules visibility) {
        List<Identity> audience = new ArrayList<Identity>();
        for (Identity member : members.keySet()) {
            if (!member.equals(sender) && !visibility.isBlocked(member)) {
                audience.add(member);
            }
        }
        return Collections.unmodifiableList(audience);
    }

    /** Every member this phone currently knows, in ledger order. */
    public List<Identity> joined() {
        return Collections.unmodifiableList(new ArrayList<Identity>(members.keySet()));
    }

    /** How many members this phone currently knows, in the open room. */
    public int joinedCount() {
        return members.size();
    }

    /** The members the room is addressed to, minus the sender and anyone blocked. */
    public int audienceCount(Identity sender, VisibilityRules visibility) {
        return broadcastAudience(sender, visibility).size();
    }

    private static String normalizeName(String candidate) {
        if (candidate == null) {
            throw new NullPointerException("Room name must not be null");
        }
        String trimmed = candidate.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Room name must not be blank");
        }
        if (trimmed.length() > MAX_NAME_LENGTH) {
            throw new IllegalArgumentException(
                    "Room name must be at most " + MAX_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof GroupChat)) {
            return false;
        }
        GroupChat that = (GroupChat) other;
        return id.equals(that.id) && name.equals(that.name) && members.equals(that.members);
    }

    @Override
    public int hashCode() {
        int result = id.hashCode();
        result = 31 * result + name.hashCode();
        result = 31 * result + members.hashCode();
        return result;
    }

    @Override
    public String toString() {
        return "GroupChat(id=" + id.value() + ", name=" + name + ", members=" + members.size() + ")";
    }

    /** The only membership this ledger records: heard in range, and so part of the room. */
    public enum Membership {
        /** In range now: hears the room, is heard in it. Nothing else is tracked. */
        JOINED
    }

    private final GroupId id;
    private final String name;
    private final Map<Identity, Membership> members;

    private GroupChat(GroupId id, String name, Map<Identity, Membership> members) {
        this.id = id;
        this.name = BROADCAST_NAME.equals(name) ? BROADCAST_NAME : normalizeName(name);
        this.members = members;
    }
}
