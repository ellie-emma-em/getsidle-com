package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * When a private room's key must be replaced, and by whom.
 *
 * <p>A room key is only worth rotating if exactly one phone does it. Two phones rotating at once would
 * scatter the room across two keys at the same epoch, and messages sealed under the losing key would
 * become unreadable to the winner — a split brain with no error message. {@link RoomKeyRing#rotatorOf}
 * answers "who" without any traffic: the joined member with the lowest identity hash, which every phone
 * computes identically from the room it already holds.
 *
 * <p>This class answers "when", and the answer is deliberately narrow:
 *
 * <ul>
 *   <li><b>A departure rotates.</b> Somebody leaving, being removed, or declining after being accepted
 *       changes who may read what comes next, so the key changes. The phone that left keeps every
 *       generation it already had — history it was part of stays its own — and never receives another.
 *       If the rotator is the one who left, the remaining member with the lowest hash rotates, which is
 *       computable by everyone without asking.</li>
 *   <li><b>A join distributes, it does not rotate.</b> The newcomer is handed the current generation by
 *       whoever has it. Rotating on a join would need the newcomer to mint a key before they hold one,
 *       which cannot work when the newcomer happens to have the lowest hash. Distributing also means
 *       today's key is what a new member gets, not the room's whole past: they read from the moment
 *       they arrived, which is the choice this project made rather than an accident.</li>
 * </ul>
 *
 * <p>The stamp is how a phone notices the room moved: a short digest of the joined identities, so a
 * departure is visible without comparing lists, and a phone that has been offline for a week still
 * knows whether its key is one membership behind.
 *
 * <p>Being out of range is not a departure and never rotates anything. A room where half the phones are
 * asleep is the normal case, and rotating on silence would mean a new key every time somebody walked
 * into a lift.
 */
public final class RoomKeyRotation {

    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private RoomKeyRotation() {
    }

    /**
     * A short digest of who is currently joined, in a stable order.
     *
     * <p>Two phones that agree about the membership compute the same stamp; a phone that missed a
     * departure computes a different one. It reveals nothing about who is in the room beyond what the
     * members already know, because it never leaves the phone that computed it.
     */
    public static String stamp(GroupChat room) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        ArrayList<String> ids = new ArrayList<String>();
        for (Identity member : room.joined()) {
            ids.add(member.identityHash());
        }
        Collections.sort(ids);
        StringBuilder joined = new StringBuilder(ids.size() * 65);
        for (String id : ids) {
            joined.append(id).append(',');
        }
        return digest(joined.toString().getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Whether this phone must mint the next generation after a departure.
     *
     * <p>Ask this only after a departure has been applied — a leave, a removal, or a refusal of an
     * accepted place. A join is a distribution, not a rotation, and asking here after a join would
     * rotate for the wrong reason.
     *
     * @param room       the room as this phone now knows it, after the departure
     * @param self       this phone's identity
     * @param ring       the generations this phone holds, or {@code null} if it holds none yet
     * @param boundStamp the stamp the current key was minted or accepted for, or {@code null} if unknown
     * @return true when this phone is the rotator and the membership has moved since that key
     */
    public static boolean shouldRotateOnDeparture(GroupChat room, Identity self, RoomKeyRing ring,
                                                  String boundStamp) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        if (self == null) {
            throw new NullPointerException("Identity must not be null");
        }
        if (ring == null) {
            // Nothing to rotate from. A phone that holds no key waits for one instead of inventing it.
            return false;
        }
        if (!room.isMember(self)) {
            return false;
        }
        Identity rotator = RoomKeyRing.rotatorOf(room);
        if (rotator == null || !rotator.equals(self)) {
            return false;
        }
        return boundStamp == null || !boundStamp.equals(stamp(room));
    }

    /**
     * True when {@code key} is a generation this phone should adopt: newer than everything it holds.
     * Old keys are still accepted into history by {@link RoomKeyRing}, but a frame that offers an epoch
     * the phone already has at or above is a duplicate or a replay and changes nothing.
     */
    public static boolean isNextGeneration(RoomKeyRing ring, RoomKey key) {
        if (key == null) {
            throw new NullPointerException("Key must not be null");
        }
        if (ring == null) {
            return key.epoch() == 0;
        }
        return key.epoch() > ring.currentEpoch();
    }

    /**
     * The generations a newcomer needs to read the room from now on: exactly the current one. Older
     * generations stay on the phones that were there, which is what keeps a new member from being handed
     * a conversation they were not part of.
     */
    public static List<RoomKey> forNewcomer(RoomKeyRing ring) {
        if (ring == null) {
            return Collections.emptyList();
        }
        ArrayList<RoomKey> keys = new ArrayList<RoomKey>(1);
        keys.add(ring.current());
        return Collections.unmodifiableList(keys);
    }

    private static String digest(byte[] input) {
        byte[] bytes;
        try {
            bytes = MessageDigest.getInstance("SHA-256").digest(input);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required by the platform", impossible);
        }
        StringBuilder hex = new StringBuilder(16);
        for (int i = 0; i < 8; i++) {
            int unsigned = bytes[i] & 0xff;
            hex.append(HEX[unsigned >>> 4]);
            hex.append(HEX[unsigned & 0x0f]);
        }
        return hex.toString();
    }
}
