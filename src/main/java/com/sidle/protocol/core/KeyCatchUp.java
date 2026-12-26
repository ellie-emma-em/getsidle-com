package com.sidle.protocol.core;

/**
 * Decides when a phone re-hands a room's current key to a member who is behind.
 *
 * <p>A rotation is distributed to whoever is reachable at that moment. A member who was out of range
 * keeps the generation they had: they can still read what they were part of, and they cannot read a
 * word written after the room moved. Silence is not a departure (see {@link RoomKeyRotation}), so their
 * place in the room is intact — only their key is stale. This class says when to fix that, and it is the
 * only place that answers, so the answer is one rule rather than a habit spread across call sites.
 *
 * <p>The rule: hand the current generation to a peer who is a joined member of a room this phone is also
 * joined to, once per generation per peer, and never to anybody else. Invited people have not agreed,
 * so they get nothing; people who left or were removed keep the history they were part of and get
 * nothing; this phone hands nothing to itself. Handing the current generation and not the ones in
 * between is deliberate: the generations are independent values, and the receiver's promise — "you read
 * from the moment you arrived" — would be broken by a phone quietly delivering a member the two
 * generations they slept through.
 *
 * <p>Only an epoch is remembered, not a key: the guard exists to avoid repeating a small frame, not to
 * keep a second copy of the room's secret. Nothing here is on any wire, and the decision is pure — it
 * reads a ring and a room and returns a boolean — so it can be tested without a radio.
 */
public final class KeyCatchUp {

    /** No generation has been handed to this peer yet, this run. */
    public static final int NEVER_HANDED = -1;

    private KeyCatchUp() {
    }

    /**
     * Whether this phone should send {@code ring.current()} to {@code memberId} now.
     *
     * @param ring            the generations this phone holds, or {@code null} if it holds none
     * @param room            the room as this phone knows it, or {@code null} for an unknown room
     * @param memberId        the peer this phone is about to talk to
     * @param selfId          this phone's identity hash, so it never hands a key to itself
     * @param lastHandedEpoch the newest generation already handed to that peer in this room, or
     *                        {@link #NEVER_HANDED}
     * @return true when the peer is a joined member, this phone is too, and the peer has been handed
     *         nothing newer than the generation this phone holds
     */
    public static boolean shouldHand(RoomKeyRing ring, RoomRecord room, String memberId, String selfId,
            int lastHandedEpoch) {
        if (ring == null || room == null) {
            return false;
        }
        if (memberId == null || memberId.isEmpty() || memberId.equals(selfId)) {
            return false;
        }
        if (!room.isMember(memberId)) {
            return false;
        }
        if (selfId == null || !room.isMember(selfId)) {
            return false;
        }
        return ring.currentEpoch() > lastHandedEpoch;
    }

    /**
     * The generation to send after {@link #shouldHand} says yes: always the newest this phone holds.
     *
     * <p>Never {@code null} when the ring is not, so a caller that forgot to check cannot send nothing
     * and believe it succeeded.
     */
    public static RoomKey keyToHand(RoomKeyRing ring) {
        if (ring == null) {
            throw new NullPointerException("A ring is required to hand a key");
        }
        return ring.current();
    }

    /**
     * The epoch to record after a successful hand, so the same generation is not offered twice.
     */
    public static int epochHanded(RoomKeyRing ring) {
        return keyToHand(ring).epoch();
    }
}
