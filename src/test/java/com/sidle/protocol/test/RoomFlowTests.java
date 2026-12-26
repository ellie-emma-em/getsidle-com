package com.sidle.protocol.test;

import com.sidle.protocol.core.DeliveryLedger;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.Presence;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomMessage;
import com.sidle.protocol.core.VisibilityRules;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** The open room: its wire message, its audience, its presence markers, and receipt restore. */
public final class RoomFlowTests {
    private static final long T0 = 1_700_000_000_000L;

    private RoomFlowTests() {
    }

    public static void register() {
        roomMessageTests();
        openRoomTests();
        markerTests();
        receiptRestoreTests();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "test-peer");
    }

    private static void roomMessageTests() {
        Harness.test("a room message survives encoding with its room, audience and body",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId room = GroupId.fromSeed("open");
                        RoomMessage message = RoomMessage.of(room,
                                Arrays.asList(who("b"), who("a")), "  meet at the gate  ");
                        RoomMessage decoded = RoomMessage.decode(message.encode());
                        Harness.assertEquals(message, decoded);
                        Harness.assertEquals(room, decoded.room());
                        Harness.assertEquals("meet at the gate", decoded.body());
                        Harness.assertEquals(2, decoded.audience().size());
                        Harness.assertTrue(decoded.isFor(who("a")));
                        Harness.assertFalse(decoded.isFor(who("z")));
                    }
                });
        Harness.test("the audience is deduplicated and ordered, so both sides encode the same bytes",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId room = GroupId.fromSeed("open");
                        String first = RoomMessage.of(room, Arrays.asList(who("a"), who("b"), who("a")),
                                "hi").encode();
                        String second = RoomMessage.of(room, Arrays.asList(who("b"), who("a")),
                                "hi").encode();
                        Harness.assertEquals(first, second);
                    }
                });
        Harness.test("an ordinary message is never mistaken for a room message, and vice versa",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertFalse(RoomMessage.looksLikeRoomMessage("RM1|room|a|hi"));
                        Harness.assertFalse(RoomMessage.looksLikeRoomMessage("hello"));
                        RoomMessage message = RoomMessage.of(GroupId.fromSeed("r"),
                                Collections.singletonList(who("a")), "hi");
                        Harness.assertTrue(RoomMessage.looksLikeRoomMessage(message.encode()));
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomMessage.decode("just text");
                            }
                        });
                    }
                });
        Harness.test("a body keeps everything after the audience, separators included",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId room = GroupId.fromSeed("r");
                        String body = "a|b,c|d \u00e9 \n still one message";
                        RoomMessage decoded = RoomMessage.decode(
                                RoomMessage.of(room, Collections.singletonList(who("a")), body)
                                        .encode());
                        Harness.assertEquals(body, decoded.body());
                    }
                });
        Harness.test("a malformed or oversized room message is refused",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final GroupId room = GroupId.fromSeed("r");
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomMessage.of(room, Collections.<Identity>emptyList(), "   ");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomMessage.decode(RoomMessage.MARKER + "nothex|" + "|hi");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomMessage.decode(RoomMessage.MARKER + room.value()
                                        + "|zz|hi");
                            }
                        });
                    }
                });
    }

    private static void openRoomTests() {
        Harness.test("the open room is the same room on every phone and nobody creates it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertEquals(OpenRoom.id(), OpenRoom.id());
                        Harness.assertEquals(32, OpenRoom.id().value().length());
                        Harness.assertEquals(GroupChat.BROADCAST_NAME, OpenRoom.title());
                        GroupChat room = OpenRoom.asRoom(who("me"));
                        Harness.assertTrue(room.isOpen());
                        Harness.assertEquals(OpenRoom.id(), room.id());
                        Harness.assertTrue(room.isMember(who("me")));
                    }
                });
        Harness.test("whoever is reachable is in the open room, and nobody else",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity near = who("near");
                        Identity gone = who("gone");
                        RangeWatch watch = RangeWatch.empty()
                                .withContact(near, T0)
                                .withContact(gone, T0 - 600_000L);
                        List<Identity> audience =
                                OpenRoom.audience(watch, VisibilityRules.none(), me, T0);
                        Harness.assertEquals(Collections.singletonList(near), audience);
                        Harness.assertEquals(2, OpenRoom.peopleInRange(watch,
                                VisibilityRules.none(), me, T0));
                    }
                });
        Harness.test("a blocked identity is out of the open room even while in range",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity noisy = who("noisy");
                        RangeWatch watch = RangeWatch.empty().withContact(noisy, T0);
                        Harness.assertTrue(OpenRoom.audience(watch,
                                VisibilityRules.none().withBlocked(noisy), me, T0).isEmpty());
                        Harness.assertEquals(1, OpenRoom.peopleInRange(watch,
                                VisibilityRules.none().withBlocked(noisy), me, T0));
                    }
                });
        Harness.test("the count a screen shows is other phones, not this one",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity near = who("near");
                        Identity gone = who("gone");
                        RangeWatch watch = RangeWatch.empty()
                                .withContact(near, T0)
                                .withContact(gone, T0 - 600_000L);
                        // An empty street says zero, because "1 in range" on an empty street reads as
                        // somebody nearby when it only means this phone is here.
                        Harness.assertEquals(0, OpenRoom.othersInRange(RangeWatch.empty(),
                                VisibilityRules.none(), me, T0));
                        Harness.assertEquals(1, OpenRoom.othersInRange(watch,
                                VisibilityRules.none(), me, T0));
                        // Blocking the one fresh peer leaves only the stale one, so nobody is heard.
                        Harness.assertEquals(0, OpenRoom.othersInRange(watch,
                                VisibilityRules.none().withBlocked(near), me, T0));
                        // The inclusive count still exists for the places that mean everybody here.
                        Harness.assertEquals(2, OpenRoom.peopleInRange(watch,
                                VisibilityRules.none(), me, T0));
                        Harness.assertEquals(OpenRoom.peopleInRange(watch,
                                VisibilityRules.none(), me, T0),
                                OpenRoom.othersInRange(watch, VisibilityRules.none(), me, T0) + 1);
                    }
                });
        Harness.test("this phone is never its own audience",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        RangeWatch watch = RangeWatch.empty().withContact(me, T0);
                        Harness.assertTrue(
                                OpenRoom.audience(watch, VisibilityRules.none(), me, T0).isEmpty());
                    }
                });
    }

    private static void markerTests() {
        Harness.test("a first contact is a came-into-range line stamped with that contact",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch before = RangeWatch.empty();
                        RangeWatch after = before.withContact(peer, T0);
                        List<OpenRoom.Note> notes = OpenRoom.notes(before, T0 - 1_000L, after, T0);
                        Harness.assertEquals(1, notes.size());
                        OpenRoom.Note note = notes.get(0);
                        Harness.assertEquals(OpenRoom.Change.CAME_INTO_RANGE, note.change());
                        Harness.assertEquals(T0, note.atMillis());
                        Harness.assertEquals("peer " + peer.identityHash().substring(0, 8)
                                + " came into range", note.text());
                    }
                });
        Harness.test("silence past the rule writes a left-range line at the instant it became true",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty().withContact(peer, T0);
                        List<OpenRoom.Note> notes = OpenRoom.notes(watch, T0, watch,
                                T0 + RangeWatch.OUT_OF_RANGE_AFTER_MS);
                        Harness.assertEquals(1, notes.size());
                        Harness.assertEquals(OpenRoom.Change.LEFT_RANGE, notes.get(0).change());
                        Harness.assertEquals(T0 + RangeWatch.OUT_OF_RANGE_AFTER_MS,
                                notes.get(0).atMillis());
                        Harness.assertTrue(notes.get(0).text().endsWith("left range"));
                    }
                });
        Harness.test("the same snapshot twice writes nothing, so markers do not repeat",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty().withContact(peer, T0);
                        Harness.assertTrue(OpenRoom.notes(watch, T0, watch, T0 + 1_000L).isEmpty());
                    }
                });
        Harness.test("coming back is a back-in-range line, not a second first contact",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch silent = RangeWatch.empty().withContact(peer, T0);
                        RangeWatch back = silent.withContact(peer, T0 + 400_000L);
                        List<OpenRoom.Note> notes =
                                OpenRoom.notes(silent, T0 + 400_000L, back, T0 + 400_000L);
                        Harness.assertEquals(1, notes.size());
                        Harness.assertEquals(OpenRoom.Change.BACK_IN_RANGE, notes.get(0).change());
                        Harness.assertTrue(notes.get(0).text().endsWith("is back in range"));
                    }
                });
        Harness.test("a member already out of range produces no second left-range line",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty().withContact(peer, T0);
                        Harness.assertTrue(OpenRoom.notes(watch, T0 + 400_000L, watch,
                                T0 + 900_000L).isEmpty());
                    }
                });
        Harness.test("markers cover every member, not only the most recent one",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("a");
                        Identity b = who("b");
                        RangeWatch before = RangeWatch.empty();
                        RangeWatch after = before.withContact(a, T0).withContact(b, T0 + 1L);
                        Harness.assertEquals(2,
                                OpenRoom.notes(before, T0, after, T0 + 1L).size());
                    }
                });
    }

    private static void receiptRestoreTests() {
        Harness.test("a ledger rebuilt from stored facts reports the same count as the live one",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("a");
                        Identity b = who("b");
                        Identity c = who("c");
                        DeliveryLedger live = DeliveryLedger.empty()
                                .track("m1", Arrays.asList(a, b, c))
                                .withReceipt("m1", a, T0)
                                .withReceipt("m1", c, T0 + 5L);
                        DeliveryLedger restored = DeliveryLedger.restored("m1",
                                Arrays.asList(a, b, c), Arrays.asList(a, c));
                        Harness.assertEquals(live.counter("m1"), restored.counter("m1"));
                        Harness.assertEquals(live.receivers("m1"), restored.receivers("m1"));
                        Harness.assertEquals(live.awaiting("m1"), restored.awaiting("m1"));
                        Harness.assertEquals("2 of 3", restored.counter("m1"));
                    }
                });
        Harness.test("a restored receipt for somebody outside the audience is still ignored",
                new Harness.CheckedRunnable() {
                    public void run() {
                        DeliveryLedger restored = DeliveryLedger.restored("m1",
                                Collections.singletonList(who("a")),
                                Collections.singletonList(who("stranger")));
                        Harness.assertEquals(0, restored.receivedCount("m1"));
                        Harness.assertFalse(restored.isFullyReceived("m1"));
                    }
                });
        Harness.test("a message with no audience is complete the moment it is restored",
                new Harness.CheckedRunnable() {
                    public void run() {
                        DeliveryLedger restored = DeliveryLedger.restored("m1",
                                Collections.<Identity>emptyList(), null);
                        Harness.assertEquals("0 of 0", restored.counter("m1"));
                        Harness.assertTrue(restored.isFullyReceived("m1"));
                    }
                });
        Harness.test("presence snapshots expose their members so a room can be rebuilt",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("a");
                        RangeWatch watch = RangeWatch.empty().withContact(a, T0);
                        Harness.assertEquals(Collections.singletonList(a), watch.members());
                        Harness.assertEquals(Presence.NEVER_SEEN,
                                RangeWatch.empty().presenceOf(a, T0).sinceMillis());
                    }
                });
    }

    private static void expectIllegalArgument(Runnable body) {
        try {
            body.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }
}
