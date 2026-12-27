package com.sidle.protocol.core;

/**
 * One immutable line in a conversation, together with the delivery state this phone observed.
 *
 * <p>A direct message travels in one sealed envelope. A room line travels once as a signed,
 * unencrypted broadcast; it is not copied or sealed separately for each member. In both cases this
 * record stores what is shown locally, not a per-recipient receipt ledger.
 *
 * <p>{@link #STATE_QUEUED} means this phone may still offer the outgoing wire message.
 * {@link #STATE_DELIVERED} means an attributed receipt accepted by the application stopped that
 * retransmission. {@link #STATE_UNCONFIRMED} means the application stopped offering the message
 * before any receipt arrived, so delivery is unknown rather than failed. The application verifies
 * and attributes receipts; this value only preserves the resulting state.
 */
public final class MessageRecord {
    public static final String DIRECTION_IN = "IN";
    public static final String DIRECTION_OUT = "OUT";
    /** A local presence marker, not something another person said. */
    public static final String DIRECTION_SYS = "SYS";

    public static final String STATE_QUEUED = "QUEUED";
    /** The addressed peer confirmed a direct message, or a signed receipt confirmed a room line. */
    public static final String STATE_DELIVERED = "DELIVERED";
    public static final String STATE_RECEIVED = "RECEIVED";
    /**
     * This phone stopped offering the wire message before any receipt arrived, so delivery is
     * simply unknown: the peer may have read it, or may never have heard it. It is a terminal
     * state, and it never replaces {@link #STATE_DELIVERED}, because a receipt is evidence and a
     * queue is not.
     */
    public static final String STATE_UNCONFIRMED = "UNCONFIRMED";

    private final String id;
    private final String peerId;
    private final String direction;
    private final String text;
    private final long createdAtMillis;
    private final String state;
    private final String roomId;

    /** A direct line or local marker, with no room id. */
    public MessageRecord(String id, String peerId, String direction, String text,
                         long createdAtMillis, String state) {
        this(id, peerId, direction, text, createdAtMillis, state, "");
    }

    /** A line in a room when {@code roomId} is non-empty, or a direct line when it is empty. */
    public MessageRecord(String id, String peerId, String direction, String text,
                         long createdAtMillis, String state, String roomId) {
        this.id = id;
        this.peerId = peerId;
        this.direction = direction;
        this.text = text;
        this.createdAtMillis = createdAtMillis;
        this.state = state;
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

    public String state() {
        return state;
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

    /** The same line with a new locally observed state, or this instance when nothing changes. */
    public MessageRecord withState(String nextState) {
        if (state == null ? nextState == null : state.equals(nextState)) {
            return this;
        }
        return new MessageRecord(id, peerId, direction, text, createdAtMillis, nextState, roomId);
    }
}
