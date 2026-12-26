package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyFrame;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomKeyRotation;

import java.util.Arrays;
import java.util.List;

/**
 * Room keys that actually move: handing a generation to one member, rotating after a departure, and
 * refusing everything in between.
 *
 * <p>The assertions here are the ones that decide whether a room is private in fact or only in the
 * marketing: a key frame that can be replayed, a rotation that could happen twice, or a newcomer handed
 * the room's whole past would each quietly undo the rest of the design.
 */
public final class RoomKeyGenerationTests {

    private RoomKeyGenerationTests() {
    }

    public static void register() {
        keyFrameRoundTrips();
        keyFrameRefusals();
        keyFrameCannotBeReplayedAsAnotherGeneration();
        keyFrameIsNotATypedMessage();
        stampFollowsMembership();
        onlyTheRotatorRotatesAfterADeparture();
        aJoinIsADistributionOfTheCurrentKeyOnly();
        generationsAreIndependent();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "key-peer");
    }

    private static GroupId room(String seed) {
        return GroupId.fromSeed(seed);
    }

    /** A 32-byte generation, distinct per seed, without needing any randomness in a test. */
    private static RoomKey generation(int epoch, int seed) {
        byte[] bytes = new byte[RoomKey.KEY_BYTES];
        Arrays.fill(bytes, (byte) (seed * 31 + epoch));
        return RoomKey.restore(epoch, bytes);
    }

    private static GroupChat threeMemberRoom(Identity a, Identity b, Identity c) {
        GroupChat chat = GroupChat.createPrivate(room("kitchen"), "Kitchen", a);
        chat = chat.withInvite(b);
        chat = chat.withJoin(b);
        return chat.withInvite(c).withJoin(c);
    }

    private static void keyFrameRoundTrips() {
        test("a key frame survives the wire with its room, generation and id", new Harness.CheckedRunnable() {
            public void run() {
                GroupId id = room("kitchen");
                RoomKey founding = generation(0, 1);
                RoomKey later = generation(7, 2);
                RoomKeyFrame[] frames = new RoomKeyFrame[] {
                        RoomKeyFrame.of(id, founding),
                        RoomKeyFrame.of(id, later)
                };
                for (RoomKeyFrame frame : frames) {
                    RoomKeyFrame decoded = RoomKeyFrame.decode(frame.encode());
                    assertEquals(frame, decoded);
                    assertEquals(frame.epoch(), decoded.epoch());
                    assertEquals(frame.keyId(), decoded.keyId());
                    assertEquals(id, decoded.room());
                    assertEquals(frame.key(), decoded.key());
                }
                assertEquals(founding.keyId(), RoomKeyFrame.of(id, founding).keyId());
            }
        });
    }

    private static void keyFrameRefusals() {
        test("a key frame that cannot be understood is refused, not repaired",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final GroupId id = room("kitchen");
                        final RoomKey key = generation(3, 4);
                        String good = RoomKeyFrame.of(id, key).encode();
                        final String body = good.substring(RoomKeyFrame.MARKER.length());

                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode("hello there");
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode("\u0001RK1|only|three|fields");
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode("\u0001RK1|" + id.value() + "|-1|"
                                        + key.keyId() + "|AAAA");
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode("\u0001RK1|" + id.value() + "|3|"
                                        + key.keyId() + "|not base64!!");
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                // Sixteen bytes is not a room key.
                                RoomKeyFrame.decode("\u0001RK1|" + id.value() + "|3|"
                                        + key.keyId() + "|AAAAAAAAAAAAAAAAAAAAAA");
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode("\u0001RK1|" + id.value() + "|3|NOTHEXATALL12345|"
                                        + body.substring(body.lastIndexOf('|') + 1));
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                // The id must be the one this key and epoch actually produce.
                                RoomKeyFrame.decode("\u0001RK1|" + id.value() + "|3|0000000000000000|"
                                        + body.substring(body.lastIndexOf('|') + 1));
                            }
                        });
                        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                RoomKeyFrame.decode(good + "tail");
                            }
                        });
                    }
                });
    }

    private static void keyFrameCannotBeReplayedAsAnotherGeneration() {
        test("a key handed over for one generation is refused at another", new Harness.CheckedRunnable() {
            public void run() {
                final GroupId id = room("kitchen");
                final RoomKey key = generation(3, 9);
                String encoded = RoomKeyFrame.of(id, key).encode();
                String bytes = encoded.substring(encoded.lastIndexOf('|') + 1);
                String claimedAtFour = "\u0001RK1|" + id.value() + "|4|" + key.keyId() + "|" + bytes;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        // The epoch is inside the key id, so moving it breaks the id instead of
                        // silently installing the same key as a newer generation.
                        RoomKeyFrame.decode(claimedAtFour);
                    }
                });
            }
        });
    }

    private static void keyFrameIsNotATypedMessage() {
        test("a key frame is never mistaken for something a person typed",
                new Harness.CheckedRunnable() {
                    public void run() {
                        assertTrue(RoomKeyFrame.looksLikeRoomKeyFrame(
                                RoomKeyFrame.of(room("kitchen"), generation(0, 1)).encode()));
                        assertFalse(RoomKeyFrame.looksLikeRoomKeyFrame("we should rotate the keys"));
                        assertFalse(RoomKeyFrame.looksLikeRoomKeyFrame(null));
                        assertTrue(RoomKeyFrame.of(room("kitchen"), generation(0, 1)).encode()
                                .length() <= RoomKeyFrame.MAX_FRAME_CHARS);
                    }
                });
    }

    private static void stampFollowsMembership() {
        test("the membership stamp moves when somebody leaves and not before",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("alice");
                        Identity b = who("bob");
                        Identity c = who("carol");
                        GroupId id = room("kitchen");
                        GroupChat chat = GroupChat.createPrivate(id, "Kitchen", a);
                        String alone = RoomKeyRotation.stamp(chat);

                        chat = chat.withInvite(b).withJoin(b);
                        String withBob = RoomKeyRotation.stamp(chat);
                        assertFalse(alone.equals(withBob));

                        GroupChat rebuilt = GroupChat.createPrivate(id, "Kitchen", a);
                        rebuilt = rebuilt.withInvite(b).withJoin(b);
                        assertEquals(withBob, RoomKeyRotation.stamp(rebuilt));

                        GroupChat withCarol = chat.withInvite(c).withJoin(c);
                        assertFalse(withBob.equals(RoomKeyRotation.stamp(withCarol)));

                        GroupChat afterLeave = withCarol.withLeave(c);
                        assertFalse(RoomKeyRotation.stamp(withCarol)
                                .equals(RoomKeyRotation.stamp(afterLeave)));
                        assertEquals(withBob, RoomKeyRotation.stamp(afterLeave));
                    }
                });
    }

    private static void onlyTheRotatorRotatesAfterADeparture() {
        test("only the lowest member rotates, and only once the membership has moved",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("alice");
                        Identity b = who("bob");
                        Identity c = who("carol");
                        GroupChat room = threeMemberRoom(a, b, c);
                        String stamp = RoomKeyRotation.stamp(room);
                        RoomKeyRing ring = RoomKeyRing.founding(new byte[] {1, 2, 3, 4, 5, 6, 7, 8});

                        Identity rotator = RoomKeyRing.rotatorOf(room);
                        assertTrue(rotator != null);

                        // Nobody rotates a room that has not moved, rotator included.
                        for (Identity member : room.joined()) {
                            assertFalse(RoomKeyRotation.shouldRotateOnDeparture(room, member, ring,
                                    stamp));
                        }

                        // An unchanged room, seen by the rotator, is not a reason to rotate.
                        assertFalse(RoomKeyRotation.shouldRotateOnDeparture(room, rotator, ring, stamp));

                        // A phone holding no key never invents one, even if it is the rotator.
                        assertFalse(RoomKeyRotation.shouldRotateOnDeparture(room, rotator, null, stamp));

                        // A member who is not the rotator leaves: the same rotator still rotates.
                        Identity ordinary = null;
                        for (Identity member : room.joined()) {
                            if (!member.equals(rotator)) {
                                ordinary = member;
                            }
                        }
                        assertTrue(ordinary != null);
                        GroupChat afterOrdinary = room.withLeave(ordinary);
                        assertTrue(RoomKeyRotation.shouldRotateOnDeparture(afterOrdinary, rotator, ring,
                                stamp));

                        // Somebody left: the remaining member with the lowest hash rotates.
                        Identity leaver = rotator;
                        GroupChat afterLeave = room.withLeave(leaver);
                        Identity next = RoomKeyRing.rotatorOf(afterLeave);
                        assertTrue(next != null);
                        assertTrue(RoomKeyRotation.shouldRotateOnDeparture(afterLeave, next, ring,
                                stamp));
                        for (Identity member : afterLeave.joined()) {
                            if (!member.equals(next)) {
                                assertFalse(RoomKeyRotation.shouldRotateOnDeparture(afterLeave, member,
                                        ring, stamp));
                            }
                        }

                        // A phone that was removed cannot rotate anything, whatever its hash.
                        Identity removed = RoomKeyRing.rotatorOf(room);
                        assertFalse(RoomKeyRotation.shouldRotateOnDeparture(afterLeave, removed, ring,
                                stamp));
                    }
                });
    }

    private static void aJoinIsADistributionOfTheCurrentKeyOnly() {
        test("a newcomer is handed the current generation and none of the past",
                new Harness.CheckedRunnable() {
                    public void run() {
                        byte[] material = new byte[] {9, 8, 7, 6, 5, 4, 3, 2, 1};
                        RoomKeyRing ring = RoomKeyRing.founding(material);
                        ring = ring.accept(generation(1, 5));
                        ring = ring.accept(generation(2, 6));

                        List<RoomKey> forNewcomer = RoomKeyRotation.forNewcomer(ring);
                        assertEquals(Integer.valueOf(1), Integer.valueOf(forNewcomer.size()));
                        assertEquals(ring.current(), forNewcomer.get(0));
                        assertEquals(Integer.valueOf(2), Integer.valueOf(forNewcomer.get(0).epoch()));
                        assertTrue(forNewcomer.get(0).equals(generation(2, 6)));

                        assertEquals(Integer.valueOf(0), Integer.valueOf(
                                RoomKeyRotation.forNewcomer(null).size()));

                        // What the newcomer is handed is exactly what a key frame would carry.
                        RoomKeyFrame frame = RoomKeyFrame.of(room("kitchen"), forNewcomer.get(0));
                        assertEquals(forNewcomer.get(0), RoomKeyFrame.decode(frame.encode()).key());
                    }
                });
    }

    private static void generationsAreIndependent() {
        test("a received generation is adopted only when it is newer, and history stays readable",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing ring = RoomKeyRing.founding(new byte[] {4, 4, 4, 4});
                        RoomKey second = generation(1, 11);
                        RoomKey third = generation(2, 12);

                        assertTrue(RoomKeyRotation.isNextGeneration(ring, second));
                        assertTrue(RoomKeyRotation.isNextGeneration(null, generation(0, 1)));
                        assertFalse(RoomKeyRotation.isNextGeneration(null, second));

                        ring = ring.accept(second);
                        assertTrue(RoomKeyRotation.isNextGeneration(ring, third));
                        assertFalse(RoomKeyRotation.isNextGeneration(ring, second));
                        assertFalse(RoomKeyRotation.isNextGeneration(ring, ring.current()));

                        // Rotating forward keeps every generation the phone already had.
                        ring = ring.accept(third);
                        assertEquals(Integer.valueOf(3), Integer.valueOf(ring.size()));
                        assertEquals(Integer.valueOf(2), Integer.valueOf(ring.currentEpoch()));
                        assertTrue(ring.canOpen(0));
                        assertTrue(ring.canOpen(1));
                        assertTrue(ring.canOpen(2));
                        assertFalse(ring.canOpen(3));
                        assertFalse(ring.current().equals(second));
                    }
                });
    }
}
