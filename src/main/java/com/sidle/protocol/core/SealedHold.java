package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Bodies this phone received but could not open, kept until the key that opens them arrives.
 *
 * <p>Key distribution is not instantaneous. A room can rotate its key while one member is asleep, and a
 * message sealed under the new generation can reach that member before the key frame that explains it,
 * because they travel as separate envelopes and nothing guarantees their order. Throwing such a body away
 * is the one failure a messenger cannot explain away later: the words existed, the recipient had a copy,
 * and it evaporated because a packet arrived a few seconds early.
 *
 * <p>So the body is held. It is already sealed, so holding it costs nothing in privacy: this phone cannot
 * read it, and neither can anybody who takes the phone. When a new generation is adopted, {@link #openWith}
 * walks the held bodies once and hands back the ones that now open — the rest stay, because a later
 * generation may still be the one that explains them.
 *
 * <p>Three limits keep that honest. A body is identified by its sealed text, so a relay that hands the same
 * envelope over twice cannot grow the list. The list is capped, and the oldest body goes first: an
 * unopenable body is worth keeping for a while, not forever. And a body expires after a week, since a key
 * that has not arrived by then is a key that is not coming, and a hold is not a library.
 */
public final class SealedHold {

    /** How many unopenable bodies a phone keeps before the oldest is dropped. */
    public static final int MAX_HELD = 200;

    /** How long a body waits for its key before this phone gives up on it. */
    public static final long TTL_MILLIS = 7L * 24L * 60L * 60L * 1000L;

    private final List<Body> bodies;

    /** An empty hold. */
    public SealedHold() {
        this.bodies = Collections.emptyList();
    }

    private SealedHold(List<Body> bodies) {
        this.bodies = Collections.unmodifiableList(bodies);
    }

    /** One body that arrived before its key did. */
    public static final class Body {
        private final String sealed;
        private final GroupId room;
        private final String senderId;
        private final long arrivedAtMillis;
        private final String wireId;

        public Body(String sealed, GroupId room, String senderId, long arrivedAtMillis) {
            this(sealed, room, senderId, arrivedAtMillis, "");
        }

        /**
         * The same body, remembering the envelope it came in.
         *
         * <p>The envelope's id is what a line recovered later has to be stored under, because that is the
         * name its receipt already used. It is optional: a body that arrived in some other envelope still
         * opens, it just has no wire name of its own.
         */
        public Body(String sealed, GroupId room, String senderId, long arrivedAtMillis, String wireId) {
            if (sealed == null || room == null || senderId == null) {
                throw new NullPointerException("A held body needs its text, its room and its sender");
            }
            if (arrivedAtMillis < 0L) {
                throw new IllegalArgumentException("An arrival instant is never negative");
            }
            this.sealed = sealed;
            this.room = room;
            this.senderId = senderId;
            this.arrivedAtMillis = arrivedAtMillis;
            this.wireId = wireId == null ? "" : wireId;
        }

        /** The id of the envelope this body arrived in, or empty when it was held without one. */
        public String wireId() {
            return wireId;
        }

        public String sealed() {
            return sealed;
        }

        public GroupId room() {
            return room;
        }

        public String senderId() {
            return senderId;
        }

        public long arrivedAtMillis() {
            return arrivedAtMillis;
        }
    }

    /** A body that now opens, with the words it was carrying. */
    public static final class Opened {
        private final Body body;
        private final String text;

        Opened(Body body, String text) {
            this.body = body;
            this.text = text;
        }

        public Body body() {
            return body;
        }

        public String text() {
            return text;
        }
    }

    /** What one attempt to open the hold produced: the words, and what is still waiting. */
    public static final class Drain {
        private final SealedHold remaining;
        private final List<Opened> opened;

        Drain(SealedHold remaining, List<Opened> opened) {
            this.remaining = remaining;
            this.opened = Collections.unmodifiableList(opened);
        }

        public SealedHold remaining() {
            return remaining;
        }

        public List<Opened> opened() {
            return opened;
        }
    }

    /**
     * Adds one body. A body already held changes nothing — the same sealed text is the same body, and the
     * first arrival is when it started waiting.
     */
    public SealedHold with(Body body) {
        if (body == null) {
            throw new NullPointerException("Body must not be null");
        }
        for (Body held : bodies) {
            if (held.sealed().equals(body.sealed())) {
                return this;
            }
        }
        ArrayList<Body> next = new ArrayList<Body>(bodies.size() + 1);
        next.addAll(bodies);
        next.add(body);
        while (next.size() > MAX_HELD) {
            int oldest = 0;
            for (int i = 1; i < next.size(); i++) {
                if (next.get(i).arrivedAtMillis() < next.get(oldest).arrivedAtMillis()) {
                    oldest = i;
                }
            }
            next.remove(oldest);
        }
        return new SealedHold(next);
    }

    /** Drops bodies that have waited longer than {@link #TTL_MILLIS}. */
    public SealedHold expiredAt(long nowMillis) {
        ArrayList<Body> kept = new ArrayList<Body>(bodies.size());
        for (Body body : bodies) {
            if (nowMillis - body.arrivedAtMillis() <= TTL_MILLIS) {
                kept.add(body);
            }
        }
        return kept.size() == bodies.size() ? this : new SealedHold(kept);
    }

    /**
     * Tries every held body against the generations this phone now holds. Bodies that open are removed and
     * returned in arrival order; bodies that do not stay where they are, for a key that may still come.
     */
    public Drain openWith(RoomKeyRing ring) {
        if (ring == null) {
            throw new NullPointerException("A key ring is required");
        }
        ArrayList<Body> waiting = new ArrayList<Body>(bodies.size());
        ArrayList<Opened> opened = new ArrayList<Opened>();
        for (Body body : bodies) {
            if (!RoomSeal.looksSealed(body.sealed())) {
                // A body that will never parse cannot start parsing later; holding it would only cost room.
                continue;
            }
            String text = RoomSeal.tryOpen(body.sealed(), ring);
            if (text == null) {
                waiting.add(body);
            } else {
                opened.add(new Opened(body, text));
            }
        }
        return new Drain(new SealedHold(waiting), opened);
    }

    public int size() {
        return bodies.size();
    }

    public boolean isEmpty() {
        return bodies.isEmpty();
    }

    /** The held bodies in arrival order, oldest first. */
    public List<Body> bodies() {
        return bodies;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof SealedHold)) {
            return false;
        }
        SealedHold that = (SealedHold) other;
        if (bodies.size() != that.bodies.size()) {
            return false;
        }
        for (int i = 0; i < bodies.size(); i++) {
            Body left = bodies.get(i);
            Body right = that.bodies.get(i);
            if (!left.sealed().equals(right.sealed())
                    || left.arrivedAtMillis() != right.arrivedAtMillis()) {
                return false;
            }
        }
        return true;
    }

    @Override
    public int hashCode() {
        int result = 7;
        for (Body body : bodies) {
            result = 31 * result + body.sealed().hashCode();
        }
        return result;
    }

    @Override
    public String toString() {
        return "SealedHold(" + bodies.size() + " waiting)";
    }
}
