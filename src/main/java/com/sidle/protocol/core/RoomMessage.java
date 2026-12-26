package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * What actually travels when someone speaks to a room.
 *
 * <p>A private room's message is sealed once per member, so the recipient learns nothing about the
 * audience from the envelope: the envelope is addressed to them alone. But the room needs to say
 * three things the envelope cannot carry — which room it belongs to, who else it went to, and the
 * words — so those three are carried inside the sealed plaintext, where only the members can see
 * them.
 *
 * <p>Carrying the audience has two consequences worth stating. It lets every member see the same
 * receipt count as the sender (no member has to be told separately), and it makes a message's
 * audience a fact the recipient can compare against later claims. It also means a member who was
 * left out can be told, later, exactly which messages did not include them.
 *
 * <p>The format is a line, not JSON: the core has no business importing a parser, the body is last
 * so it never needs escaping, and a reader can be written in any language in a few lines. The
 * leading control character cannot be typed, so a message that merely looks like a room message
 * remains an ordinary message.
 */
public final class RoomMessage {
    /** Cannot occur in typed text, so it can never be confused with an ordinary message body. */
    public static final String MARKER = "\u0001RM1|";

    public static final int MAX_BODY_CHARS = 4000;
    public static final int MAX_AUDIENCE = 64;

    private final GroupId room;
    private final List<Identity> audience;
    private final String body;

    private RoomMessage(GroupId room, List<Identity> audience, String body) {
        this.room = room;
        this.audience = audience;
        this.body = body;
    }

    /** Builds a message for a room. The audience is deduplicated and put in a stable order. */
    public static RoomMessage of(GroupId room, Collection<Identity> audience, String body) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        if (body == null) {
            throw new NullPointerException("Body must not be null");
        }
        String trimmed = body.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("A room message needs a body");
        }
        if (trimmed.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("A room message is at most " + MAX_BODY_CHARS
                    + " characters");
        }
        List<Identity> members = new ArrayList<Identity>();
        java.util.TreeSet<String> ordered = new java.util.TreeSet<String>();
        if (audience != null) {
            for (Identity member : audience) {
                if (member != null) {
                    ordered.add(member.identityHash());
                }
            }
        }
        if (ordered.size() > MAX_AUDIENCE) {
            throw new IllegalArgumentException("A room message addresses at most " + MAX_AUDIENCE
                    + " people");
        }
        for (String hash : ordered) {
            members.add(Identity.fromIdentityHash(hash));
        }
        return new RoomMessage(room, Collections.unmodifiableList(members), trimmed);
    }

    public GroupId room() {
        return room;
    }

    /** Who the message was sealed for, excluding the sender. */
    public List<Identity> audience() {
        return audience;
    }

    public String body() {
        return body;
    }

    public boolean isFor(Identity member) {
        return member != null && audience.contains(member);
    }

    /** True when a sealed plaintext is a room message rather than an ordinary one. */
    public static boolean looksLikeRoomMessage(String plaintext) {
        return plaintext != null && plaintext.startsWith(MARKER);
    }

    public String encode() {
        StringBuilder out = new StringBuilder(body.length() + 64 + audience.size() * 65);
        out.append(MARKER).append(room.value()).append('|');
        for (int i = 0; i < audience.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            out.append(audience.get(i).identityHash());
        }
        out.append('|').append(body);
        return out.toString();
    }

    public static RoomMessage decode(String plaintext) {
        if (!looksLikeRoomMessage(plaintext)) {
            throw new IllegalArgumentException("Not a room message");
        }
        String rest = plaintext.substring(MARKER.length());
        int roomEnd = rest.indexOf('|');
        if (roomEnd < 0) {
            throw new IllegalArgumentException("Room message has no audience field");
        }
        int audienceEnd = rest.indexOf('|', roomEnd + 1);
        if (audienceEnd < 0) {
            throw new IllegalArgumentException("Room message has no body");
        }
        GroupId room = GroupId.of(rest.substring(0, roomEnd));
        LinkedHashSet<String> hashes = new LinkedHashSet<String>();
        String audienceField = rest.substring(roomEnd + 1, audienceEnd);
        if (!audienceField.isEmpty()) {
            for (String hash : audienceField.split(",")) {
                if (hash.length() != 64 || !hash.matches("[0-9a-f]{64}")) {
                    throw new IllegalArgumentException("Room message has a malformed member");
                }
                hashes.add(hash);
            }
        }
        if (hashes.size() > MAX_AUDIENCE) {
            throw new IllegalArgumentException("Room message addresses too many people");
        }
        List<Identity> members = new ArrayList<Identity>(hashes.size());
        for (String hash : hashes) {
            members.add(Identity.fromIdentityHash(hash));
        }
        String body = rest.substring(audienceEnd + 1);
        if (body.trim().isEmpty()) {
            throw new IllegalArgumentException("Room message has an empty body");
        }
        return new RoomMessage(room, Collections.unmodifiableList(members), body);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RoomMessage)) {
            return false;
        }
        RoomMessage that = (RoomMessage) other;
        return room.equals(that.room) && audience.equals(that.audience) && body.equals(that.body);
    }

    @Override
    public int hashCode() {
        return (room.hashCode() * 31 + audience.hashCode()) * 31 + body.hashCode();
    }

    @Override
    public String toString() {
        return "RoomMessage(room=" + room + ", audience=" + audience.size() + ")";
    }
}
