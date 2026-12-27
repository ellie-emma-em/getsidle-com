package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomLine;
import com.sidle.protocol.core.RoomRecord;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Collections;

/**
 * Two rules the architecture states and the store has to keep, tested against a real store.
 *
 * <p>One: an unsigned author is neither displayed nor forwarded. A later authenticated P frame
 * supplies the key needed before that author's signed room traffic can enter the replay cache.
 *
 * <p>Two: blocking a person ends the direct-message conversation. Their frames were already
 * refused; now the private chat, its transcript and anything of theirs still queued go too.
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
        store.upsertProfile(HybridCapability.verifiedProfile(store.profile(peerVault.identityHash()),
                HybridCapability.frame(peerVault)));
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
    public void aLineFromSomebodyUnknownIsNeitherCarriedNorRead() {
        phones("stranger-a");
        assertNull("no key is held for this author", store.profile(STRANGER));

        LocalStore.Received received = store.receiveRoomLine(strangerLine(), T0 + 1000L);

        assertEquals("unreadable here, because the signature cannot be checked",
                LocalStore.Received.STRANGER, received.kind);
        assertNull("and nothing is shown", received.message);
        assertEquals("unauthenticated traffic is not relayed", 0, store.broadcastCount());
        assertFalse(received.carried);
        assertTrue("this phone is not in that room, so no transcript appears",
                store.messagesIn(GroupId.fromSeed("gate").value()).isEmpty());
    }

    @Test
    public void anUnknownLineDoesNotPoisonTheReplayCache() {
        phones("stranger-b");
        store.receiveRoomLine(strangerLine(), T0 + 1000L);
        LocalStore.Received again = store.receiveRoomLine(strangerLine(), T0 + 2000L);
        assertEquals(LocalStore.Received.STRANGER, again.kind);
        assertEquals("still no unauthenticated queue entry", 0, store.broadcastCount());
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
        GroupChat chat = GroupChat.createPrivate(GroupId.fromSeed("private"), "Ruth",
                vault.identity()).withInvite(peerVault.identity()).withJoin(peerVault.identity());
        store.putRoom(new RoomRecord(chat, T0, T0, ""));
        store.sendMessage(peer, "hello", System.currentTimeMillis());
        assertFalse(store.messagesWith(peer).isEmpty());
        assertTrue(store.pendingEnvelopeCount() > 0);

        assertTrue(store.setBlocked(peer, true));
        assertTrue("the conversation is ended, not just muted", store.endDirectChatWith(peer));

        assertTrue("no direct messages left", store.messagesWith(peer).isEmpty());
        assertTrue("the private chat is gone", store.rooms().isEmpty());
        assertEquals("and nothing addressed to them is still queued", 0,
                store.pendingEnvelopeCount());
        assertTrue("their frames are still refused", store.isBlocked(peer));
    }

    @Test
    public void blockingEndsAnUnansweredInvitationToo() {
        phones("blocking-d");
        String peer = peerVault.identityHash();
        GroupChat chat = GroupChat.createPrivate(GroupId.fromSeed("private"), "Ruth",
                vault.identity()).withInvite(peerVault.identity());
        store.putRoom(new RoomRecord(chat, T0, T0, ""));
        assertEquals(1, store.rooms().size());

        store.setBlocked(peer, true);
        store.endDirectChatWith(peer);

        assertTrue("an invitation nobody answered is not left standing", store.rooms().isEmpty());
    }

    @Test
    public void blockingDoesNotEmptyARoom() {
        phones("blocking-b");
        GroupChat room = GroupChat.createRoom(GroupId.fromSeed("gate"), "Gate", vault.identity())
                .withJoin(peerVault.identity());
        store.putRoom(new RoomRecord(room, T0, T0, ""));
        store.sendRoomLine(room.id().value(), "anyone here?", T0);

        store.setBlocked(peerVault.identityHash(), true);
        store.endDirectChatWith(peerVault.identityHash());

        assertEquals("a room is not a direct message: it stays", 1, store.rooms().size());
        assertEquals("and this phone's own line in it stays too", 1,
                store.messagesIn(room.id().value()).size());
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
