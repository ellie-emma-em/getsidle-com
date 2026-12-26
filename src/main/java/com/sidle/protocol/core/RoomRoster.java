package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;

/**
 * Who is in a room, and who among them can be heard at this moment.
 *
 * <p>A room's membership is a decision — somebody accepted an invitation and that decision stands until they
 * leave or are removed. Whether a member can be heard is not a decision and does not stand: it is an
 * observation, it is this phone's observation only, and it expires. So the roster has two layers and the
 * screen must not confuse them: the member list is durable and agreed, the in-range mark is a moment from
 * this phone's point of view, exactly like the presence markers in the transcript.
 *
 * <p>That is why this class exists rather than a list of ids in a layout. A phone two hops away that keeps
 * answering is in range; one that went silent three minutes ago is not, whatever the last signal said, and
 * the same 180-second rule decides it here as everywhere else in the app. A member who is out of range is
 * still a member — they will read what was sent when a key reaches them and their own sends will follow —
 * and the roster says so by keeping them on the list instead of letting them vanish.
 *
 * <p>Invited and departed ids are not in the roster: they are not members, and the room sheet already
 * lists them under their own headings. This is the answer to "who is in this room", nothing else.
 */
public final class RoomRoster {

    /** One member. Immutable, so a roster handed to a screen cannot change under it. */
    public static final class Entry {
        private final String identityHash;
        private final String name;
        private final boolean verified;
        private final boolean inRange;
        private final boolean self;
        private final boolean hidden;
        private final long lastHeardMillis;

        Entry(String identityHash, String name, boolean verified, boolean inRange, boolean self,
                boolean hidden, long lastHeardMillis) {
            this.identityHash = identityHash;
            this.name = name == null ? "" : name;
            this.verified = verified;
            this.inRange = inRange;
            this.self = self;
            this.hidden = hidden;
            this.lastHeardMillis = lastHeardMillis;
        }

        public String identityHash() {
            return identityHash;
        }

        /** The name this phone holds, or empty when it holds none. A hash is never turned into a name here. */
        public String name() {
            return name;
        }

        public boolean hasName() {
            return !name.isEmpty();
        }

        /** A name that a signature checked out. A claimed name is not this. */
        public boolean verified() {
            return verified;
        }

        /** Heard within the range window, as this phone saw it. Not a distance, and not a promise. */
        public boolean inRange() {
            return inRange;
        }

        public boolean self() {
            return self;
        }

        /** Hidden from this phone's transcript. Local, never announced, and still a member. */
        public boolean hidden() {
            return hidden;
        }

        /** When this phone last heard them, or zero when it never has. */
        public long lastHeardMillis() {
            return lastHeardMillis;
        }

        @Override
        public String toString() {
            return (inRange ? "in range " : "out of range ") + identityHash;
        }
    }

    private final List<Entry> entries;

    private RoomRoster(List<Entry> entries) {
        this.entries = Collections.unmodifiableList(new ArrayList<Entry>(entries));
    }

    /**
     * The roster of one room.
     *
     * <p>{@code nearby} is this phone's Nearby snapshot, which already applies the silence rule;
     * {@code hidden} is the local hide set; {@code selfId} is this phone, which is always in range
     * because it is the phone in the hand.
     */
    public static RoomRoster of(RoomRecord room, Collection<NearbyView.Entry> nearby,
            Set<String> hidden, String selfId) {
        if (room == null) {
            throw new NullPointerException("A room is required");
        }
        Map<String, NearbyView.Entry> seen = new LinkedHashMap<String, NearbyView.Entry>();
        if (nearby != null) {
            for (NearbyView.Entry entry : nearby) {
                if (entry != null) {
                    seen.put(entry.identityHash(), entry);
                }
            }
        }
        Set<String> hid = hidden == null ? Collections.<String>emptySet()
                : new LinkedHashSet<String>(hidden);
        String self = selfId == null ? "" : selfId;

        List<Entry> entries = new ArrayList<Entry>();
        for (String member : room.joinedIds()) {
            NearbyView.Entry observed = seen.get(member);
            boolean isSelf = member.equals(self);
            entries.add(new Entry(member,
                    isSelf || observed == null || !observed.hasVerifiedName() ? ""
                            : observed.name(),
                    isSelf ? true : observed != null && observed.hasVerifiedName(),
                    isSelf || observed != null && observed.isReachable(),
                    isSelf,
                    hid.contains(member),
                    isSelf ? 0L : observed == null ? 0L : observed.heardAtMillis()));
        }
        Collections.sort(entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry left, Entry right) {
                if (left.inRange != right.inRange) {
                    return left.inRange ? -1 : 1;
                }
                if (left.self != right.self) {
                    return left.self ? -1 : 1;
                }
                if (left.verified != right.verified) {
                    return left.verified ? -1 : 1;
                }
                if (left.lastHeardMillis != right.lastHeardMillis) {
                    return left.lastHeardMillis > right.lastHeardMillis ? -1 : 1;
                }
                return left.identityHash.compareTo(right.identityHash);
            }
        });
        return new RoomRoster(entries);
    }

    /** The members, reachable first. */
    public List<Entry> entries() {
        return entries;
    }

    /** How many members the room has, whether or not any of them can be heard. */
    public int joinedCount() {
        return entries.size();
    }

    /** How many are in range right now, counting this phone. */
    public int inRangeCount() {
        int count = 0;
        for (Entry entry : entries) {
            if (entry.inRange) {
                count++;
            }
        }
        return count;
    }

    /** How many other members are in range right now: what a send would actually reach. */
    public int othersInRangeCount() {
        int count = 0;
        for (Entry entry : entries) {
            if (entry.inRange && !entry.self) {
                count++;
            }
        }
        return count;
    }

    /** One member, or null when they are not in the room. */
    public Entry entryFor(String identityHash) {
        for (Entry entry : entries) {
            if (entry.identityHash.equals(identityHash)) {
                return entry;
            }
        }
        return null;
    }

    @Override
    public String toString() {
        return inRangeCount() + " of " + joinedCount() + " in range";
    }
}
