package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A name this phone gives to a handful of people, kept on this phone and never sent anywhere.
 *
 * <p>An affinity group exists so that inviting five friends is one action instead of five. It is not a
 * room, has no id on any wire, and nobody in it is told it exists: the group is a selection the owner saved,
 * and the only thing it can produce is a series of ordinary one-to-one invitations, each of which still
 * needs the recipient's consent. There is deliberately no frame for it, so there is nothing to leak.
 *
 * <p>Membership is a set of identity hashes, bounded and de-duplicated. Names are for people; the moment
 * anything is decided -- who to invite, who is already in the room -- the hash decides.
 */
public final class AffinityGroup {

    /** Members a group holds. A bulk invite that large is a broadcast, and this app has no broadcasts. */
    public static final int MAX_MEMBERS = 32;

    /** An id and a count, so two groups with the same name are still different groups. */
    public static final int ID_HEX = 32;

    private final String id;
    private final String name;
    private final Set<String> members;
    private final long createdAtMillis;

    private AffinityGroup(String id, String name, Set<String> members, long createdAtMillis) {
        this.id = id;
        this.name = name;
        this.members = Collections.unmodifiableSet(new LinkedHashSet<String>(members));
        this.createdAtMillis = createdAtMillis;
    }

    /** A new group. The caller mints the id, because randomness is the app's job, not the core's. */
    public static AffinityGroup create(String id, String name, Collection<String> members,
            long createdAtMillis) {
        requireId(id);
        String cleaned = Profile.cleanName(name);
        if (createdAtMillis < 0L) {
            throw new IllegalArgumentException("A group's creation instant is never negative");
        }
        LinkedHashSet<String> checked = new LinkedHashSet<String>();
        if (members != null) {
            for (String member : members) {
                addMember(checked, member);
            }
        }
        return new AffinityGroup(id, cleaned, checked, createdAtMillis);
    }

    public static boolean looksLikeId(String value) {
        if (value == null || value.length() != ID_HEX) {
            return false;
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                return false;
            }
        }
        return true;
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public Set<String> members() {
        return members;
    }

    public List<String> memberList() {
        return new ArrayList<String>(members);
    }

    public int size() {
        return members.size();
    }

    public boolean contains(String identityHash) {
        return members.contains(identityHash);
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    /** A copy with one more member. Adding somebody already there changes nothing rather than throwing. */
    public AffinityGroup withMember(String identityHash) {
        LinkedHashSet<String> next = new LinkedHashSet<String>(members);
        addMember(next, identityHash);
        return new AffinityGroup(id, name, next, createdAtMillis);
    }

    public AffinityGroup withoutMember(String identityHash) {
        LinkedHashSet<String> next = new LinkedHashSet<String>(members);
        next.remove(identityHash);
        return new AffinityGroup(id, name, next, createdAtMillis);
    }

    /** The group as somebody else sees it: this phone is not one of its own friends. */
    public AffinityGroup without(String identityHash) {
        return withoutMember(identityHash);
    }

    public AffinityGroup renamed(String newName) {
        return new AffinityGroup(id, Profile.cleanName(newName), members, createdAtMillis);
    }

    private static void addMember(Set<String> target, String identityHash) {
        if (identityHash == null) {
            throw new NullPointerException("A group member is required");
        }
        if (identityHash.length() != 64) {
            throw new IllegalArgumentException("A group member is a 64 character identity hash");
        }
        for (int i = 0; i < identityHash.length(); i++) {
            char c = identityHash.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException("A group member is lowercase hex");
            }
        }
        if (!target.contains(identityHash) && target.size() >= MAX_MEMBERS) {
            throw new IllegalArgumentException("A group holds at most " + MAX_MEMBERS + " people");
        }
        target.add(identityHash);
    }

    private static void requireId(String value) {
        if (!looksLikeId(value)) {
            throw new IllegalArgumentException("A group id is 32 lowercase hex characters");
        }
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof AffinityGroup && id.equals(((AffinityGroup) other).id);
    }

    @Override
    public int hashCode() {
        return id.hashCode();
    }

    @Override
    public String toString() {
        return "AffinityGroup(" + name + ", " + members.size() + " people)";
    }
}
