package com.sidle.protocol.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Every generation of a room's key that this phone holds.
 *
 * <p>Current generation for new traffic, older generations for reading history. Nothing is deleted
 * when a key rotates: a member who leaves cannot learn the next key, but the messages they were part
 * of stay readable to the people who were there, which is the whole point of keeping history after a
 * revocation.
 *
 * <p>Rotation needs exactly one rotator, or {@code n} members will rotate simultaneously and scatter
 * the room across {@code n} keys. In a decentralised design there is no election to run, so the rule is
 * deterministic and local: the accepted member with the lowest identity hash rotates. Every phone
 * computes the same answer from the room it already holds, with no traffic and no disagreement,
 * including when half the room is out of range and later rejoins at the higher epoch.
 */
public final class RoomKeyRing {
    private final Map<Integer, RoomKey> byEpoch;

    private RoomKeyRing(Map<Integer, RoomKey> byEpoch) {
        this.byEpoch = byEpoch;
    }

    /** A fresh room, sealed with its first generation. */
    public static RoomKeyRing founding(byte[] material) {
        RoomKey root = RoomKey.fromMaterial(material, 0);
        Map<Integer, RoomKey> keys = new LinkedHashMap<Integer, RoomKey>();
        keys.put(Integer.valueOf(root.epoch()), root);
        return new RoomKeyRing(Collections.unmodifiableMap(keys));
    }

    /** Rebuilds a ring from stored generations, as needed after a restart or an import. */
    public static RoomKeyRing restore(Iterable<RoomKey> keys) {
        if (keys == null) {
            throw new NullPointerException("Keys must not be null");
        }
        Map<Integer, RoomKey> stored = new LinkedHashMap<Integer, RoomKey>();
        for (RoomKey key : keys) {
            if (key == null) {
                throw new NullPointerException("Keys must not contain null");
            }
            stored.put(Integer.valueOf(key.epoch()), key);
        }
        if (stored.isEmpty()) {
            throw new IllegalArgumentException("A room holds at least one key generation");
        }
        return new RoomKeyRing(Collections.unmodifiableMap(stored));
    }

    /** The newest generation, used to seal everything this phone sends. */
    public RoomKey current() {
        int highest = -1;
        for (Integer epoch : byEpoch.keySet()) {
            highest = Math.max(highest, epoch.intValue());
        }
        RoomKey current = byEpoch.get(Integer.valueOf(highest));
        if (current == null) {
            throw new IllegalStateException("A ring always holds a current generation");
        }
        return current;
    }

    public int currentEpoch() {
        return current().epoch();
    }

    /** A generation this phone can still read, or {@code null} when it never had it. */
    public RoomKey keyFor(int epoch) {
        return byEpoch.get(Integer.valueOf(epoch));
    }

    /** True when a frame sealed with this generation can be opened here. */
    public boolean canOpen(int epoch) {
        return byEpoch.containsKey(Integer.valueOf(epoch));
    }

    /** Adds a generation received from another member; the newer epoch always wins. */
    public RoomKeyRing accept(RoomKey key) {
        if (key == null) {
            throw new NullPointerException("Key must not be null");
        }
        Map<Integer, RoomKey> updated = new LinkedHashMap<Integer, RoomKey>(byEpoch);
        updated.put(Integer.valueOf(key.epoch()), key);
        return new RoomKeyRing(Collections.unmodifiableMap(updated));
    }

    /**
     * Starts the next generation from new shared entropy. Called by the rotator after a membership
     * change: a join so the newcomer cannot read what came before, a revocation so the person who left
     * cannot read what comes after.
     */
    public RoomKeyRing rotated(byte[] material) {
        return accept(RoomKey.fromMaterial(material, currentEpoch() + 1));
    }

    /** How many generations are held, i.e. how far back this phone can read. */
    public int size() {
        return byEpoch.size();
    }

    /**
     * The member who rotates when this room's membership changes: the accepted member with the lowest
     * identity hash, or {@code null} when nobody is accepted. Deterministic on every phone.
     */
    public static Identity rotatorOf(GroupChat room) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        Identity chosen = null;
        for (Identity member : room.joined()) {
            if (chosen == null || member.identityHash().compareTo(chosen.identityHash()) < 0) {
                chosen = member;
            }
        }
        return chosen;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof RoomKeyRing && byEpoch.equals(((RoomKeyRing) other).byEpoch);
    }

    @Override
    public int hashCode() {
        return byEpoch.hashCode();
    }

    @Override
    public String toString() {
        return "RoomKeyRing(epochs=" + byEpoch.size() + ", current=" + currentEpoch() + ")";
    }
}
