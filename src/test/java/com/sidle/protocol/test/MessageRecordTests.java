package com.sidle.protocol.test;

import com.sidle.protocol.core.MessageRecord;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertTrue;

/**
 * The immutable local transcript record.
 *
 * <p>A direct message travels in one sealed envelope. A room line travels once as a signed, unencrypted
 * broadcast; it is not copied or sealed separately for each member. There are no delivery or read receipts:
 * a reply is the only acknowledgement, and each phone stores accepted messages independently. So a record
 * only holds what this phone shows — never a per-recipient state.
 */
public final class MessageRecordTests {

    private MessageRecordTests() {
    }

    public static void register() {
        directionAndRoomDecideWhatALineIs();
        aMissingRoomIdMeansADirectLine();
        aRecordIsWhatItClaimsToBe();
    }

    private static void directionAndRoomDecideWhatALineIs() {
        Harness.test("direction and room id decide what a line is", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord incoming = new MessageRecord("id", "peer", MessageRecord.DIRECTION_IN,
                        "hi", 10L);
                assertTrue(incoming.incoming(), "IN is incoming");
                assertFalse(incoming.system(), "IN is not a marker");
                assertFalse(incoming.inRoom(), "a direct line has no room");

                MessageRecord marker = new MessageRecord("id2", "", MessageRecord.DIRECTION_SYS,
                        "peer came into range", 11L, "room-1");
                assertTrue(marker.system(), "SYS is a marker this phone wrote");
                assertFalse(marker.incoming(), "a marker is not someone said");
                assertTrue(marker.inRoom(), "the marker belongs to the room it describes");
                assertEquals("room-1", marker.roomId());
            }
        });
    }

    private static void aMissingRoomIdMeansADirectLine() {
        Harness.test("a null room id becomes the empty direct-line marker", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = new MessageRecord("id", "peer", MessageRecord.DIRECTION_OUT,
                        "hi", 10L, null);
                assertEquals("", line.roomId());
                assertFalse(line.inRoom());
            }
        });
    }

    private static void aRecordIsWhatItClaimsToBe() {
        Harness.test("a record carries every field it holds and nothing else", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord line = new MessageRecord("line-1", "author", MessageRecord.DIRECTION_OUT,
                        "hello room", 100L, "room-1");
                assertEquals("line-1", line.id());
                assertEquals("author", line.peerId());
                assertEquals(MessageRecord.DIRECTION_OUT, line.direction());
                assertEquals("hello room", line.text());
                assertEquals(Long.valueOf(100L), Long.valueOf(line.createdAtMillis()));
                assertEquals("room-1", line.roomId());
                assertFalse(line.incoming());
                assertFalse(line.system());
                assertTrue(line.inRoom());
            }
        });
    }

}
