package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomLine;
import com.sidle.protocol.core.OpenRoom;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;

/**
 * Two rules the architecture states and the store has to keep, tested against a real store.
 *
 * <p>One: carrying is not reading. A room line from an author this phone has never met is still
 * owed to the air — otherwise a line could never cross a gap between two phones with nobody in
 * common — while being shown waits for the author's key.
 *
 * <p>Two: blocking a person ends the direct-message conversation. Their frames were already
 * refused; now the private chat, its transcript and anything of theirs still queued go too. Blocking
 * leaves the open room alone: a room is not a private chat, so blocking one person never empties it.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ConversationRulesTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final String STRANGER =
            "1111111111111111111111111111111111111111111111111111111111111111";
    private static final String MESSAGE_ID = "fedcba9876543210fedcba9876543210";

    private IdentityVault vault;
    private IdentityVault peerVault;
    private LocalStore store;

    private void phones(String name) {
        vault = new IdentityVault(keys());
        peerVault = new IdentityVault(keys());
        store = new LocalStore(RuntimeEnvironment.getApplication(), vault, name);
        store.upsertProfile(new PeerProfile(peerVault.identityHash(), peerVault.publicKeyBytes(),
                Collections.<String>emptySet(), T0, T0, 0, true));
    }

    private static java.security.KeyPair keys() {
        try {
            java.security.KeyPairGenerator generator =
                    java.security.KeyPairGenerator.getInstance("EC");
            generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
            return generator.generateKeyPair();
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static RoomLine strangerLine() {
        RoomLine draft = RoomLine.draft(GroupId.fromSeed("gate"), MESSAGE_ID, STRANGER, T0,
                "meet at the gate");
        return draft.withSignature("c2lnbmF0dXJl");
    }

    @Test
    public void aLineFromSomebodyUnknownIsCarriedButNotRead() {
        phones("stranger-a");
        assertNull("no key is held for this author", store.profile(STRANGER));

        LocalStore.Received received = store.receiveRoomLine(strangerLine(), T0 + 1000L);

        assertEquals("unreadable here, because the signature cannot be checked",
                LocalStore.Received.STRANGER, received.kind);
        assertNull("and nothing is shown", received.message);
        assertEquals("but the line is owed to the air", 1, store.broadcastCount());
        assertTrue(received.carried);
        assertTrue("this phone is not in that room, so no transcript appears",
                store.messagesIn(GroupId.fromSeed("gate").value()).isEmpty());
    }

    @Test
    public void aLineFromSomebodyUnknownIsNotCarriedTwice() {
        phones("stranger-b");
        store.receiveRoomLine(strangerLine(), T0 + 1000L);
        LocalStore.Received again = store.receiveRoomLine(strangerLine(), T0 + 2000L);
        assertEquals(LocalStore.Received.DUPLICATE, again.kind);
        assertEquals("one copy, one forward", 1, store.broadcastCount());
    }

    @Test
    public void anExpiredLineFromSomebodyUnknownIsNotCarried() {
        phones("stranger-c");
        LocalStore.Received received = store.receiveRoomLine(strangerLine(),
                T0 + FloodPolicy.MAX_AGE_MILLIS + 1000L);
        assertEquals(LocalStore.Received.STRANGER, received.kind);
        assertEquals("too old to forward, so nothing is owed", 0, store.broadcastCount());
        assertFalse(received.carried);
    }

    @Test
    public void blockingEndsThePrivateChat() {
        phones("blocking-a");
        String peer = peerVault.identityHash();
        // The private chat is opened the moment the phone holds the peer's key and sends to them,
        // which the open-room-first scan has done here. The transcript is only the two DM lines.
        store.sendMessage(peer, "hello", System.currentTimeMillis());
        assertFalse("the private chat has a line", store.messagesWith(peer).isEmpty());
        assertTrue("the message is still waiting to be sent", store.pendingEnvelopeCount() > 0);

        assertTrue(store.setBlocked(peer, true));
        assertTrue("the conversation is ended, not just muted", store.endDirectChatWith(peer));

        assertTrue("no direct messages left", store.messagesWith(peer).isEmpty());
        assertEquals("and nothing addressed to them is still queued", 0,
                store.pendingEnvelopeCount());
        assertTrue("their frames are still refused", store.isBlocked(peer));
    }

    @Test
    public void blockingDoesNotEmptyARoom() {
        phones("blocking-b");
        String peer = peerVault.identityHash();
        store.sendMessage(peer, "hello", T0);
        store.sendRoomLine(OpenRoom.id().value(), "anyone here?", T0);

        assertTrue("the phone is in the open room the whole time",
                store.messagesIn(OpenRoom.id().value()).size() >= 1);

        assertTrue(store.setBlocked(peer, true));
        store.endDirectChatWith(peer);

        assertEquals("blocking one person does not empty the open room, which is not a chat", 1,
                store.messagesIn(OpenRoom.id().value()).size());
    }

    @Test
    public void unblockingDoesNotResurrectTheConversation() {
        phones("blocking-c");
        String peer = peerVault.identityHash();
        store.sendMessage(peer, "hello", System.currentTimeMillis());
        store.setBlocked(peer, true);
        store.endDirectChatWith(peer);
        store.setBlocked(peer, false);
        assertFalse(store.isBlocked(peer));
        assertTrue("unblocking is a door, not an undo", store.messagesWith(peer).isEmpty());
    }
}
