package com.sidle.protocol.test;

import com.sidle.protocol.core.MessageRecord;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNotSame;
import static com.sidle.protocol.test.Harness.assertSame;
import static com.sidle.protocol.test.Harness.assertTrue;

/** The immutable local transcript record and its single delivery-state transition. */
public final class MessageRecordTests {

    private MessageRecordTests() {
    }

    public static void register() {
        directionAndRoomDecideWhatALineIs();
        aMissingRoomIdMeansADirectLine();
        anUnchangedStateKeepsTheSameValue();
        aStateChangePreservesEveryOtherField();
    }

    private static void directionAndRoomDecideWhatALineIs() {
        Harness.test("direction and room id decide what a line is", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord incoming = new MessageRecord("id", "peer", MessageRecord.DIRECTION_IN,
                        "hi", 10L, MessageRecord.STATE_RECEIVED);
                assertTrue(incoming.incoming(), "IN is incoming");
                assertFalse(incoming.system(), "IN is not a marker");
                assertFalse(incoming.inRoom(), "a direct line has no room");

                MessageRecord marker = new MessageRecord("id2", "", MessageRecord.DIRECTION_SYS,
                        "peer came into range", 11L, MessageRecord.STATE_RECEIVED, "room-1");
                assertTrue(marker.system(), "SYS is a marker this phone wrote");
                assertFalse(marker.incoming(), "a marker is not something somebody said");
                assertTrue(marker.inRoom(), "the marker belongs to the room it describes");
                assertEquals("room-1", marker.roomId());
            }
        });
    }

    private static void aMissingRoomIdMeansADirectLine() {
        Harness.test("a null room id becomes the empty direct-line marker", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = new MessageRecord("id", "peer", MessageRecord.DIRECTION_OUT,
                        "hi", 10L, MessageRecord.STATE_QUEUED, null);
                assertEquals("", line.roomId());
                assertFalse(line.inRoom());
            }
        });
    }

    private static void anUnchangedStateKeepsTheSameValue() {
        Harness.test("writing the same state changes nothing", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = roomLine();
                assertSame(line, line.withState(MessageRecord.STATE_QUEUED));
            }
        });
    }

    private static void aStateChangePreservesEveryOtherField() {
        Harness.test("a state change preserves the line and its conversation", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = roomLine();
                MessageRecord delivered = line.withState(MessageRecord.STATE_DELIVERED);
                assertNotSame(line, delivered);
                assertEquals(MessageRecord.STATE_DELIVERED, delivered.state());
                assertEquals(line.id(), delivered.id());
                assertEquals(line.peerId(), delivered.peerId());
                assertEquals(line.direction(), delivered.direction());
                assertEquals(line.text(), delivered.text());
                assertEquals(Long.valueOf(line.createdAtMillis()),
                        Long.valueOf(delivered.createdAtMillis()));
                assertEquals(line.roomId(), delivered.roomId());
            }
        });
    }

    private static MessageRecord roomLine() {
        return new MessageRecord("line-1", "author", MessageRecord.DIRECTION_OUT, "hello room",
                100L, MessageRecord.STATE_QUEUED, "room-1");
    }
}
