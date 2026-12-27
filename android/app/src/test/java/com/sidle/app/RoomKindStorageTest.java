package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.RoomRecord;

import org.json.JSONException;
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
 * <p>Nothing is guessed. A blob with no kind, or a kind nobody wrote, is refused rather than read as
 * one conversation or the other: privacy is not something to infer from a head count.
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
    public void aBlobWithNoKindIsNotGuessedAt() throws Exception {
        try {
            LocalStore.restoreRoom(blob(null, 4));
            fail("a missing kind is not a licence to guess a conversation's privacy");
        } catch (Exception expected) {
            assertTrue(expected instanceof JSONException
                    || expected instanceof IllegalArgumentException);
        }
    }

    @Test
    public void anUnknownKindIsRefusedRatherThanRenamed() throws Exception {
        try {
            LocalStore.restoreRoom(blob("SOMETHING_NEW", 2));
            fail("an unreadable kind is not a private chat by default");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage() != null);
        } catch (JSONException alsoRefused) {
            assertTrue(alsoRefused.getMessage() != null);
        }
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
