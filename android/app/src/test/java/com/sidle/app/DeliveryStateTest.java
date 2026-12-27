package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomRecord;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Collections;
import java.util.List;

/**
 * What the transcript says about an outgoing message that this phone has stopped offering.
 *
 * <p>{@code QUEUED} is a promise that a wire copy still exists to hand to the air. A record keeps
 * making that promise after its copy is purged, evicted, expired or pruned, and a person reading
 * "queued" then waits for something that will never be offered again. The state has to move to
 * something true, and a message a receipt already confirmed must never move backwards.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class DeliveryStateTest {
    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void aPurgedPrivateBodyStopsCallingItselfQueued() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore store = store("purged-private-body", alice);
        addReadyPeer(store, bob);
        GroupChat chat = GroupChat.createPrivate(GroupId.fromSeed("purged-private-room"), "Bob",
                alice.identity()).withInvite(bob.identity()).withJoin(bob.identity());
        store.putRoom(new RoomRecord(chat, NOW, NOW, ""));

        MessageRecord sent = store.sendPrivateMessage(chat.id().value(), "never left the phone",
                NOW);
        assertEquals(MessageRecord.STATE_QUEUED, sent.state());
        assertEquals(1, store.pendingEnvelopeCount());

        store.purgePrivateQueue(chat.id().value());

        assertEquals("the copy is gone", 0, store.pendingEnvelopeCount());
        assertEquals("so the transcript cannot still say it is waiting to be offered",
                MessageRecord.STATE_UNCONFIRMED, onlyIn(store, chat.id().value()).state());
    }

    @Test
    public void anExpiredEnvelopeStopsCallingItselfQueued() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore store = store("expired-envelope-state", alice);
        addReadyPeer(store, bob);

        String id = store.sendMessage(bob.identityHash(), "too old to offer", NOW);
        assertEquals(MessageRecord.STATE_QUEUED,
                store.latestMessageWith(bob.identityHash()).state());
        assertEquals(id, store.latestMessageWith(bob.identityHash()).id());

        store.pendingEnvelopes(NOW + FloodPolicy.MAX_AGE_MILLIS + 1L, 10, null);

        assertEquals(0, store.pendingEnvelopeCount());
        assertEquals(MessageRecord.STATE_UNCONFIRMED,
                store.latestMessageWith(bob.identityHash()).state());
    }

    @Test
    public void aConfirmedMessageIsNeverDowngradedWhenItsQueueEntryGoes() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore store = store("confirmed-not-downgraded", alice);
        addReadyPeer(store, bob);
        GroupChat chat = GroupChat.createPrivate(GroupId.fromSeed("confirmed-room"), "Bob",
                alice.identity()).withInvite(bob.identity()).withJoin(bob.identity());
        store.putRoom(new RoomRecord(chat, NOW, NOW, ""));

        MessageRecord sent = store.sendPrivateMessage(chat.id().value(), "arrived", NOW);
        store.applyReceipt(sent.id(), bob.identityHash(), RangeWatch.empty(), NOW);
        assertEquals(MessageRecord.STATE_DELIVERED, onlyIn(store, chat.id().value()).state());

        store.purgePrivateQueue(chat.id().value());

        assertEquals("a receipt is evidence, and a queue is not", MessageRecord.STATE_DELIVERED,
                onlyIn(store, chat.id().value()).state());
    }

    @Test
    public void aQueuedPrivateBodyThatSurvivesIsStillQueued() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore store = store("queued-survives", alice);
        addReadyPeer(store, bob);
        GroupChat chat = GroupChat.createPrivate(GroupId.fromSeed("queued-survives-room"), "Bob",
                alice.identity()).withInvite(bob.identity()).withJoin(bob.identity());
        store.putRoom(new RoomRecord(chat, NOW, NOW, ""));

        store.sendPrivateMessage(chat.id().value(), "still waiting for the air", NOW);

        assertFalse("nothing was purged, so nothing was given up on",
                store.pendingEnvelopes(NOW, 10, null).isEmpty());
        assertEquals(MessageRecord.STATE_QUEUED, onlyIn(store, chat.id().value()).state());
    }

    private static MessageRecord onlyIn(LocalStore store, String roomId) {
        List<MessageRecord> lines = store.messagesIn(roomId);
        assertEquals(1, lines.size());
        return lines.get(0);
    }

    private static LocalStore store(String namespace, IdentityVault vault) {
        return new LocalStore(RuntimeEnvironment.getApplication(), vault, namespace);
    }

    private static void addReadyPeer(LocalStore store, IdentityVault peer) {
        PeerProfile profile = new PeerProfile(peer.identityHash(), peer.publicKeyBytes(),
                Collections.<String>emptySet(), NOW, NOW, 1, true);
        store.upsertProfile(HybridCapability.verifiedProfile(profile,
                HybridCapability.frame(peer)));
    }

    private static IdentityVault phone() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"));
            KeyPair pair = generator.generateKeyPair();
            return new IdentityVault(pair);
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }
}
