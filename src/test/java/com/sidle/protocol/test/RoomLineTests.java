package com.sidle.protocol.test;

import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomLine;

/**
 * The room line: one body, one author, one signature, and a hop count any carrier may change.
 */
public final class RoomLineTests {
    private static final long T0 = 1_700_000_000_000L;
    private static final String AUTHOR =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    private static final String MESSAGE_ID = "fedcba9876543210fedcba9876543210";
    private static final String SIGNATURE = "MEUCIQD-signature-_bytes";

    private RoomLineTests() {
    }

    public static void register() {
        roundTrip();
        bodySurvivesSeparators();
        hopCountIsOutsideTheSignature();
        malformedLinesAreRefused();
        anOrdinaryMessageIsNotALine();
    }

    private static RoomLine line(String body) {
        return RoomLine.draft(GroupId.fromSeed("gate"), MESSAGE_ID, AUTHOR, T0, body)
                .withSignature(SIGNATURE);
    }

    private static void roundTrip() {
        Harness.test("a room line survives encoding with its room, author, instant and body",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomLine sent = line("  meet at the gate  ");
                        RoomLine decoded = RoomLine.decode(sent.encode());
                        Harness.assertEquals(sent, decoded);
                        Harness.assertEquals(GroupId.fromSeed("gate"), decoded.room());
                        Harness.assertEquals(AUTHOR, decoded.author());
                        Harness.assertEquals(MESSAGE_ID, decoded.messageId());
                        Harness.assertEquals(T0, decoded.createdMillis());
                        Harness.assertEquals("meet at the gate", decoded.body());
                        Harness.assertEquals(SIGNATURE, decoded.signature());
                        Harness.assertEquals(RoomLine.START_TTL, decoded.ttl());
                        Harness.assertTrue(decoded.signed());
                    }
                });
    }

    private static void bodySurvivesSeparators() {
        Harness.test("a body keeps separators, newlines and accents, because it travels as base64",
                new Harness.CheckedRunnable() {
                    public void run() {
                        String body = "a|b,c|d \u00e9 \n 7\u00011 still one message";
                        Harness.assertEquals(body.trim(),
                                RoomLine.decode(line(body).encode()).body());
                    }
                });
    }

    private static void hopCountIsOutsideTheSignature() {
        Harness.test("a relay changes the hop count without touching what the author signed",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomLine held = line("hello");
                        RoomLine passed = held.withTtl(FloodPolicy.nextTtl(held.ttl()));
                        Harness.assertEquals(held.signedPayload(), passed.signedPayload());
                        Harness.assertEquals(held.signature(), passed.signature());
                        Harness.assertEquals(held.ttl() - 1, passed.ttl());
                        Harness.assertEquals(held.messageId(), passed.messageId());
                        Harness.assertFalse(held.encode().equals(passed.encode()));
                        Harness.assertEquals(passed,
                                RoomLine.decode(passed.encode()));
                    }
                });
    }

    private static void malformedLinesAreRefused() {
        Harness.test("a malformed room line is refused rather than half read",
                new Harness.CheckedRunnable() {
                    public void run() {
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.draft(GroupId.fromSeed("r"), MESSAGE_ID, AUTHOR, T0, "  ");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.draft(GroupId.fromSeed("r"), "nothex", AUTHOR, T0, "hi");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.draft(GroupId.fromSeed("r"), MESSAGE_ID, "abc", T0, "hi");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.decode(RoomLine.MARKER + "9|" + GroupId.fromSeed("r").value()
                                        + "|" + MESSAGE_ID + "|" + AUTHOR + "|" + T0 + "|"
                                        + SIGNATURE + "|aGk");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.decode(RoomLine.MARKER + "3|" + GroupId.fromSeed("r").value()
                                        + "|" + MESSAGE_ID + "|" + AUTHOR + "|" + T0 + "||aGk");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomLine.decode("just text");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                line("x").withTtl(FloodPolicy.MAX_HOPS + 1);
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                line("x").withSignature("not a signature!");
                            }
                        });
                    }
                });
    }

    private static void anOrdinaryMessageIsNotALine() {
        Harness.test("an ordinary message is never mistaken for a room line",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertFalse(RoomLine.looksLikeRoomLine("RB1|3|room|hi"));
                        Harness.assertFalse(RoomLine.looksLikeRoomLine("hello"));
                        Harness.assertFalse(RoomLine.looksLikeRoomLine(null));
                        Harness.assertTrue(RoomLine.looksLikeRoomLine(line("hi").encode()));
                    }
                });
    }

    private static void expectIllegalArgument(final Runnable body) {
        try {
            body.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("expected IllegalArgumentException");
    }
}
