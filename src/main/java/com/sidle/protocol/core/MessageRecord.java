package com.sidle.protocol.core;

/**
 * One immutable line in a conversation, together with the local facts this phone holds about it.
 *
 * <p>A direct message travels in one sealed envelope. A room line travels once as a signed, unencrypted
 * broadcast; it is not copied or sealed separately for each member. In both cases this record stores what
 * is shown locally, not a per-recipient receipt ledger. There are no delivery or read receipts: a reply is
 * the only acknowledgement, and each phone stores accepted messages independently.
 */
public final class MessageRecord {
    public static final String DIRECTION_IN = "IN";
    public static final String DIRECTION_OUT = "OUT";
    /** A local presence marker, not something another person said. */
    public static final String DIRECTION_SYS = "SYS";

    private final String id;
    private final String peerId;
    private final String direction;
    private final String text;
    private final long createdAtMillis;
    private final String roomId;

    /** A direct line or local marker, with no room id. */
    public MessageRecord(String id, String peerId, String direction, String text, long createdAtMillis) {
        this(id, peerId, direction, text, createdAtMillis, "");
    }

    /** A line in a room when {@code roomId} is non-empty, or a direct line when it is empty. */
    public MessageRecord(String id, String peerId, String direction, String text, long createdAtMillis,
            String roomId) {
        this.id = id;
        this.peerId = peerId;
        this.direction = direction;
        this.text = text;
        this.createdAtMillis = createdAtMillis;
        this.roomId = roomId == null ? "" : roomId;
    }

    public String id() {
        return id;
    }

    /** The other person for a direct line, or the author for an incoming room line. */
    public String peerId() {
        return peerId;
    }

    public String direction() {
        return direction;
    }

    public String text() {
        return text;
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    public String roomId() {
        return roomId;
    }

    public boolean incoming() {
        return DIRECTION_IN.equals(direction);
    }

    public boolean system() {
        return DIRECTION_SYS.equals(direction);
    }

    public boolean inRoom() {
        return !roomId.isEmpty();
    }
}
