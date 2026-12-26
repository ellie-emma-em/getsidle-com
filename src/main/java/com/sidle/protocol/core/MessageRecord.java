package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Locally persisted chat line. Message text is encrypted at rest by LocalStore.
 *
 * <p>Three kinds of line share this type because they share a transcript: a direct message, a
 * message said in a room, and a system line the phone wrote itself when somebody's presence
 * changed. Keeping them in one list is what lets a room transcript read in the order things
 * happened, markers included.
 *
 * <p>A room message carried one sealed copy per member, each with its own wire id, so the room
 * line owns a list of {@link Part}s: wire id, member, and when that member confirmed. That is the
 * whole of delivery evidence — the ledger that counts it lives in the portable core, and this type
 * only stores the facts it counts.
 */
public final class MessageRecord {
    public static final String DIRECTION_IN = "IN";
    public static final String DIRECTION_OUT = "OUT";
    /** Written by this phone, not by a person: a presence marker. */
    public static final String DIRECTION_SYS = "SYS";
    public static final String STATE_QUEUED = "QUEUED";
    public static final String STATE_RECEIVED = "RECEIVED";
    /** The recipient's node confirmed this envelope; it is no longer retransmitted. */
    public static final String STATE_DELIVERED = "DELIVERED";

    private final String id;
    private final String peerId;
    private final String direction;
    private final String text;
    private final long createdAtMillis;
    private final String state;
    /** Empty for a direct message; the room's stable id for a room message. */
    private final String roomId;
    /** Who a room message was addressed to at send time, excluding the sender. */
    private final List<String> audience;
    /** One sealed copy per recipient, for a room message this phone sent. */
    private final List<Part> parts;

    public MessageRecord(String id, String peerId, String direction, String text,
                         long createdAtMillis, String state) {
        this(id, peerId, direction, text, createdAtMillis, state, "",
                Collections.<String>emptyList(), Collections.<Part>emptyList());
    }

    public MessageRecord(String id, String peerId, String direction, String text,
                         long createdAtMillis, String state, String roomId,
                         List<String> audience, List<Part> parts) {
        this.id = id;
        this.peerId = peerId;
        this.direction = direction;
        this.text = text;
        this.createdAtMillis = createdAtMillis;
        this.state = state;
        this.roomId = roomId == null ? "" : roomId;
        this.audience = audience == null
                ? Collections.<String>emptyList()
                : Collections.unmodifiableList(new ArrayList<String>(audience));
        this.parts = parts == null
                ? Collections.<Part>emptyList()
                : Collections.unmodifiableList(new ArrayList<Part>(parts));
    }

    public String id() {
        return id;
    }

    public String peerId() {
        return peerId;
    }

    public String direction() {
        return direction;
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

    public String roomId() {
        return roomId;
    }

    public List<String> audience() {
        return audience;
    }

    public List<Part> parts() {
        return parts;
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

    public Part partFor(String wireId) {
        for (Part part : parts) {
            if (part.wireId().equals(wireId)) {
                return part;
            }
        }
        return null;
    }

    /** Who has confirmed this line, in the order the copies were sealed. */
    public List<String> receivers() {
        ArrayList<String> result = new ArrayList<String>();
        for (Part part : parts) {
            if (part.received() && !result.contains(part.memberId())) {
                result.add(part.memberId());
            }
        }
        return Collections.unmodifiableList(result);
    }

    public List<String> awaiting() {
        ArrayList<String> result = new ArrayList<String>();
        for (Part part : parts) {
            if (!part.received() && !result.contains(part.memberId())) {
                result.add(part.memberId());
            }
        }
        return Collections.unmodifiableList(result);
    }

    public boolean complete() {
        return awaiting().isEmpty();
    }

    /** Same line with one recipient's copy confirmed, and the line marked delivered when done. */
    public MessageRecord withReceipt(String wireId, long receivedAtMillis) {
        if (parts.isEmpty()) {
            return this;
        }
        ArrayList<Part> updated = new ArrayList<Part>(parts.size());
        boolean changed = false;
        for (Part part : parts) {
            if (part.wireId().equals(wireId) && !part.received()) {
                updated.add(part.received(receivedAtMillis));
                changed = true;
            } else {
                updated.add(part);
            }
        }
        if (!changed) {
            return this;
        }
        MessageRecord next = new MessageRecord(id, peerId, direction, text, createdAtMillis,
                state, roomId, audience, updated);
        return next.complete() ? next.withState(STATE_DELIVERED) : next;
    }

    /** The same line in another state, keeping every recipient's evidence with it. */
    public MessageRecord withState(String newState) {
        return new MessageRecord(id, peerId, direction, text, createdAtMillis, newState, roomId,
                audience, parts);
    }

    /** One sealed copy of a room message: who it was for, and when they confirmed it. */
    public static final class Part {
        private final String wireId;
        private final String memberId;
        private final long receivedAtMillis;

        public Part(String wireId, String memberId, long receivedAtMillis) {
            this.wireId = wireId;
            this.memberId = memberId;
            this.receivedAtMillis = receivedAtMillis;
        }

        public String wireId() {
            return wireId;
        }

        public String memberId() {
            return memberId;
        }

        public long receivedAtMillis() {
            return receivedAtMillis;
        }

        public boolean received() {
            return receivedAtMillis > 0L;
        }

        public Part received(long atMillis) {
            return new Part(wireId, memberId, atMillis);
        }
    }
}
