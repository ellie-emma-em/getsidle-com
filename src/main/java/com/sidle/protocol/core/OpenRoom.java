package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The one room nobody creates: the open room every phone shares simply by being nearby.
 *
 * <p>It has to be the same room on every phone, or a message said in range would land in a different
 * room on each device. So its identifier is derived from a fixed seed rather than from anything
 * local, and no private room can collide with it because those are random.
 *
 * <p>Membership is not something anyone decides, so there is nothing to invite, accept, rename or
 * leave. Being reachable <em>is</em> being in the room; the 180 s silence rule is the whole
 * membership protocol. That is why this type owns the audience and the presence markers, while
 * {@link GroupChat} owns the parts of a room that people do negotiate.
 *
 * <p>Markers are produced by comparing two snapshots of the watch, so every phone that observed the
 * same transitions writes the same lines into its transcript — and a phone that only heard about a
 * member through a relay writes them too, for that member.
 */
public final class OpenRoom {
    /** Fixed seed: the same room on every phone, forever. */
    private static final String SEED = "sidle.open-room.v1";

    private static final GroupId ID = GroupId.fromSeed(SEED);

    /** How a member's presence changed between two snapshots. */
    public enum Change {
        /** Never heard from before, and reachable now. */
        CAME_INTO_RANGE,
        /** Heard from before, silent for too long, then reachable again. */
        BACK_IN_RANGE,
        /** Was reachable, silent for longer than the rule allows. */
        LEFT_RANGE
    }

    private OpenRoom() {
    }

    public static GroupId id() {
        return ID;
    }

    public static String title() {
        return GroupChat.BROADCAST_NAME;
    }

    /** The room as a value, with this phone as a member. */
    public static GroupChat asRoom(Identity self) {
        return GroupChat.broadcastRoom(ID, self);
    }

    /**
     * Everyone the open room currently reaches: members of the watch that are reachable, that this
     * phone is not blocking, and that are not this phone.
     */
    public static List<Identity> audience(RangeWatch watch, VisibilityRules rules, Identity self,
            long nowMillis) {
        if (watch == null || rules == null) {
            throw new NullPointerException("Watch and rules must not be null");
        }
        List<Identity> audience = new ArrayList<Identity>();
        for (Identity member : watch.reachableAt(nowMillis)) {
            if (self != null && member.equals(self)) {
                continue;
            }
            if (rules.isVisible(member)) {
                audience.add(member);
            }
        }
        return Collections.unmodifiableList(audience);
    }

    /**
     * How many other phones can be heard right now: what a send would actually reach.
     *
     * <p>This is the number a screen should show. Counting this phone in is arithmetically true and
     * conversationally useless — "1 phone in range" on an empty street reads as somebody nearby, when
     * all it means is that this phone is here.
     */
    public static int othersInRange(RangeWatch watch, VisibilityRules rules, Identity self,
            long nowMillis) {
        return audience(watch, rules, self, nowMillis).size();
    }

    /** Audience plus this phone, for the places that genuinely mean "everybody here, me included". */
    public static int peopleInRange(RangeWatch watch, VisibilityRules rules, Identity self,
            long nowMillis) {
        return othersInRange(watch, rules, self, nowMillis) + 1;
    }

    /**
     * The transcript lines produced by one step of time: for each member whose presence changed,
     * one note stamped with the instant the new state began.
     *
     * <p>Both snapshots are read at their own instant, because silence is a function of elapsed
     * time rather than of the map: a member who stopped pinging leaves range without anything
     * being written to the watch at all. Comparing a snapshot with itself at two instants is
     * therefore the ordinary case, and it is how a real departure is noticed.
     */
    public static List<Note> notes(RangeWatch before, long beforeMillis, RangeWatch after,
            long nowMillis) {
        if (before == null || after == null) {
            throw new NullPointerException("Both snapshots are required");
        }
        Set<Identity> members = new LinkedHashSet<Identity>(before.members());
        members.addAll(after.members());
        ArrayList<Note> notes = new ArrayList<Note>();
        for (Identity member : members) {
            Presence was = before.presenceOf(member, beforeMillis);
            Presence is = after.presenceOf(member, nowMillis);
            if (was.isReachable() == is.isReachable()) {
                continue;
            }
            Change change;
            if (is.isReachable()) {
                change = was.sinceMillis() == Presence.NEVER_SEEN
                        ? Change.CAME_INTO_RANGE : Change.BACK_IN_RANGE;
            } else {
                change = Change.LEFT_RANGE;
            }
            notes.add(new Note(member, change, is.sinceMillis()));
        }
        return Collections.unmodifiableList(notes);
    }

    /** One presence change, ready to be written into a transcript. */
    public static final class Note {
        private final Identity member;
        private final Change change;
        private final long atMillis;

        Note(Identity member, Change change, long atMillis) {
            this.member = member;
            this.change = change;
            this.atMillis = atMillis;
        }

        public Identity member() {
            return member;
        }

        public Change change() {
            return change;
        }

        public long atMillis() {
            return atMillis;
        }

        public String text() {
            String who = "peer " + member.identityHash().substring(0, 8);
            switch (change) {
                case CAME_INTO_RANGE:
                    return who + " came into range";
                case BACK_IN_RANGE:
                    return who + " is back in range";
                default:
                    return who + " left range";
            }
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Note)) {
                return false;
            }
            Note that = (Note) other;
            return member.equals(that.member) && change == that.change
                    && atMillis == that.atMillis;
        }

        @Override
        public int hashCode() {
            return (member.hashCode() * 31 + change.hashCode()) * 31 + (int) (atMillis ^ (atMillis >>> 32));
        }

        @Override
        public String toString() {
            return text() + " @ " + atMillis;
        }
    }
}
