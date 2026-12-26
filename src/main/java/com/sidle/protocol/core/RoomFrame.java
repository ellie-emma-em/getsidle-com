package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * One membership event in a private room, as it travels inside an envelope.
 *
 * <p>The open room has no membership to talk about: everyone reachable is in it. A private room does,
 * and six things can happen to it — somebody is invited, accepts, declines, renames it, leaves, or is
 * revoked. A seventh says nothing about membership at all: a room announces that it exists, so that
 * anyone in range can see it in the list and join it. Each of those is a decision or a fact that must
 * reach the people it concerns, so each is a frame.
 *
 * <p>The frame is a line rather than JSON for the same reason {@link RoomMessage} is: the core has no
 * business importing a parser, the fields are fixed, and a reader in any language is a few lines of
 * splitting. The leading control character cannot be typed, so ordinary chat text can never be
 * mistaken for a membership event.
 *
 * <p>What the frame deliberately does <em>not</em> carry: who sent it. The envelope already proves
 * that, with a signature over the sender's identity and its own id, and repeating it here would give
 * two sources that could disagree. The envelope also addresses each copy to one person, so an invite
 * needs no "to" field either.
 *
 * <p>A frame is a statement of fact about the sender, not an instruction the receiver must obey:
 * {@code LEAVE} from a member is how a phone learns it was removed, and {@code REVOKE} naming a third
 * party is accepted only from a joined member of that room. {@link #kind()} says what was said; the
 * rules for acting on it live in {@link GroupChat}.
 */
public final class RoomFrame {

    /** Cannot occur in typed text, so it can never be confused with a chat message. */
    public static final String MARKER = "\u0001RF1|";

    /** The longest frame accepted, which is a name plus a room id plus a stamp. */
    public static final int MAX_FRAME_CHARS = 512;

    /** What happened to the room. */
    public enum Kind {
        /** "Join us": the room id, its display name, and when the invitation was offered. */
        INVITE,
        /** "I accept": sent to the inviter, who is then responsible for telling the room. */
        ACCEPT,
        /** "No thanks": the invitation is over. The inviter may offer a fresh one later. */
        DECLINE,
        /** "This room is called …" from a member who accepted and has not left. */
        RENAME,
        /** "I am leaving": history stays everywhere, the room stays for the others. */
        LEAVE,
        /** "This person is no longer with us", naming them. Accepted from a joined member. */
        REVOKE,
        /**
         * "This person accepted": the inviter telling the rest of the room, naming the new member.
         * Without it every other member would keep believing the room is one smaller than it is.
         */
        JOIN,
        /**
         * "This room exists", carrying its name. Sent by members to everyone in range, whether or not
         * the receiver has ever been invited, so the list of rooms that can be joined is the same on
         * every phone nearby. A private chat is never advertised: it is not something to walk into.
         */
        ADVERTISE,
        /**
         * "You would be welcome here": the personal half of an invitation to a room, carrying its
         * name so the notification can say what it is about. It grants nothing. The room could have
         * been joined from the list without it, and this frame exists only so somebody hears about a
         * room because a person thought of them.
         */
        WELCOME
    }

    private final Kind kind;
    private final GroupId room;
    private final String payload;
    private final long stampMillis;

    private RoomFrame(Kind kind, GroupId room, String payload, long stampMillis) {
        this.kind = kind;
        this.room = room;
        this.payload = payload;
        this.stampMillis = stampMillis;
    }

    /** An invitation, carrying the name the invitee will see before accepting or declining. */
    public static RoomFrame invite(GroupId room, String name, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.INVITE, room, name(name), stampMillis);
    }

    /** Agreement to take part. Nothing is readable to the invitee before this frame is sent. */
    public static RoomFrame accept(GroupId room, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.ACCEPT, room, "", stampMillis);
    }

    /** Refusal of an invitation. It is not a comment on the room and can be followed by a re-invite. */
    public static RoomFrame decline(GroupId room, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.DECLINE, room, "", stampMillis);
    }

    /** A new display name for the room. The room's identity is untouched by it. */
    public static RoomFrame rename(GroupId room, String name, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.RENAME, room, name(name), stampMillis);
    }

    /** The sender is leaving. Not a deletion: the room and its history stay on every phone. */
    public static RoomFrame leave(GroupId room, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.LEAVE, room, "", stampMillis);
    }

    /** The sender is removing somebody else, named by identity hash. */
    public static RoomFrame revoke(GroupId room, Identity subject, long stampMillis) {
        return new RoomFrame(Kind.REVOKE, room, subject(subject), stampMillis);
    }

    /** The sender is telling the room that somebody's invite was accepted, naming them. */
    public static RoomFrame join(GroupId room, Identity member, long stampMillis) {
        return new RoomFrame(Kind.JOIN, room, subject(member), stampMillis);
    }

    /**
     * The sender is telling whoever is in range that this room exists, and what it is called. No
     * membership, no invitation and no consent: a room is a channel, and this frame is its sign on
     * the door.
     */
    public static RoomFrame advertise(GroupId room, String name, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.ADVERTISE, room, name(name), stampMillis);
    }

    /**
     * The sender is saying that the receiver would be welcome in this room, by name. It is a courtesy
     * with a notification attached, not a key: the room is joinable by anybody who can see it.
     */
    public static RoomFrame welcome(GroupId room, String name, long stampMillis) {
        requireRoom(room);
        return new RoomFrame(Kind.WELCOME, room, name(name), stampMillis);
    }

    public Kind kind() {
        return kind;
    }

    public GroupId room() {
        return room;
    }

    /**
     * The invitation's or the room's new name, for {@link Kind#INVITE}, {@link Kind#RENAME},
     * {@link Kind#ADVERTISE} and {@link Kind#WELCOME}.
     */
    public String name() {
        if (kind != Kind.INVITE && kind != Kind.RENAME && kind != Kind.ADVERTISE
                && kind != Kind.WELCOME) {
            throw new IllegalStateException("A " + kind + " frame carries no name");
        }
        return payload;
    }

    /** The identity being removed or added, for {@link Kind#REVOKE} and {@link Kind#JOIN}. */
    public Identity subject() {
        if (kind != Kind.REVOKE && kind != Kind.JOIN) {
            throw new IllegalStateException("A " + kind + " frame carries no subject");
        }
        return Identity.fromIdentityHash(payload);
    }

    /**
     * When the sender says this happened, on its own clock. Used for ordering and for refusing
     * ancient frames, never as a security decision: clocks are the sender's, not ours.
     */
    public long stampMillis() {
        return stampMillis;
    }

    public String encode() {
        String field = payload;
        if (kind == Kind.INVITE || kind == Kind.RENAME || kind == Kind.ADVERTISE
                || kind == Kind.WELCOME) {
            // Names are the one field a person writes, so they travel encoded: an emoji, a '|' or a
            // space at either end must never be able to break the line or be silently mangled.
            field = Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(payload.getBytes(StandardCharsets.UTF_8));
        }
        return MARKER + kind.name() + "|" + room.value() + "|" + field + "|" + stampMillis;
    }

    /** True when this text is a membership frame rather than something a person typed. */
    public static boolean looksLikeRoomFrame(String text) {
        return text != null && text.startsWith(MARKER);
    }

    /**
     * Reads a frame back. Anything malformed is refused rather than guessed at, because a frame is
     * acted on: a half-understood invite must not become a room on the invitee's phone.
     */
    public static RoomFrame decode(String text) {
        if (text == null) {
            throw new NullPointerException("Frame must not be null");
        }
        if (text.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("Room frame is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a room frame");
        }
        String body = text.substring(MARKER.length());
        List<String> fields = split(body);
        if (fields.size() != 4) {
            throw new IllegalArgumentException("Room frame needs 4 fields, found " + fields.size());
        }
        Kind kind;
        try {
            kind = Kind.valueOf(fields.get(0));
        } catch (IllegalArgumentException unknown) {
            throw new IllegalArgumentException("Unknown room frame kind: " + fields.get(0));
        }
        GroupId room = GroupId.of(fields.get(1));
        String payload = fields.get(2);
        long stamp = parseStamp(fields.get(3));
        switch (kind) {
            case INVITE:
            case RENAME:
            case ADVERTISE:
            case WELCOME:
                return new RoomFrame(kind, room, name(decodeName(payload)), stamp);
            case REVOKE:
            case JOIN:
                if (payload.length() != 64) {
                    throw new IllegalArgumentException("A revocation needs a 64-character identity");
                }
                return new RoomFrame(kind, room, payload, stamp);
            default:
                if (!payload.isEmpty()) {
                    throw new IllegalArgumentException("A " + kind + " frame carries no payload");
                }
                return new RoomFrame(kind, room, "", stamp);
        }
    }

    private static List<String> split(String body) {
        ArrayList<String> fields = new ArrayList<String>(4);
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            if (body.charAt(i) == '|') {
                fields.add(body.substring(start, i));
                start = i + 1;
            }
        }
        fields.add(body.substring(start));
        return fields;
    }

    private static long parseStamp(String value) {
        if (value.isEmpty() || value.length() > 19) {
            throw new IllegalArgumentException("Room frame has no usable timestamp");
        }
        try {
            long stamp = Long.parseLong(value);
            if (stamp < 0L) {
                throw new IllegalArgumentException("Room frame timestamp is negative");
            }
            return stamp;
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Room frame timestamp is not a number", invalid);
        }
    }

    private static String subject(Identity subject) {
        if (subject == null) {
            throw new NullPointerException("This frame needs a subject");
        }
        return subject.identityHash();
    }

    private static void requireRoom(GroupId room) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
    }

    private static String decodeName(String encoded) {
        if (encoded.isEmpty() || encoded.length() > 4 * GroupChat.MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("A room name field is empty or too long");
        }
        try {
            return new String(Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException notBase64) {
            throw new IllegalArgumentException("A room name field is not base64url", notBase64);
        }
    }

    /**
     * The limit is the one {@link GroupChat} applies: a name that cannot be set cannot be sent, and a
     * name that can be set can always be sent.
     */
    private static String name(String value) {
        if (value == null) {
            throw new NullPointerException("A name must not be null");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("A room needs a name");
        }
        if (trimmed.length() > GroupChat.MAX_NAME_LENGTH) {
            throw new IllegalArgumentException("A room name is at most "
                    + GroupChat.MAX_NAME_LENGTH + " characters");
        }
        return trimmed;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RoomFrame)) {
            return false;
        }
        RoomFrame that = (RoomFrame) other;
        return kind == that.kind && room.equals(that.room) && payload.equals(that.payload)
                && stampMillis == that.stampMillis;
    }

    @Override
    public int hashCode() {
        int result = kind.hashCode();
        result = 31 * result + room.hashCode();
        result = 31 * result + payload.hashCode();
        result = 31 * result + (int) (stampMillis ^ (stampMillis >>> 32));
        return result;
    }

    @Override
    public String toString() {
        return kind + " in " + room.value().substring(0, 8);
    }
}
