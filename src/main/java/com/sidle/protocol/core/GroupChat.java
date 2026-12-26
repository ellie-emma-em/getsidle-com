package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Membership of one room, as a value.
 *
 * <p>Three kinds exist and they are not one object with different settings:
 *
 * <ul>
 *   <li>{@link Kind#BROADCAST} — the open room. Its membership is proximity: everyone reachable is in
 *       it, which is why it has no invites, no departures and no rename. It carries a display name
 *       that is fixed by the protocol, and its traffic is deliberately readable by the whole room.
 *   <li>{@link Kind#PRIVATE} — a private chat between two people. It has an invitation ledger, a
 *       consent handshake, a key the two of them exchange, and sealed traffic. It ends when one of
 *       them leaves or blocks the other. Two is the whole point, not a default: a third person
 *       cannot be joined to it, only invited to a room instead.
 *   <li>{@link Kind#ROOM} — a named room for any number of people. Anyone may join and anyone may
 *       leave, without asking: a room is a channel, not a conversation. It has no key at all, so
 *       nobody can be told that its traffic is private, and its name may be changed by any member.
 * </ul>
 *
 * <p>A room of two people is still a room, and a private chat of two is still a private chat: the
 * difference is what was made, not how many people are in it. That is why {@link #sealed()} asks the
 * kind rather than counting members — counting is how the two got confused before.
 *
 * <p>What a room is called never identifies it. {@link GroupId} does, and it never changes, so a
 * private room may be renamed as often as its members like without ever becoming a different room.
 *
 * <p>Three states are carefully distinguished and must never be conflated:
 * <ul>
 *   <li><b>out of range</b> — a fact about radio proximity, held in {@link RangeWatch}. Nothing is
 *       removed from this ledger and history is untouched; the member is still joined.
 *   <li><b>revoked / left</b> — a decision by the person: they ended the agreement. Recorded here as
 *       {@link Membership#LEFT}. Remaining members stay, history stays for everyone, and the departed
 *       member can be invited again.
 *   <li><b>blocked / hidden</b> — a private, local decision about what to show, in
 *       {@link VisibilityRules}. Never affects membership and never leaves the phone.
 * </ul>
 *
 * <p>Invites are one deep: an identity is either already in the ledger as invited, joined or left.
 * {@link #withInvite} never adds a second entry for the same person, so a duplicated invite frame
 * cannot grow the room or spam the invitee.
 */
public final class GroupChat {
    /** Longest display name accepted; long enough for a sentence, short enough for one line. */
    public static final int MAX_NAME_LENGTH = 64;

    /** Display name of the open room. Fixed: nobody renames the room everyone is in. */
    public static final String BROADCAST_NAME = "Nearby";

    /**
     * How many people a private chat holds. Two, by definition: the two who agreed to it, exchanged
     * a key and can end it. Anyone else belongs in a room.
     */
    public static final int PRIVATE_CHAT_SIZE = 2;

    /** What kind of room this is. */
    public enum Kind {
        /** Everyone reachable. Open traffic, no invites, no departures, fixed name. */
        BROADCAST,
        /** Two people who invited and accepted each other. Sealed traffic, leavable, blocking ends it. */
        PRIVATE,
        /** A named channel of any size. Anyone joins, anyone leaves, no key, no invitation needed. */
        ROOM
    }

    /** Where an identity stands with respect to a private room. */
    public enum Membership {
        /** Invited, not yet agreed. One deep: a second invite for the same identity changes nothing. */
        INVITED,
        /** Agreed to take part; can read, write, rename and invite. */
        JOINED,
        /** Revoked, or left. Kept in the ledger so a re-invite is possible and history stays put. */
        LEFT
    }

    private final GroupId id;
    private final Kind kind;
    private final String name;
    private final Map<Identity, Membership> members;

    private GroupChat(GroupId id, Kind kind, String name, Map<Identity, Membership> members) {
        this.id = id;
        this.kind = kind;
        this.name = name;
        this.members = members;
    }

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
        return new GroupChat(id, Kind.BROADCAST, BROADCAST_NAME,
                Collections.unmodifiableMap(members));
    }

    /** A new private room, founded by {@code creator}, who is a member from the first instant. */
    public static GroupChat createPrivate(GroupId id, String name, Identity creator) {
        if (id == null || name == null || creator == null) {
            throw new NullPointerException("Room fields must not be null");
        }
        Map<Identity, Membership> members = new LinkedHashMap<Identity, Membership>();
        members.put(creator, Membership.JOINED);
        return new GroupChat(id, Kind.PRIVATE, normalizeName(name),
                Collections.unmodifiableMap(members));
    }

    /**
     * A new room, founded by {@code creator}. A room may start empty of everyone else: it is created
     * named, it is advertised so that people in range can see it exists, and it holds no key because
     * it holds no secret. Anybody may join it later and leave it again without asking anybody.
     */
    public static GroupChat createRoom(GroupId id, String name, Identity creator) {
        if (id == null || name == null || creator == null) {
            throw new NullPointerException("Room fields must not be null");
        }
        Map<Identity, Membership> members = new LinkedHashMap<Identity, Membership>();
        members.put(creator, Membership.JOINED);
        return new GroupChat(id, Kind.ROOM, normalizeName(name),
                Collections.unmodifiableMap(members));
    }

    /** Rebuilds a room from stored state; the constructor is private so this is the only door. */
    public static GroupChat restore(GroupId id, Kind kind, String name,
            Map<Identity, Membership> members) {
        if (id == null || kind == null || name == null || members == null) {
            throw new NullPointerException("Room fields must not be null");
        }
        String resolved = kind == Kind.BROADCAST ? BROADCAST_NAME : normalizeName(name);
        return new GroupChat(id, kind, resolved,
                Collections.unmodifiableMap(new LinkedHashMap<Identity, Membership>(members)));
    }

    public GroupId id() {
        return id;
    }

    public Kind kind() {
        return kind;
    }

    public String name() {
        return name;
    }

    /** True for the open room, where everything said is readable by everyone in range. */
    public boolean isOpen() {
        return kind == Kind.BROADCAST;
    }

    /** True for a named room: joined and left freely, readable by anyone who joins, never sealed. */
    public boolean isRoom() {
        return kind == Kind.ROOM;
    }

    /**
     * True when this room's traffic is sealed under a key its members exchanged — that is, when it is
     * a private chat between two people.
     *
     * <p>A room of any size answers false, including a room of two. There is nothing to seal a
     * channel with, and pretending otherwise is what the earlier count-based rule did: it told two
     * people in a room that they were having a private conversation. They were not; they were in a
     * room. A private chat is a different object, made by inviting one person and having them
     * accept.
     */
    public boolean sealed() {
        return kind == Kind.PRIVATE && joinedCount() <= PRIVATE_CHAT_SIZE;
    }

    /**
     * Renames a private room. Only an accepted member may do this: the actor must be {@link
     * Membership#JOINED}, which excludes an invitee who has not agreed and a member who revoked. The
     * open room has no rename at all.
     */
    public GroupChat withName(Identity actor, String newName) {
        if (actor == null || newName == null) {
            throw new NullPointerException("Rename fields must not be null");
        }
        if (kind == Kind.BROADCAST) {
            throw new IllegalStateException("The open room is named by the protocol, not by members");
        }
        if (!isMember(actor)) {
            throw new IllegalStateException("Only accepted members may rename a private room");
        }
        return new GroupChat(id, kind, normalizeName(newName), members);
    }

    /**
     * Adds an invitation for {@code invitee}. A duplicate is a no-op: someone already invited,
     * already joined, or who left earlier and has not answered a fresh invite yet cannot be invited
     * twice, so repeated invite frames dedupe instead of stacking. The open room takes no invites.
     *
     * <p>In a {@link Kind#ROOM} this is a welcome rather than a permission: it tells somebody the
     * room exists and that they are wanted in it, and it is what puts a notification on their phone.
     * They could have joined from the room list without it, and {@link #withJoin} never asks whether
     * an invite exists.
     */
    public GroupChat withInvite(Identity invitee) {
        if (invitee == null) {
            throw new NullPointerException("Invitee must not be null");
        }
        if (kind == Kind.BROADCAST) {
            throw new IllegalStateException("The open room includes everyone in range; none to invite");
        }
        Membership previous = members.get(invitee);
        if (previous == Membership.INVITED || previous == Membership.JOINED) {
            return this;
        }
        Map<Identity, Membership> updated = new LinkedHashMap<Identity, Membership>(members);
        updated.put(invitee, Membership.INVITED);
        return new GroupChat(id, kind, name, Collections.unmodifiableMap(updated));
    }

    /**
     * The invitee agreed, or contact was made with a peer in the open room, or somebody joined a room
     * they saw in the list. A private chat accepts a join only while an invite is outstanding, so a
     * member who revoked cannot re-enter by their own say-so — someone has to invite them again. A
     * {@link Kind#ROOM} accepts anyone at any time: joining is subscribing, and it needs no consent
     * from the people already there.
     */
    public GroupChat withJoin(Identity member) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        Membership current = members.get(member);
        if (current == Membership.JOINED) {
            return this;
        }
        if (kind == Kind.PRIVATE && current != Membership.INVITED) {
            throw new IllegalStateException("Joining a private room requires an outstanding invite");
        }
        Map<Identity, Membership> updated = new LinkedHashMap<Identity, Membership>(members);
        updated.put(member, Membership.JOINED);
        return new GroupChat(id, kind, name, Collections.unmodifiableMap(updated));
    }

    /**
     * The member revoked their agreement and left. Distinct from being out of range, which changes
     * nothing here. The ledger keeps them as {@link Membership#LEFT} so the rest of the room can
     * invite them back; everyone's history stays where it is. The open room cannot be left — range is
     * what changes there, and that is not a decision.
     *
     * <p>Leaving a room and leaving a private chat are the same act with different consequences. A
     * room carries on without you and can be rejoined at any time. A private chat ends: the key is
     * the two of you, and it is not the two of you any more.
     */
    public GroupChat withLeave(Identity member) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        if (kind == Kind.BROADCAST) {
            throw new IllegalStateException("Nobody leaves the open room; range decides who is heard");
        }
        if (!members.containsKey(member) || members.get(member) == Membership.LEFT) {
            return this;
        }
        Map<Identity, Membership> updated = new LinkedHashMap<Identity, Membership>(members);
        updated.put(member, Membership.LEFT);
        return new GroupChat(id, kind, name, Collections.unmodifiableMap(updated));
    }

    public Membership membershipOf(Identity member) {
        return members.get(member);
    }

    /** True when the identity may read and write in this room right now. */
    public boolean isMember(Identity member) {
        return members.get(member) == Membership.JOINED;
    }

    /** True when an invite is outstanding and unanswered. */
    public boolean isInvited(Identity member) {
        return members.get(member) == Membership.INVITED;
    }

    /** Everyone who agreed (or, in the open room, everyone this phone knows), in ledger order. */
    public List<Identity> joined() {
        return withMembership(Membership.JOINED);
    }

    /** Everyone currently sitting on an unanswered invite. */
    public List<Identity> invited() {
        return withMembership(Membership.INVITED);
    }

    /** Everyone who revoked or left; still part of the room's remembered society. */
    public List<Identity> departed() {
        return withMembership(Membership.LEFT);
    }

    public int joinedCount() {
        return joined().size();
    }

    private List<Identity> withMembership(Membership wanted) {
        List<Identity> found = new ArrayList<Identity>();
        for (Map.Entry<Identity, Membership> entry : members.entrySet()) {
            if (entry.getValue() == wanted) {
                found.add(entry.getKey());
            }
        }
        return Collections.unmodifiableList(found);
    }

    /**
     * Who an outbound message in this room is addressed to: every joined member except the sender and
     * anyone the sender blocked. For the open room that is the reachable neighbourhood; for a private
     * room it is its accepted members.
     */
    public List<Identity> broadcastAudience(Identity sender, VisibilityRules visibility) {
        List<Identity> audience = new ArrayList<Identity>();
        for (Identity member : joined()) {
            if (!member.equals(sender) && !visibility.isBlocked(member)) {
                audience.add(member);
            }
        }
        return Collections.unmodifiableList(audience);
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
        return id.equals(that.id) && kind == that.kind && name.equals(that.name)
                && members.equals(that.members);
    }

    @Override
    public int hashCode() {
        int result = id.hashCode();
        result = 31 * result + kind.hashCode();
        result = 31 * result + name.hashCode();
        result = 31 * result + members.hashCode();
        return result;
    }

    @Override
    public String toString() {
        return "GroupChat(id=" + id.value() + ", kind=" + kind + ", name=" + name
                + ", members=" + members.size() + ")";
    }
}
