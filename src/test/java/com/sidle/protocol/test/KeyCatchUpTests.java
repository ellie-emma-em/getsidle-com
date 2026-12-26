package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.KeyCatchUp;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomKeyRotation;
import com.sidle.protocol.core.RoomRecord;

import java.util.Arrays;
import java.util.Collections;

/**
 * Giving a stale member the current generation, and refusing everybody else.
 *
 * <p>The rule under test is what keeps a room private and still usable: encryption stays with the people
 * who accepted an invitation, and one of them who spent a week out of range can read again when they
 * come back. Handing a key to an invitee, to someone who left, or to a phone that was never in the room
 * would each turn a room into a broadcast.
 */
public final class KeyCatchUpTests {

    private KeyCatchUpTests() {
    }

    public static void register() {
        neverHandedMeansHandIt();
        theSameGenerationIsNotOfferedTwice();
        anOlderGenerationIsBehindSoHandAgain();
        anInvitedPhoneGetsNothing();
        somebodyWhoLeftGetsNothing();
        aStrangerGetsNothing();
        aPhoneHandsNothingToItself();
        aPhoneThatLeftHandsNothing();
        noRingMeansNothing();
        noRoomMeansNothing();
        emptyIdentityMeansNothing();
        keyToHandIsAlwaysTheNewest();
        epochHandedMatchesTheKey();
        keyToHandRefusesAnEmptyRing();
        aGapOfThreeIsAdopted();
        theOldKeyStillReadsHistory();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "catch-up-peer");
    }

    private static RoomKeyRing ringAt(int epochs) {
        byte[] material = new byte[] {7, 7, 7, 7, 7, 7, 7, 7};
        RoomKeyRing ring = RoomKeyRing.founding(material);
        for (int i = 1; i < epochs; i++) {
            ring = ring.rotated(material);
        }
        return ring;
    }

    private static RoomRecord record() {
        Identity ada = who("ada");
        Identity bo = who("bo");
        Identity cy = who("cy");
        GroupChat room = GroupChat.createPrivate(GroupId.of("ab" + repeat('1', 30)), "Tea", ada)
                .withInvite(bo)
                .withJoin(bo)
                .withInvite(cy);
        return new RoomRecord(room, 1000L, 1000L, null);
    }

    private static String repeat(char c, int times) {
        char[] out = new char[times];
        Arrays.fill(out, c);
        return new String(out);
    }

    private static void neverHandedMeansHandIt() {
        test("catch-up hands the current generation to a joined member who has had none", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            assertTrue(KeyCatchUp.shouldHand(ring, room, who("bo").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void theSameGenerationIsNotOfferedTwice() {
        test("catch-up stops once a member has this generation", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            assertFalse(KeyCatchUp.shouldHand(ring, room, who("bo").identityHash(),
                    who("ada").identityHash(), 2));
        });
    }

    private static void anOlderGenerationIsBehindSoHandAgain() {
        test("catch-up resumes when the room has moved past what a member was given", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(4);
            assertTrue(KeyCatchUp.shouldHand(ring, room, who("bo").identityHash(),
                    who("ada").identityHash(), 2));
        });
    }

    private static void anInvitedPhoneGetsNothing() {
        test("catch-up refuses a phone that has not accepted its invitation", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(2);
            assertFalse(KeyCatchUp.shouldHand(ring, room, who("cy").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
            assertTrue(room.isInvited(who("cy").identityHash()));
        });
    }

    private static void somebodyWhoLeftGetsNothing() {
        test("catch-up refuses a member who left, and their history stays theirs", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            RoomRecord departed = new RoomRecord(room.chat().withLeave(who("bo")), 1000L, 1000L, null);
            assertTrue(departed.isDeparted(who("bo").identityHash()));
            assertFalse(KeyCatchUp.shouldHand(ring, departed, who("bo").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void aStrangerGetsNothing() {
        test("catch-up refuses a phone that was never in the room", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            assertFalse(KeyCatchUp.shouldHand(ring, room, who("zoe").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void aPhoneHandsNothingToItself() {
        test("catch-up never hands a key to the phone that holds it", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            String ada = who("ada").identityHash();
            assertFalse(KeyCatchUp.shouldHand(ring, room, ada, ada, KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void aPhoneThatLeftHandsNothing() {
        test("catch-up refuses to hand from a phone that is no longer a member", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(3);
            RoomRecord departed = new RoomRecord(room.chat().withLeave(who("ada")), 1000L, 1000L, null);
            assertFalse(KeyCatchUp.shouldHand(ring, departed, who("bo").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void noRingMeansNothing() {
        test("catch-up hands nothing when this phone holds no key", () -> {
            RoomRecord room = record();
            assertFalse(KeyCatchUp.shouldHand(null, room, who("bo").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void noRoomMeansNothing() {
        test("catch-up hands nothing for a room this phone does not have", () -> {
            RoomKeyRing ring = ringAt(2);
            assertFalse(KeyCatchUp.shouldHand(ring, null, who("bo").identityHash(),
                    who("ada").identityHash(), KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void emptyIdentityMeansNothing() {
        test("catch-up treats an empty or null member as nobody", () -> {
            RoomRecord room = record();
            RoomKeyRing ring = ringAt(2);
            String ada = who("ada").identityHash();
            assertFalse(KeyCatchUp.shouldHand(ring, room, null, ada, KeyCatchUp.NEVER_HANDED));
            assertFalse(KeyCatchUp.shouldHand(ring, room, "", ada, KeyCatchUp.NEVER_HANDED));
        });
    }

    private static void keyToHandIsAlwaysTheNewest() {
        test("catch-up hands the newest generation, not one in between", () -> {
            RoomKeyRing ring = ringAt(5);
            assertEquals(Integer.valueOf(4), Integer.valueOf(KeyCatchUp.keyToHand(ring).epoch()));
            assertEquals(Integer.valueOf(4), Integer.valueOf(ring.currentEpoch()));
        });
    }

    private static void epochHandedMatchesTheKey() {
        test("catch-up records the epoch of the key it sent", () -> {
            RoomKeyRing ring = ringAt(2);
            assertEquals(Integer.valueOf(KeyCatchUp.keyToHand(ring).epoch()),
                    Integer.valueOf(KeyCatchUp.epochHanded(ring)));
            assertEquals(Integer.valueOf(1), Integer.valueOf(KeyCatchUp.epochHanded(ring)));
        });
    }

    private static void keyToHandRefusesAnEmptyRing() {
        test("catch-up cannot hand a key from no ring", () -> {
            assertThrows(NullPointerException.class, () -> KeyCatchUp.keyToHand(null));
            assertThrows(NullPointerException.class, () -> KeyCatchUp.epochHanded(null));
        });
    }

    private static void aGapOfThreeIsAdopted() {
        test("a member three generations behind adopts the current one rather than waiting", () -> {
            RoomKeyRing behind = ringAt(1);
            RoomKeyRing ahead = ringAt(4);
            RoomKey current = KeyCatchUp.keyToHand(ahead);
            assertTrue(RoomKeyRotation.isNextGeneration(behind, current));
            RoomKeyRing caughtUp = behind.accept(current);
            assertEquals(Integer.valueOf(current.epoch()), Integer.valueOf(caughtUp.currentEpoch()));
        });
    }

    private static void theOldKeyStillReadsHistory() {
        test("catching up keeps the generations the member already held", () -> {
            RoomKeyRing behind = ringAt(2);
            RoomKey first = behind.keyFor(0);
            RoomKeyRing caughtUp = behind.accept(KeyCatchUp.keyToHand(ringAt(4)));
            assertEquals(first, caughtUp.keyFor(0));
            assertEquals(behind.keyFor(1), caughtUp.keyFor(1));
            assertTrue(caughtUp.size() > behind.size());
        });
    }
}
