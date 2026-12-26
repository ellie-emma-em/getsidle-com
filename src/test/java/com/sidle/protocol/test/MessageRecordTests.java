package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertSame;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.MessageRecord;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * A stored line, and the delivery evidence hanging off it.
 *
 * <p>The evidence is the part worth testing. A room message leaves as one sealed copy per member, so
 * "delivered" is not one bit but a count of confirmations, and the whole point of the type is that the
 * count only ever goes up: a receipt for a copy this line does not own must change nothing, a second
 * receipt for the same copy must not move the clock, and the line must only be called delivered once
 * the last member has answered. Those three rules are what keeps the receipt ledger in the core honest,
 * and they are all stated here as tests rather than as intentions.
 */
public final class MessageRecordTests {

    private MessageRecordTests() {
    }

    public static void register() {
        directionAndRoomDecideWhatALineIs();
        anAbsentAudienceAndAbsentPartsBecomeEmptyAndStayUneditable();
        oneReceiptMarksTheMemberAndLeavesTheRestWaiting();
        theLastReceiptMarksTheLineDelivered();
        aReceiptForSomebodyElsesCopyChangesNothing();
        aSecondReceiptForTheSameCopyDoesNotMoveTheClock();
        aLineWithoutPartsIsAlreadyComplete();
        aPartCountsOnlyWithAPositiveInstant();
        theSameLineInAnotherStateKeepsItsEvidence();
        partForFindsTheCopyWithTheMatchingWireId();
    }

    private static void directionAndRoomDecideWhatALineIs() {
        test("direction and room id decide what a line is", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord incoming = new MessageRecord("id", "peer", MessageRecord.DIRECTION_IN,
                        "hi", 10L, MessageRecord.STATE_RECEIVED);
                assertTrue(incoming.incoming(), "IN is incoming");
                assertFalse(incoming.system(), "IN is not a marker");
                assertFalse(incoming.inRoom(), "a direct line has no room");

                MessageRecord marker = new MessageRecord("id2", "", MessageRecord.DIRECTION_SYS,
                        "peer came into range", 11L, MessageRecord.STATE_RECEIVED, "room-1",
                        Collections.<String>emptyList(), Collections.<MessageRecord.Part>emptyList());
                assertTrue(marker.system(), "SYS is a marker this phone wrote");
                assertFalse(marker.incoming(), "a marker is not something somebody said");
                assertTrue(marker.inRoom(), "the marker belongs to the room it describes");
                assertEquals("room-1", marker.roomId());
            }
        });
    }

    private static void anAbsentAudienceAndAbsentPartsBecomeEmptyAndStayUneditable() {
        test("a null audience or part list becomes empty, and neither can be edited through the accessor", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = new MessageRecord("id", "peer", MessageRecord.DIRECTION_OUT,
                        "hi", 10L, MessageRecord.STATE_QUEUED, "room-9", null, null);
                assertTrue(line.audience().isEmpty());
                assertTrue(line.parts().isEmpty());
                assertThrows(UnsupportedOperationException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        line.audience().add("somebody");
                    }
                });

                List<String> audience = new ArrayList<String>(Arrays.asList("a", "b"));
                MessageRecord copied = new MessageRecord("id", "peer", MessageRecord.DIRECTION_OUT,
                        "hi", 10L, MessageRecord.STATE_QUEUED, "room-9", audience,
                        Collections.<MessageRecord.Part>emptyList());
                audience.add("c");
                assertEquals(Integer.valueOf(2), Integer.valueOf(copied.audience().size()),
                        "the line kept the audience it was built with");
            }
        });
    }

    private static void oneReceiptMarksTheMemberAndLeavesTheRestWaiting() {
        test("one receipt marks that member received and leaves the others waiting", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = roomLine();
                MessageRecord next = line.withReceipt("wire-a", 500L);
                assertEquals(Integer.valueOf(1), Integer.valueOf(next.receivers().size()));
                assertEquals("alpha", next.receivers().get(0));
                assertEquals(Integer.valueOf(1), Integer.valueOf(next.awaiting().size()));
                assertEquals("beta", next.awaiting().get(0));
                assertFalse(next.complete(), "one member is still to answer");
                assertEquals(MessageRecord.STATE_QUEUED, next.state(),
                        "a partly confirmed line is not delivered");
                assertEquals(Long.valueOf(500L),
                        Long.valueOf(next.partFor("wire-a").receivedAtMillis()));
            }
        });
    }

    private static void theLastReceiptMarksTheLineDelivered() {
        test("the last receipt marks the line delivered", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord done = roomLine().withReceipt("wire-a", 500L).withReceipt("wire-b", 600L);
                assertTrue(done.complete(), "everybody answered");
                assertEquals(MessageRecord.STATE_DELIVERED, done.state());
                assertTrue(done.awaiting().isEmpty());
                assertEquals(Integer.valueOf(2), Integer.valueOf(done.receivers().size()));
            }
        });
    }

    private static void aReceiptForSomebodyElsesCopyChangesNothing() {
        test("a receipt for a copy this line does not own changes nothing", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = roomLine();
                assertSame(line, line.withReceipt("wire-z", 500L),
                        "an unknown wire id leaves the very same line");
            }
        });
    }

    private static void aSecondReceiptForTheSameCopyDoesNotMoveTheClock() {
        test("a second receipt for the same copy does not move the clock", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord once = roomLine().withReceipt("wire-a", 500L);
                MessageRecord twice = once.withReceipt("wire-a", 9_000L);
                assertSame(once, twice, "the first confirmation is the evidence; a later one adds nothing");
                assertEquals(Long.valueOf(500L),
                        Long.valueOf(twice.partFor("wire-a").receivedAtMillis()));
            }
        });
    }

    private static void aLineWithoutPartsIsAlreadyComplete() {
        test("a direct line, which has no sealed copies, counts as complete", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord direct = new MessageRecord("id", "peer", MessageRecord.DIRECTION_OUT,
                        "hi", 10L, MessageRecord.STATE_QUEUED);
                assertTrue(direct.complete(), "one envelope, nothing to collect");
                assertSame(direct, direct.withReceipt("anything", 5L),
                        "a direct line has no copies to confirm");
            }
        });
    }

    private static void aPartCountsOnlyWithAPositiveInstant() {
        test("a copy counts as received only once its instant is positive", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord.Part waiting = new MessageRecord.Part("wire-a", "alpha", 0L);
                assertFalse(waiting.received(), "zero means nobody has confirmed yet");
                assertTrue(waiting.received(1L).received(), "any instant after zero is a confirmation");
                assertEquals("wire-a", waiting.received(1L).wireId());
                assertEquals("alpha", waiting.received(1L).memberId());
            }
        });
    }

    private static void theSameLineInAnotherStateKeepsItsEvidence() {
        test("the same line in another state keeps its text, its audience and its evidence", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord next = roomLine().withReceipt("wire-a", 500L)
                        .withState(MessageRecord.STATE_DELIVERED);
                assertEquals(MessageRecord.STATE_DELIVERED, next.state());
                assertEquals("hello room", next.text());
                assertEquals(Integer.valueOf(2), Integer.valueOf(next.audience().size()));
                assertEquals(Integer.valueOf(2), Integer.valueOf(next.parts().size()));
                assertEquals(Long.valueOf(500L),
                        Long.valueOf(next.partFor("wire-a").receivedAtMillis()),
                        "a state change is not evidence leaving");
            }
        });
    }

    private static void partForFindsTheCopyWithTheMatchingWireId() {
        test("partFor finds the copy by wire id, and returns nothing for a stranger", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = roomLine();
                assertEquals("alpha", line.partFor("wire-a").memberId());
                assertEquals("beta", line.partFor("wire-b").memberId());
                assertNull(line.partFor("wire-c"));
            }
        });
    }

    /** A room line this phone sent, already sealed once per member. */
    private static MessageRecord roomLine() {
        List<MessageRecord.Part> parts = new ArrayList<MessageRecord.Part>();
        parts.add(new MessageRecord.Part("wire-a", "alpha", 0L));
        parts.add(new MessageRecord.Part("wire-b", "beta", 0L));
        return new MessageRecord("line-1", "", MessageRecord.DIRECTION_OUT, "hello room", 100L,
                MessageRecord.STATE_QUEUED, "room-1", Arrays.asList("alpha", "beta"), parts);
    }
}
