package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.RoomRecord;

import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * A stored conversation comes back as the same kind of conversation it was.
 *
 * <p>The bug this pins: the kind of a room used to be inferred from how many people were in it, so
 * "three or more" meant "a channel" and "two" meant "a private chat". Once the kind decides whether the
 * words are sealed, losing it in storage would silently turn a channel into something the app calls
 * private — a seal the sender never asked for, on a room anybody can join. The kind is written down, read
 * back, and never guessed from a count.
 *
 * <p>Old blobs are the exception, and they get the honest reading: a blob with no kind at all that holds
 * three or more joined people can only have come from the count-based version, and it is restored as a
 * room. A blob with two people keeps the private chat it says it is.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class RoomKindStorageTest {

    private static final String ROOM = "0123456789abcdef0123456789abcdef";

    private static JSONObject blob(String kindJson, int joined) throws Exception {
        StringBuilder members = new StringBuilder("[");
        for (int i = 0; i < joined; i++) {
            if (i > 0) {
                members.append(',');
            }
            members.append("{\"id\":\"").append(String.format("%064x", i + 1))
                    .append("\",\"state\":\"JOINED\"}");
        }
        members.append(']');
        JSONObject item = new JSONObject();
        item.put("id", ROOM);
        item.put("name", "Testroom");
        item.put("at", 1000L);
        item.put("named", 1000L);
        item.put("by", "");
        item.put("members", new org.json.JSONArray(members.toString()));
        if (kindJson != null) {
            item.put("kind", kindJson);
        }
        return item;
    }

    @Test
    public void aRoomComesBackAsARoomWhateverItsSize() throws Exception {
        RoomRecord three = LocalStore.restoreRoom(blob("ROOM", 3));
        assertEquals(GroupChat.Kind.ROOM, three.chat().kind());
        assertTrue(three.chat().isRoom());
        assertFalse("a room is never sealed", three.chat().isDirect());

        RoomRecord two = LocalStore.restoreRoom(blob("ROOM", 2));
        assertEquals(GroupChat.Kind.ROOM, two.chat().kind());
        assertFalse("a room of two is a room, not a private chat", two.chat().isDirect());

        RoomRecord one = LocalStore.restoreRoom(blob("ROOM", 1));
        assertFalse("an empty room is still a room", one.chat().isDirect());
    }

    @Test
    public void aPrivateChatComesBackSealed() throws Exception {
        RoomRecord chat = LocalStore.restoreRoom(blob("PRIVATE", 2));
        assertEquals(GroupChat.Kind.PRIVATE, chat.chat().kind());
        assertTrue(chat.chat().isDirect());
        assertFalse(chat.chat().isRoom());
    }

    @Test
    public void aBlobWithNoKindIsReadAsWhatItCanOnlyHaveBeen() throws Exception {
        RoomRecord old = LocalStore.restoreRoom(blob(null, 4));
        assertEquals("three or more joined people can only have been a channel",
                GroupChat.Kind.ROOM, old.chat().kind());
        assertFalse(old.chat().isDirect());

        RoomRecord pair = LocalStore.restoreRoom(blob(null, 2));
        assertEquals(GroupChat.Kind.PRIVATE, pair.chat().kind());
        assertTrue(pair.chat().isDirect());
    }

    @Test
    public void anUnknownKindFallsBackToTheSealedOne() throws Exception {
        // A name this version does not know is not a licence to call a conversation a channel: the
        // sealed reading is the one that refuses to promise less privacy than was asked for.
        RoomRecord odd = LocalStore.restoreRoom(blob("SOMETHING_NEW", 2));
        assertEquals(GroupChat.Kind.PRIVATE, odd.chat().kind());
        assertTrue(odd.chat().isDirect());
    }

    @Test
    public void theKindSurvivesTheNameAndTheMembers() throws Exception {
        RoomRecord record = LocalStore.restoreRoom(blob("ROOM", 3));
        assertEquals("Testroom", record.title());
        assertEquals(ROOM, record.id());
        assertEquals(Integer.valueOf(3), Integer.valueOf(record.chat().joinedCount()));
        assertEquals(ROOM, record.groupId().value());
    }
}
