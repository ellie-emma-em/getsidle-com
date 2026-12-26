package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomSeal;
import com.sidle.protocol.core.SealedHold;

import java.nio.charset.StandardCharsets;

/**
 * Bodies that arrived before their key.
 *
 * <p>This is the one place in the app where losing a packet is unrecoverable: the sender believes the
 * message was delivered to the room, the recipient has the bytes in front of them, and the only thing
 * missing is a small frame that was travelling on another envelope. The tests therefore press on the three
 * things that decide whether the words come back: the body opens once and only once, it stays while its key
 * is missing, and the bookkeeping around it — deduplication, the cap, the week — never silently discards
 * something that would still have opened.
 */
public final class SealedHoldTests {

    private static final GroupId ROOM = GroupId.fromSeed("study room");
    private static final GroupId OTHER = GroupId.fromSeed("other room");
    private static final String SENDER = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String SENDER_TWO = "fedcba9876543210fedcba9876543210fedcba9876543210fedcba9876543210";
    private static final RoomKeyRing GENERATION_ONE = RoomKeyRing.founding(bytes("key-0")).rotated(bytes("key-1"));

    private SealedHoldTests() {
    }

    public static void register() {
        aBodyOpensOnceItsKeyArrivesAndThenLeavesTheHold();
        aBodyWhoseKeyIsStillMissingStays();
        theSameSealedTextTwiceIsOneBody();
        aBodyOlderThanAWeekIsDropped();
        theCapDropsTheOldestBody();
        openedBodiesComeBackInArrivalOrderWithTheirSender();
        anotherRoomsBodyDoesNotOpenWithThisRoomsKey();
        aBodyThatCanNeverParseIsDroppedRatherThanKept();
        anEmptyHoldOpensNothing();
        theEnvelopeItCameInIsRemembered();
    }

    private static void aBodyOpensOnceItsKeyArrivesAndThenLeavesTheHold() {
        test("a body opens once its key arrives, and leaves the hold when it does", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold().with(body(sealedIn("hello room", GENERATION_ONE), 1_000L));
                SealedHold.Drain drain = hold.openWith(GENERATION_ONE);
                assertEquals(Integer.valueOf(1), Integer.valueOf(drain.opened().size()));
                assertEquals("hello room", drain.opened().get(0).text());
                assertTrue(drain.remaining().isEmpty(), "a body that opened is not held again");
                assertEquals(Integer.valueOf(1), Integer.valueOf(hold.size()),
                        "opening a hold returns a new hold; the one it came from is untouched");
            }
        });
    }

    private static void aBodyWhoseKeyIsStillMissingStays() {
        test("a body whose key is still missing stays exactly as it was", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold().with(body(sealedIn("hello room", GENERATION_ONE), 1_000L));
                RoomKeyRing earlier = RoomKeyRing.founding(bytes("key-0"));
                SealedHold.Drain drain = hold.openWith(earlier);
                assertTrue(drain.opened().isEmpty(), "the older generation cannot open a newer seal");
                assertEquals(Integer.valueOf(1), Integer.valueOf(drain.remaining().size()));
                assertEquals(hold, drain.remaining(), "the hold is unchanged, not rebuilt");
            }
        });
    }

    private static void theSameSealedTextTwiceIsOneBody() {
        test("the same sealed text arriving twice is one body, and the first arrival keeps the clock", new Harness.CheckedRunnable() {
            public void run() {
                String sealed = sealedIn("hello room", GENERATION_ONE);
                SealedHold hold = new SealedHold()
                        .with(body(sealed, 1_000L))
                        .with(body(sealed, 9_000L));
                assertEquals(Integer.valueOf(1), Integer.valueOf(hold.size()));
                assertEquals(Long.valueOf(1_000L),
                        Long.valueOf(hold.bodies().get(0).arrivedAtMillis()));
            }
        });
    }

    private static void aBodyOlderThanAWeekIsDropped() {
        test("a body older than a week is dropped; a younger one is kept", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold()
                        .with(body(sealedIn("old", GENERATION_ONE), 1_000L))
                        .with(body(sealedIn("new", GENERATION_ONE), 100_000_000L));
                assertEquals(Integer.valueOf(2), Integer.valueOf(hold.expiredAt(100_000_000L).size()),
                        "the younger body is inside the week and the older one has not run out yet");
                SealedHold oneLeft = hold.expiredAt(100_000_000L + SealedHold.TTL_MILLIS - 1L);
                assertEquals(Integer.valueOf(1), Integer.valueOf(oneLeft.size()));
                assertEquals("new", RoomSeal.open(oneLeft.bodies().get(0).sealed(), GENERATION_ONE),
                        "one millisecond inside the week is inside, and the wrong body was dropped");
                assertTrue(hold.expiredAt(100_000_000L + SealedHold.TTL_MILLIS + 1L).isEmpty(),
                        "one millisecond outside it is not");
            }
        });
    }

    private static void theCapDropsTheOldestBody() {
        test("the cap drops the oldest body, not the newest", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold();
                for (int i = 0; i < SealedHold.MAX_HELD + 5; i++) {
                    hold = hold.with(body(sealedIn("line " + i, GENERATION_ONE), 1_000L + i));
                }
                assertEquals(Integer.valueOf(SealedHold.MAX_HELD), Integer.valueOf(hold.size()));
                assertEquals("line 5",
                        RoomSeal.open(hold.bodies().get(0).sealed(), GENERATION_ONE),
                        "the five oldest went first");
                assertEquals("line " + (SealedHold.MAX_HELD + 4),
                        RoomSeal.open(hold.bodies().get(hold.size() - 1).sealed(), GENERATION_ONE));
            }
        });
    }

    private static void openedBodiesComeBackInArrivalOrderWithTheirSender() {
        test("opened bodies come back in arrival order, each with its own sender", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold()
                        .with(new SealedHold.Body(sealedIn("first", GENERATION_ONE), ROOM, SENDER, 2_000L))
                        .with(new SealedHold.Body(sealedIn("second", GENERATION_ONE), ROOM, SENDER_TWO,
                                1_000L));
                SealedHold.Drain drain = hold.openWith(GENERATION_ONE);
                assertEquals(Integer.valueOf(2), Integer.valueOf(drain.opened().size()));
                assertEquals("first", drain.opened().get(0).text());
                assertEquals(SENDER, drain.opened().get(0).body().senderId(),
                        "each opened body keeps the sender the envelope named");
                assertEquals("second", drain.opened().get(1).text());
                assertEquals(SENDER_TWO, drain.opened().get(1).body().senderId());
                assertEquals(ROOM, drain.opened().get(1).body().room());
                assertEquals(Long.valueOf(1_000L),
                        Long.valueOf(drain.opened().get(1).body().arrivedAtMillis()));
            }
        });
    }

    private static void anotherRoomsBodyDoesNotOpenWithThisRoomsKey() {
        test("a body from another room does not open with this room's key", new Harness.CheckedRunnable() {
            public void run() {
                String elsewhere = RoomSeal.seal(OTHER, "not ours",
                        RoomKeyRing.founding(bytes("another key entirely")).current());
                SealedHold hold = new SealedHold()
                        .with(new SealedHold.Body(elsewhere, OTHER, SENDER, 1_000L));
                SealedHold.Drain drain = hold.openWith(GENERATION_ONE);
                assertTrue(drain.opened().isEmpty(), "the header names the room, and the tag agrees");
                assertEquals(Integer.valueOf(1), Integer.valueOf(drain.remaining().size()));
            }
        });
    }

    private static void aBodyThatCanNeverParseIsDroppedRatherThanKept() {
        test("a body that can never parse is dropped rather than kept forever", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold hold = new SealedHold()
                        .with(new SealedHold.Body("not a sealed body", ROOM, SENDER, 1_000L));
                SealedHold.Drain drain = hold.openWith(GENERATION_ONE);
                assertTrue(drain.opened().isEmpty());
                assertTrue(drain.remaining().isEmpty(), "there is no generation that will ever explain it");
            }
        });
    }

    private static void anEmptyHoldOpensNothing() {
        test("an empty hold opens nothing and stays empty", new Harness.CheckedRunnable() {
            public void run() {
                SealedHold.Drain drain = new SealedHold().openWith(GENERATION_ONE);
                assertTrue(drain.opened().isEmpty());
                assertTrue(drain.remaining().isEmpty());
                assertFalse(new SealedHold().equals(null));
            }
        });
    }

    private static void theEnvelopeItCameInIsRemembered() {
        test("a held body keeps the envelope it arrived in, so a recovered line has a name", new Harness.CheckedRunnable() {
            public void run() {
                String sealed = sealedIn("hello room", GENERATION_ONE);
                SealedHold hold = new SealedHold().with(new SealedHold.Body(sealed, ROOM, SENDER,
                        1_000L, "abc123"));
                SealedHold.Drain drain = hold.openWith(GENERATION_ONE);
                assertEquals(Integer.valueOf(1), Integer.valueOf(drain.opened().size()));
                assertEquals("abc123", drain.opened().get(0).body().wireId());
                assertEquals("", body(sealed, 1_000L).wireId(),
                        "a body held without an envelope says so rather than inventing one");
            }
        });
    }

    private static SealedHold.Body body(String sealed, long arrivedAtMillis) {
        return new SealedHold.Body(sealed, ROOM, SENDER, arrivedAtMillis);
    }

    private static String sealedIn(String text, RoomKeyRing ring) {
        return RoomSeal.seal(ROOM, text, ring.current());
    }

    private static byte[] bytes(String label) {
        byte[] material = new byte[32];
        byte[] seed = label.getBytes(StandardCharsets.UTF_8);
        for (int i = 0; i < material.length; i++) {
            material[i] = (byte) (seed[i % seed.length] + i * 17);
        }
        return material;
    }
}
