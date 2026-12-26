package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomSeal;

import java.util.Arrays;

/**
 * The room layer, tested as the thing it is: a lock on words, not a claim about them.
 *
 * <p>These tests exist because this is the code that decides whether a removed member can still read
 * what the room says. A seal that a stale peer can open, or a reader that guesses past a tampered
 * header, would be worse than no seal at all, since the rest of the design reports a room as private
 * once this layer exists.
 */
public final class RoomSealTests {

    private RoomSealTests() {
    }

    public static void register() {
        aSealedBodyOpensUnderTheSameGeneration();
        everyGenerationStaysReadableAfterARotation();
        aRemovedMemberCannotOpenWhatComesAfterItsGeneration();
        anotherRoomsKeyOpensNothing();
        tamperingIsNotANewWord();
        anEditedHeaderIsRefusedEvenWithTheRealKey();
        aHeaderNamesTheRoomSoTheReaderKnowsWhichKeyToReachFor();
        ordinaryTextIsNotASealedBody();
        emptyAndPlainBodiesSurviveTheRoundTrip();
    }

    private static GroupId room(String seed) {
        return GroupId.fromSeed(seed);
    }

    private static void aSealedBodyOpensUnderTheSameGeneration() {
        test("a sealed room body opens again with the generation that sealed it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing ring = RoomKeyRing.founding(material(3));
                        String body = (char) 1 + "RM1|room|hello there";
                        String sealed = RoomSeal.seal(room("kitchen"), body, ring.current());
                        assertTrue(RoomSeal.looksSealed(sealed));
                        assertFalse(sealed.contains("hello"),
                                "the words must not be visible in a sealed body");
                        assertEquals(body, RoomSeal.open(sealed, ring));
                    }
                });
    }

    private static void everyGenerationStaysReadableAfterARotation() {
        test("a rotation leaves the history of the room readable", new Harness.CheckedRunnable() {
            public void run() {
                RoomKeyRing ring = RoomKeyRing.founding(material(5));
                String before = RoomSeal.seal(room("kitchen"), "before", ring.current());
                RoomKeyRing rotated = ring.rotated(material(6));
                String after = RoomSeal.seal(room("kitchen"), "after", rotated.current());
                assertEquals("before", RoomSeal.open(before, rotated));
                assertEquals("after", RoomSeal.open(after, rotated));
                // The old generation alone is still enough for the old line, and this is deliberate:
                // rotating a key changes what comes next, it does not rewrite the past.
                assertEquals("before", RoomSeal.open(before, ring));
            }
        });
    }

    private static void aRemovedMemberCannotOpenWhatComesAfterItsGeneration() {
        test("a member who left cannot open what the room says after the rotation",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing left = RoomKeyRing.founding(material(9));
                        RoomKeyRing remaining = left.rotated(material(10));
                        final String sealed = RoomSeal.seal(room("kitchen"), "after the removal",
                                remaining.current());
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomSeal.open(sealed, RoomKeyRing.founding(material(9)));
                            }
                        });
                    }
                });
    }

    private static void anotherRoomsKeyOpensNothing() {
        test("a key from another room opens nothing", new Harness.CheckedRunnable() {
            public void run() {
                RoomKey mine = RoomKeyRing.founding(material(11)).current();
                final String sealed = RoomSeal.seal(room("kitchen"), "private", mine);
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        RoomSeal.open(sealed, RoomKeyRing.founding(material(12)));
                    }
                });
            }
        });
    }

    private static void tamperingIsNotANewWord() {
        test("a changed body character is refused, not decoded into something else",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing ring = RoomKeyRing.founding(material(13));
                        String sealed = RoomSeal.seal(room("kitchen"), "pay the rent", ring.current());
                        int at = sealed.length() - 3;
                        char original = sealed.charAt(at);
                        final String tampered = sealed.substring(0, at)
                                + (original == 'A' ? 'B' : 'A') + sealed.substring(at + 1);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomSeal.open(tampered, RoomKeyRing.founding(material(13)));
                            }
                        });
                    }
                });
    }

    private static void anEditedHeaderIsRefusedEvenWithTheRealKey() {
        test("a header edited to name another generation does not authenticate",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing ring = RoomKeyRing.founding(material(15));
                        String sealed = RoomSeal.seal(room("kitchen"), "words", ring.current());
                        // Point the header at a generation the reader holds but that did not seal this.
                        final String moved = sealed.replaceFirst(":0:", ":1:");
                        assertFalse(moved.equals(sealed), "the test needs the header to actually change");
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomSeal.open(moved, ring.rotated(material(16)));
                            }
                        });
                    }
                });
    }

    private static void aHeaderNamesTheRoomSoTheReaderKnowsWhichKeyToReachFor() {
        test("the room is readable from a sealed body without opening it", new Harness.CheckedRunnable() {
            public void run() {
                RoomKeyRing ring = RoomKeyRing.founding(material(17));
                GroupId kitchen = room("kitchen");
                String sealed = RoomSeal.seal(kitchen, "words", ring.current());
                assertEquals(kitchen, RoomSeal.roomOf(sealed));
                assertTrue(sealed.startsWith(RoomSeal.MARKER + kitchen.value() + ":"));
            }
        });
    }

    private static void ordinaryTextIsNotASealedBody() {
        test("typed text is never mistaken for a sealed body", new Harness.CheckedRunnable() {
            public void run() {
                assertFalse(RoomSeal.looksSealed((char) 1 + "RM1|room|words"));
                assertFalse(RoomSeal.looksSealed("hello"));
                assertFalse(RoomSeal.looksSealed(""));
                assertFalse(RoomSeal.looksSealed(null));
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        RoomSeal.open("hello", RoomKeyRing.founding(material(18)));
                    }
                });
            }
        });
    }

    private static void emptyAndPlainBodiesSurviveTheRoundTrip() {
        test("an empty body and a long one both survive sealing", new Harness.CheckedRunnable() {
            public void run() {
                RoomKeyRing ring = RoomKeyRing.founding(material(19));
                assertEquals("", RoomSeal.open(RoomSeal.seal(room("kitchen"), "", ring.current()),
                        ring));
                StringBuilder long3 = new StringBuilder();
                for (int i = 0; i < 120; i++) {
                    long3.append("0123456789");
                }
                String body = long3.toString();
                assertEquals(body, RoomSeal.open(RoomSeal.seal(room("kitchen"), body,
                        ring.current()), ring));
            }
        });
    }

    private static byte[] material(int seed) {
        byte[] bytes = new byte[RoomKey.KEY_BYTES];
        Arrays.fill(bytes, (byte) seed);
        return bytes;
    }
}
