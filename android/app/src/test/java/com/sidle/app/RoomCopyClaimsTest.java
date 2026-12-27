package com.sidle.app;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.BeforeClass;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * A room is a channel, not a vault, and only a one-to-one chat is encrypted.
 *
 * <p>The bug this pins: a room said "encrypted end to end" in its header and "sealed once per member" in
 * its empty transcript, which is the one claim this app must never make loosely — a person reading it
 * would say something in a three-person room that they would only say to one person. The same guard keeps
 * the removal honest in the other direction: the one-to-one subtitle must still say it is encrypted,
 * because that part is true.
 */
public final class RoomCopyClaimsTest {

    private static String strings;

    @BeforeClass
    public static void read() throws IOException {
        File file = new File("src/main/res/values/strings.xml");
        if (!file.isFile()) {
            file = new File("app/src/main/res/values/strings.xml");
        }
        assertTrue("strings not found from " + new File(".").getAbsolutePath(), file.isFile());
        InputStream in = new FileInputStream(file);
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int read = in.read(buffer);
            while (read > 0) {
                out.write(buffer, 0, read);
                read = in.read(buffer);
            }
            strings = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            in.close();
        }
    }

    private static String value(String name) {
        String open = "name=\"" + name + "\">";
        int at = strings.indexOf(open);
        assertTrue("no string named " + name, at >= 0);
        int end = strings.indexOf("</string>", at);
        int plural = strings.indexOf("</plurals>", at);
        if (plural >= 0 && plural < end) {
            end = plural;
        }
        return strings.substring(at + open.length(), end);
    }

    private static String roomSection() {
        String members = value("room_members");
        StringBuilder all = new StringBuilder(members);
        all.append(value("empty_room"));
        all.append(value("empty_private_room"));
        all.append(value("room_input_hint"));
        all.append(value("open_room_input_hint"));
        return all.toString();
    }

    @Test
    public void noRoomClaimsToBeEncryptedOrSealed() {
        // The one true sentence about encryption says so in the negative — "only a one-to-one chat is
        // encrypted" — so it is taken out before the room text is searched for a claim.
        String rooms = roomSection().toLowerCase(java.util.Locale.ROOT)
                .replace("only a one-to-one chat is encrypted end to end", "")
                .replace("no room is encrypted", "");
        assertFalse("a room still claims to be encrypted", rooms.contains("encrypt"));
        assertFalse("a room still claims its messages are sealed", rooms.contains("sealed"));
        assertFalse("a room still talks about keys", rooms.contains("key"));
    }

    @Test
    public void aRoomSaysWhatItIsAndWhatItIsNot() {
        assertTrue(value("empty_private_room").contains("only a one-to-one chat is"));
        assertTrue(value("empty_room").contains("only a one-to-one chat is"));
        assertTrue("the room header is a count and nothing more",
                value("room_members").contains("%1$d member"));
    }

    @Test
    public void theRemovedKeyLinesAreGoneForGood() {
        assertFalse(strings.contains("room_key_line"));
        assertFalse(strings.contains("room_key_missing"));
    }

    @Test
    public void anEmptySeatDoesNotClaimToBeEncrypted() {
        // A private chat holding one person has no key: the invitation has not been answered. Saying
        // "encrypted" there would be a claim about a key nobody has, so it says "waiting" instead.
        String pending = value("dm_pending_suffix").toLowerCase(java.util.Locale.ROOT);
        assertTrue("the waiting header is a count and a state",
                value("dm_pending_suffix").contains("%1$s"));
        assertFalse("a chat with an empty seat must not claim encryption", pending.contains("encrypt"));
        assertFalse("and it must not claim a key", pending.contains("key"));
        assertTrue(pending.contains("waiting"));
    }

    @Test
    public void aOneToOneChatStillSaysItIsEncrypted() {
        assertTrue(value("dm_subtitle_ready").contains("encrypted"));
        assertTrue("a private chat says it is encrypted in its own header",
                value("dm_sealed_suffix").contains("encrypted"));
    }

    @Test
    public void aRoomCanBeJoinedByAnybodyAndTheListSaysSo() {
        String note = value("rooms_in_range_note");
        assertTrue(note.contains("no invitation is needed"));
        assertTrue(note.contains("nothing said in a room is encrypted"));
        assertFalse("the list of rooms must not claim encryption",
                note.toLowerCase(java.util.Locale.ROOT)
                        .replace("nothing said in a room is encrypted", "")
                        .contains("encrypt"));
        String both = value("rooms_note");
        assertTrue(both.contains("anybody in range can join"));
        assertTrue(both.contains("only thing here that is encrypted"));
    }

    @Test
    public void aPrivateChatSaysWhatItIsAndWhenItEnds() {
        String chat = value("empty_private_chat").toLowerCase(java.util.Locale.ROOT);
        assertTrue(chat.contains("two people"));
        assertTrue("a chat says what protection it has", chat.contains("encrypted"));
        assertTrue("and that a signature says who spoke", chat.contains("signed"));
        assertTrue("a chat has to say when it stops being private",
                chat.contains("leaves or blocks"));
        assertTrue(value("selection_private_sent").toLowerCase(java.util.Locale.ROOT)
                .contains("ends when one of you leaves"));
    }
}
