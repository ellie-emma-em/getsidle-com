package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The rooms this phone has heard about, as a value.
 *
 * <p>A room is not a conversation you are let into: it is a place with a name and a door. Members say
 * so — {@link RoomFrame#advertise} — and anyone who hears it can put the room in a list and join it.
 * This class is that list. It exists because the same room is announced by every member, over and
 * over, and by relays that are not members at all: without deduplication the list would be nothing
 * but copies of one room.
 *
 * <p>Three rules keep the list honest:
 *
 * <ul>
 *   <li><b>One entry per room.</b> The room id is the key, so five people announcing the same room
 *       produce one line. A newer announcement replaces an older one, including its name: a room that
 *       was renamed should not appear under both names.</li>
 *   <li><b>Rooms go away.</b> An entry lives {@link #LIFETIME_MILLIS} after it was last heard. The list
 *       is a picture of what is reachable now, not a record of everything ever seen — a room whose
 *       people all walked away should stop being offered.</li>
 *   <li><b>Nothing private is ever in it.</b> Only rooms are advertised. A private chat has no entry
 *       here because it is not somewhere a stranger can walk in.</li>
 * </ul>
 *
 * <p>What an entry does not carry, deliberately: how many people are in the room. That number is not
 * in the frame, it changes without anybody telling this phone, and a list of rooms is not a list of
 * crowds. {@link #entries} is the list; ordering is by name so that two phones in the same place show
 * the same order.
 */
public final class RoomDirectory {

    /** How long an announcement is believed without being repeated. */
    public static final long LIFETIME_MILLIS = 15L * 60L * 1000L;

    /** How many rooms this phone will remember at once; more is a flood, not a neighbourhood. */
    public static final int MAX_ENTRIES = 64;

    /** One room, as last heard. */
    public static final class Entry {
        private final GroupId room;
        private final String name;
        private final String fromId;
        private final long stampMillis;
        private final long seenAtMillis;

        private Entry(GroupId room, String name, String fromId, long stampMillis, long seenAtMillis) {
            this.room = room;
            this.name = name;
            this.fromId = fromId;
            this.stampMillis = stampMillis;
            this.seenAtMillis = seenAtMillis;
        }

        public GroupId room() {
            return room;
        }

        /** The room id as it is written everywhere else: 64 lowercase hex characters. */
        public String id() {
            return room.value();
        }

        public String name() {
            return name;
        }

        /** Who this phone heard it from. A relay may be announcing a room it is not in. */
        public String fromId() {
            return fromId;
        }

        /** When the announcement says the room last changed, on the announcer's clock. */
        public long stampMillis() {
            return stampMillis;
        }

        /** When this phone heard it, on this phone's clock. Only this value decides expiry. */
        public long seenAtMillis() {
            return seenAtMillis;
        }

        private Entry withName(String newName) {
            return new Entry(room, newName, fromId, stampMillis, seenAtMillis);
        }

        private Entry seenAgain(long nowMillis) {
            return new Entry(room, name, fromId, stampMillis, nowMillis);
        }

        @Override
        public String toString() {
            return "RoomDirectory.Entry(id=" + id() + ", name=" + name + ")";
        }
    }

    private final Map<String, Entry> entries;

    private RoomDirectory(Map<String, Entry> entries) {
        this.entries = entries;
    }

    /** The list before anything has been heard. */
    public static RoomDirectory empty() {
        return new RoomDirectory(Collections.<String, Entry>emptyMap());
    }

    /**
     * Records an announcement. Anything that is not an announcement is ignored rather than refused,
     * because the same pipe carries membership frames and a directory is not their gatekeeper: an
     * invite handled here would be an invite the room code never sees.
     *
     * <p>Deduplication is by room id. A newer stamp wins, which is what makes a rename settle instead
     * of alternating between two names as members repeat themselves. An announcement older than what
     * is already known still refreshes the entry's lifetime — the room is being talked about — but it
     * cannot make the name go backwards.
     */
    public RoomDirectory with(RoomFrame frame, String fromId, long nowMillis) {
        if (frame == null || fromId == null || frame.kind() != RoomFrame.Kind.ADVERTISE) {
            return this;
        }
        String name;
        try {
            name = frame.name();
        } catch (IllegalStateException noName) {
            return this;
        }
        if (name == null) {
            return this;
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || trimmed.length() > GroupChat.MAX_NAME_LENGTH) {
            return this;
        }
        String key = frame.room().value();
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        Entry known = updated.get(key);
        if (known == null) {
            updated.put(key, new Entry(frame.room(), trimmed, fromId, frame.stampMillis(), nowMillis));
        } else if (frame.stampMillis() > known.stampMillis()) {
            updated.put(key, new Entry(frame.room(), trimmed, fromId, frame.stampMillis(), nowMillis));
        } else {
            updated.put(key, known.seenAgain(nowMillis));
        }
        return new RoomDirectory(Collections.unmodifiableMap(cap(updated, nowMillis)));
    }

    /** Drops one room, by id. Joining a room, or blocking whoever announced it, does this. */
    public RoomDirectory without(String roomIdHex) {
        if (roomIdHex == null || !entries.containsKey(roomIdHex)) {
            return this;
        }
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        updated.remove(roomIdHex);
        return new RoomDirectory(Collections.unmodifiableMap(updated));
    }

    /** Forgets everything that has not been heard of inside {@link #LIFETIME_MILLIS}. */
    public RoomDirectory prune(long nowMillis) {
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>();
        boolean changed = false;
        for (Map.Entry<String, Entry> entry : entries.entrySet()) {
            if (nowMillis - entry.getValue().seenAtMillis() > LIFETIME_MILLIS) {
                changed = true;
            } else {
                updated.put(entry.getKey(), entry.getValue());
            }
        }
        return changed ? new RoomDirectory(Collections.unmodifiableMap(updated)) : this;
    }

    /**
     * What a person should be shown, sorted by name then id: every room still fresh that they are not
     * already in. Ids in {@code excludeRoomIds} — the rooms this phone has joined or left — are left
     * out, since offering a room to somebody who is already in it is noise.
     */
    public List<Entry> entries(long nowMillis, Set<String> excludeRoomIds) {
        ArrayList<Entry> fresh = new ArrayList<Entry>();
        for (Entry entry : entries.values()) {
            if (nowMillis - entry.seenAtMillis() > LIFETIME_MILLIS) {
                continue;
            }
            if (excludeRoomIds != null && excludeRoomIds.contains(entry.id())) {
                continue;
            }
            fresh.add(entry);
        }
        Collections.sort(fresh, new Comparator<Entry>() {
            @Override
            public int compare(Entry left, Entry right) {
                int byName = left.name().compareToIgnoreCase(right.name());
                return byName != 0 ? byName : left.id().compareTo(right.id());
            }
        });
        if (fresh.size() > MAX_ENTRIES) {
            fresh = new ArrayList<Entry>(fresh.subList(0, MAX_ENTRIES));
        }
        return Collections.unmodifiableList(fresh);
    }

    /** What this phone knows about one room, or null. */
    public Entry find(String roomIdHex, long nowMillis) {
        Entry entry = roomIdHex == null ? null : entries.get(roomIdHex);
        if (entry == null || nowMillis - entry.seenAtMillis() > LIFETIME_MILLIS) {
            return null;
        }
        return entry;
    }

    /** How many rooms are remembered, fresh or not. */
    public int size() {
        return entries.size();
    }

    private static Map<String, Entry> cap(Map<String, Entry> candidate, long nowMillis) {
        Map<String, Entry> live = new LinkedHashMap<String, Entry>();
        for (Map.Entry<String, Entry> entry : candidate.entrySet()) {
            if (nowMillis - entry.getValue().seenAtMillis() <= LIFETIME_MILLIS) {
                live.put(entry.getKey(), entry.getValue());
            }
        }
        // Over the cap, the entry heard longest ago goes: the list is about now, so the stalest room is
        // the one least likely to still be there.
        while (live.size() > MAX_ENTRIES) {
            String victim = null;
            long victimSeen = Long.MAX_VALUE;
            for (Map.Entry<String, Entry> entry : live.entrySet()) {
                if (entry.getValue().seenAtMillis() < victimSeen) {
                    victimSeen = entry.getValue().seenAtMillis();
                    victim = entry.getKey();
                }
            }
            if (victim == null) {
                break;
            }
            live.remove(victim);
        }
        return live;
    }

    @Override
    public String toString() {
        return "RoomDirectory(rooms=" + entries.size() + ")";
    }
}
