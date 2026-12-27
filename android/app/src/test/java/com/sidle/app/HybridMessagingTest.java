package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.util.Base64;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.PrivateMessage;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomLine;
import com.sidle.protocol.core.RoomRecord;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Collections;
import java.util.List;

/** End-to-end hybrid direct/private behavior through the persistent store and relay boundary. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class HybridMessagingTest {
    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void privateLookingDirectTextStaysInTheDirectTranscript() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore sender = store("typed-direct-a", alice);
        LocalStore recipient = store("typed-direct-b", bob);
        addReadyPeer(sender, bob, true);
        String room = GroupId.fromSeed("not-a-private-message").value();
        String body = PrivateMessage.encode(room, "these are ordinary direct words");

        String id = sender.sendMessage(bob.identityHash(), body, NOW);
        LocalStore.Offer offer = onlyOffer(sender, NOW);
        assertEquals(Envelope.HYBRID_VERSION, offer.envelope.version());
        assertFalse(offer.envelope.toWire().contains(body));
        assertTrue(sender.pendingBroadcasts(NOW, 10).isEmpty());

        LocalStore.Received received = recipient.receiveEnvelope(
                offer.envelope, NOW, FloodPolicy.MAX_HOPS);
        assertNotNull(received.message);
        assertEquals(body, received.message.text());
        assertFalse(received.message.inRoom());
        assertEquals(1, recipient.messagesWith(alice.identityHash()).size());
        assertTrue(recipient.messagesIn(room).isEmpty());
        assertEquals(id, recipient.messagesWith(alice.identityHash()).get(0).id());

        LocalStore reloaded = store("typed-direct-a", alice);
        assertEquals(body, reloaded.messagesWith(bob.identityHash()).get(0).text());
        assertEquals(id, onlyOffer(reloaded, NOW).envelope.messageIdHex());
    }

    @Test
    public void privateTextIsOpaqueToARelayAndOnlyItsRecipientCanAcknowledgeIt() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        IdentityVault carol = phone();
        LocalStore sender = store("private-relay-a", alice);
        LocalStore recipient = store("private-relay-b", bob);
        LocalStore relay = store("private-relay-c", carol);
        addReadyPeer(sender, bob, true);
        addReadyPeer(sender, carol, true);
        GroupChat chat = privateChat(alice, bob, "private-relay-room");
        putRoom(sender, chat);
        putRoom(recipient, chat);

        MessageRecord sent = sender.sendPrivateMessage(chat.id().value(), "private words", NOW);
        Envelope envelope = onlyOffer(sender, NOW).envelope;
        assertTrue(envelope.isHybrid());
        assertEquals(bob.identityHash(), envelope.recipientIdHex());
        assertFalse(envelope.toWire().contains("private words"));
        assertTrue("no private plaintext broadcast", sender.pendingBroadcasts(NOW, 10).isEmpty());
        assertEquals(0, sender.broadcastCount());

        LocalStore.Received carried = relay.receiveEnvelope(envelope, NOW, FloodPolicy.MAX_HOPS);
        assertTrue(carried.carried);
        assertNull(carried.message);
        assertEquals(1, relay.pendingEnvelopeCount());
        assertTrue(relay.messagesIn(chat.id().value()).isEmpty());
        assertFalse("a relay cannot acknowledge somebody else's private message",
                relay.applyReceipt(sent.id(), carol.identityHash(), RangeWatch.empty(), NOW));

        LocalStore.Received opened = recipient.receiveEnvelope(
                onlyOffer(relay, NOW).envelope, NOW, FloodPolicy.MAX_HOPS - 1);
        assertNotNull(opened.message);
        assertEquals("private words", opened.message.text());
        assertEquals(chat.id().value(), opened.message.roomId());
        assertEquals(1, recipient.messagesIn(chat.id().value()).size());

        String receipt = onlyReceipt(recipient, NOW);
        String[] fields = receipt.split("\\|", -1);
        assertEquals("A", fields[0]);
        assertEquals(sent.id(), fields[1]);
        assertEquals(bob.identityHash(), fields[2]);
        assertTrue(CryptoBox.verifyReceipt(fields[1], fields[2], fields[3], bob.publicKeyBytes()));
        assertFalse(CryptoBox.verifyReceipt(fields[1], carol.identityHash(), fields[3],
                carol.publicKeyBytes()));

        assertFalse("a third joined-capable identity is not the addressed recipient",
                sender.applyReceipt(sent.id(), carol.identityHash(), RangeWatch.empty(), NOW));
        assertEquals(MessageRecord.STATE_QUEUED, sender.messagesIn(chat.id().value()).get(0).state());
        assertEquals(1, sender.pendingEnvelopeCount());
        assertTrue(sender.applyReceipt(sent.id(), bob.identityHash(), RangeWatch.empty(), NOW));
        assertEquals(MessageRecord.STATE_DELIVERED,
                sender.messagesIn(chat.id().value()).get(0).state());
        assertEquals(0, sender.pendingEnvelopeCount());
        assertFalse("a repeated receipt changes nothing", sender.applyReceipt(
                sent.id(), bob.identityHash(), RangeWatch.empty(), NOW));
    }

    @Test
    public void delayedOrMalformedPrivatePayloadsGetNeitherTranscriptNorReceipt() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore recipient = store("private-validation-b", bob);
        GroupChat chat = privateChat(alice, bob, "private-validation-room");
        String room = chat.id().value();
        Envelope delayed = CryptoBox.seal(PrivateMessage.encode(room, "after acceptance"),
                bob.publicKeyBytes(), bob.kemPublicKeyBytes(), alice, NOW);

        assertThrows(CryptoBox.CryptoException.class,
                () -> recipient.receiveEnvelope(delayed, NOW, FloodPolicy.MAX_HOPS));
        assertTrue(recipient.takeAcknowledgements(NOW, 10).isEmpty());

        // Rejecting an unknown room must not poison replay state: the same signed envelope remains
        // deliverable if the invitation is accepted later while its lifetime is still valid.
        putRoom(recipient, chat);
        LocalStore.Received accepted = recipient.receiveEnvelope(delayed, NOW, FloodPolicy.MAX_HOPS);
        assertNotNull(accepted.message);
        assertEquals("after acceptance", accepted.message.text());
        assertEquals(1, recipient.takeAcknowledgements(NOW, 10).size());

        LocalStore malformedRecipient = store("private-validation-malformed-bob", bob);
        putRoom(malformedRecipient, chat);
        Envelope noncanonical = CryptoBox.seal("M|1|" + room + "|aGVsbG8=",
                bob.publicKeyBytes(), bob.kemPublicKeyBytes(), alice, NOW);
        assertThrows(CryptoBox.CryptoException.class,
                () -> malformedRecipient.receiveEnvelope(noncanonical, NOW, FloodPolicy.MAX_HOPS));
        assertTrue(malformedRecipient.messagesIn(room).isEmpty());
        assertTrue(malformedRecipient.takeAcknowledgements(NOW, 10).isEmpty());
    }

    @Test
    public void invitedAndDepartedMembersCannotSendAndLeavingPurgesQueuedBodies() throws Exception {
        IdentityVault alice = phone();
        IdentityVault bob = phone();
        LocalStore sender = store("private-lifecycle-a", alice);
        LocalStore recipient = store("private-lifecycle-b", bob);
        addReadyPeer(sender, bob, true);
        GroupChat invited = GroupChat.createPrivate(GroupId.fromSeed("private-lifecycle-room"),
                "Bob", alice.identity()).withInvite(bob.identity());
        putRoom(sender, invited);
        assertThrows(IllegalStateException.class,
                () -> sender.sendPrivateMessage(invited.id().value(), "too soon", NOW));

        GroupChat joined = invited.withJoin(bob.identity());
        putRoom(sender, joined);
        putRoom(recipient, joined);
        MessageRecord first = sender.sendPrivateMessage(joined.id().value(), "offline", NOW);
        assertEquals(1, sender.pendingEnvelopeCount());
        Envelope delivered = onlyOffer(sender, NOW).envelope;
        assertNotNull(recipient.receiveEnvelope(delivered, NOW, FloodPolicy.MAX_HOPS).message);
        assertEquals(1, recipient.takeAcknowledgements(NOW, 10).size());

        GroupChat departed = joined.withLeave(bob.identity());
        putRoom(recipient, departed);
        assertThrows("a delayed repeat after departure earns no fresh receipt",
                CryptoBox.CryptoException.class,
                () -> recipient.receiveEnvelope(delivered, NOW, FloodPolicy.MAX_HOPS));
        assertEquals("the existing transcript remains local history", 1,
                recipient.messagesIn(joined.id().value()).size());
        assertTrue(recipient.takeAcknowledgements(NOW, 10).isEmpty());

        putRoom(sender, departed);
        sender.purgePrivateQueue(joined.id().value());
        assertEquals(0, sender.pendingEnvelopeCount());
        assertThrows(IllegalStateException.class,
                () -> sender.sendPrivateMessage(joined.id().value(), "after goodbye", NOW));
        assertThrows(IllegalStateException.class,
                () -> departed.withInvite(bob.identity()));
        assertNotNull("the old queued message id remains a transcript id, not a reusable room",
                first.id());
    }

    @Test
    public void terminalHopTrafficIsReadableButNeverRetainedOrReoffered() throws Exception {
        IdentityVault author = phone();
        IdentityVault recipient = phone();
        IdentityVault relayIdentity = phone();
        LocalStore relay = store("terminal-relay", relayIdentity);
        Envelope envelope = CryptoBox.sealDirect("last hop", recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), author, NOW);
        LocalStore.Received opaque = relay.receiveEnvelope(envelope, NOW, 0);
        assertFalse(opaque.carried);
        assertEquals(0, relay.pendingEnvelopeCount());
        assertTrue(relay.pendingEnvelopes(NOW, 10, null).isEmpty());

        LocalStore finalReader = store("terminal-reader", recipient);
        assertNotNull(finalReader.receiveEnvelope(envelope, NOW, 0).message);
        assertEquals("last hop", finalReader.messagesWith(author.identityHash()).get(0).text());

        LocalStore roomRelay = store("terminal-room-relay", relayIdentity);
        addReadyPeer(roomRelay, author, false);
        RoomLine line = RoomLine.draft(OpenRoom.id(), "0123456789abcdef0123456789abcdef",
                author.identityHash(), NOW, "readable here only")
                .withSignature(CryptoBox.sign(RoomLine.draft(OpenRoom.id(),
                        "0123456789abcdef0123456789abcdef", author.identityHash(), NOW,
                        "readable here only").signedBytes(), author));
        LocalStore.Received finalLine = roomRelay.receiveRoomLine(line.withTtl(0), NOW);
        assertNotNull(finalLine.message);
        assertFalse(finalLine.carried);
        assertEquals(0, roomRelay.broadcastCount());
        assertTrue(roomRelay.pendingBroadcasts(NOW, 10).isEmpty());
    }

    @Test
    public void forgedRoomLinesAndEnvelopesAreNotReadOrRetained() throws Exception {
        IdentityVault author = phone();
        IdentityVault other = phone();
        LocalStore store = store("forgery-admission", phone());
        addReadyPeer(store, author, true);
        RoomLine draft = RoomLine.draft(OpenRoom.id(), "fedcba9876543210fedcba9876543210",
                author.identityHash(), NOW, "original");
        RoomLine signed = draft.withSignature(CryptoBox.sign(draft.signedBytes(), author));
        RoomLine forged = RoomLine.draft(OpenRoom.id(), draft.messageId(), author.identityHash(),
                NOW, "changed").withSignature(signed.signature());
        LocalStore.Received rejectedLine = store.receiveRoomLine(forged, NOW);
        assertEquals(LocalStore.Received.FORGED, rejectedLine.kind);
        assertNull(rejectedLine.message);
        assertFalse(rejectedLine.carried);
        assertEquals(0, store.broadcastCount());
        assertTrue(store.messagesIn(OpenRoom.id().value()).isEmpty());

        Envelope valid = CryptoBox.sealDirect("authentic", other.publicKeyBytes(),
                other.kemPublicKeyBytes(), author, NOW);
        byte[] changed = valid.ciphertext();
        changed[0] ^= 1;
        Envelope forgedEnvelope = new Envelope(valid.version(), valid.createdAtMillis(),
                valid.expiresAtMillis(), valid.messageId(), valid.senderId(), valid.recipientId(),
                valid.senderPublicKey(), valid.ephemeralPublicKey(), valid.kemKeyId(),
                valid.kemCiphertext(), valid.iv(), changed, valid.signature());
        LocalStore.Received rejectedEnvelope = store.receiveEnvelope(
                forgedEnvelope, NOW, FloodPolicy.MAX_HOPS);
        assertEquals(LocalStore.Received.FORGED, rejectedEnvelope.kind);
        assertFalse(rejectedEnvelope.carried);
        assertEquals(0, store.pendingEnvelopeCount());
    }

    @Test
    public void relayedDiscoveryIsNotKeyReadinessAndCapabilitiesRejectRollback() {
        IdentityVault senderIdentity = phone();
        IdentityVault peer = phone();
        IdentityVault other = phone();
        LocalStore store = store("capability-policy", senderIdentity);
        store.upsertProfile(new PeerProfile(peer.identityHash(), null,
                Collections.<String>emptySet(), NOW, NOW, 2, false));
        assertFalse(store.profile(peer.identityHash()).direct());
        assertThrows(IllegalStateException.class,
                () -> store.sendMessage(peer.identityHash(), "not ready", NOW));

        PeerProfile direct = new PeerProfile(peer.identityHash(), peer.publicKeyBytes(),
                Collections.<String>emptySet(), NOW, NOW, 1, true);
        store.upsertProfile(direct);
        assertTrue(store.profile(peer.identityHash()).direct());
        assertFalse(store.profile(peer.identityHash()).hasHybridKey());
        assertThrows(IllegalStateException.class,
                () -> store.sendMessage(peer.identityHash(), "still waiting", NOW));

        PeerProfile generationTwo = HybridCapability.verifiedProfile(direct,
                capability(peer, peer.kemPublicKeyBytes(), 2L));
        store.upsertProfile(generationTwo);
        assertTrue(store.profile(peer.identityHash()).hasHybridKey());
        assertEquals(2L, store.profile(peer.identityHash()).kemGeneration());
        assertNotNull(store.sendMessage(peer.identityHash(), "ready", NOW));

        assertThrows(IllegalArgumentException.class, () -> HybridCapability.verifiedProfile(
                store.profile(peer.identityHash()), HybridCapability.frame(peer)));
        assertThrows(IllegalArgumentException.class, () -> HybridCapability.verifiedProfile(
                store.profile(peer.identityHash()),
                capability(peer, other.kemPublicKeyBytes(), 2L)));
        String signedCapability = HybridCapability.frame(peer);
        // Change a character in the middle of the signature's last quartet. The final base64
        // character can carry only padding bits, so flipping that one sometimes decodes to the same
        // signature and the test would pass without proving anything.
        int corruptAt = signedCapability.length() - 3;
        String badSignature = signedCapability.substring(0, corruptAt)
                + (signedCapability.charAt(corruptAt) == 'A' ? 'B' : 'A')
                + signedCapability.substring(corruptAt + 1);
        assertThrows(IllegalArgumentException.class, () -> HybridCapability.verifiedProfile(
                direct, badSignature));

        LocalStore reloaded = store("capability-policy", senderIdentity);
        assertEquals(2L, reloaded.profile(peer.identityHash()).kemGeneration());
        assertArrayEquals(peer.kemPublicKeyBytes(),
                reloaded.profile(peer.identityHash()).kemPublicKey());
        assertTrue(HybridCapability.verifies(reloaded.profile(peer.identityHash())));
    }

    @Test
    public void roomReceiptsRequireMembershipExceptForTheOpenRoom() {
        IdentityVault author = phone();
        IdentityVault joined = phone();
        IdentityVault invited = phone();
        IdentityVault stranger = phone();
        LocalStore store = store("room-receipts", author);
        GroupChat chat = GroupChat.createRoom(GroupId.fromSeed("receipt-room"), "Receipts",
                author.identity()).withJoin(joined.identity()).withInvite(invited.identity());
        putRoom(store, chat);
        RangeWatch nothing = RangeWatch.empty();
        MessageRecord named = store.sendRoomLine(chat.id().value(), "named", NOW);
        assertFalse(store.applyReceipt(named.id(), invited.identityHash(), nothing, NOW));
        assertFalse(store.applyReceipt(named.id(), stranger.identityHash(), nothing, NOW));
        assertEquals(1, store.broadcastCount());
        assertTrue(store.applyReceipt(named.id(), joined.identityHash(), nothing, NOW));
        assertEquals(MessageRecord.STATE_DELIVERED,
                store.messagesIn(chat.id().value()).get(0).state());

        MessageRecord open = store.sendRoomLine(OpenRoom.id().value(), "open", NOW);
        assertFalse("nobody who was never in range retires an open-room broadcast",
                store.applyReceipt(open.id(), stranger.identityHash(), nothing, NOW));
        assertFalse("a malformed identity is not a participant",
                store.applyReceipt(open.id(), "not-an-identity", nothing, NOW));
        assertEquals(1, store.broadcastCount());
        RangeWatch present = nothing.withContact(joined.identity(), NOW - 1_000L);
        assertTrue("somebody who was in range may confirm an open-room line",
                store.applyReceipt(open.id(), joined.identityHash(), present, NOW));
        assertEquals(0, store.broadcastCount());
        assertFalse(store.applyReceipt("0123456789abcdef0123456789abcdef",
                joined.identityHash(), present, NOW));
    }

    private static GroupChat privateChat(IdentityVault alice, IdentityVault bob, String seed) {
        return GroupChat.createPrivate(GroupId.fromSeed(seed), "Bob", alice.identity())
                .withInvite(bob.identity()).withJoin(bob.identity());
    }

    private static void putRoom(LocalStore store, GroupChat chat) {
        store.putRoom(new RoomRecord(chat, NOW, NOW, ""));
    }

    private static LocalStore store(String namespace, IdentityVault vault) {
        return new LocalStore(RuntimeEnvironment.getApplication(), vault, namespace);
    }

    private static void addReadyPeer(LocalStore store, IdentityVault peer, boolean direct) {
        PeerProfile profile = new PeerProfile(peer.identityHash(), peer.publicKeyBytes(),
                Collections.<String>emptySet(), NOW, NOW, 1, direct);
        store.upsertProfile(HybridCapability.verifiedProfile(profile,
                HybridCapability.frame(peer)));
    }

    private static LocalStore.Offer onlyOffer(LocalStore store, long now) {
        List<LocalStore.Offer> offers = store.pendingEnvelopes(now, 10, null);
        assertEquals(1, offers.size());
        return offers.get(0);
    }

    private static String onlyReceipt(LocalStore store, long now) {
        List<String> receipts = store.takeAcknowledgements(now, 10);
        assertEquals(1, receipts.size());
        return receipts.get(0);
    }

    private static String capability(IdentityVault identity, byte[] kemPublic, long generation) {
        String encoded = Base64.encodeToString(kemPublic,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        String payload = "Sidle hybrid capability v1|" + identity.identityHash() + "|"
                + encoded + "|" + generation;
        String signature = CryptoBox.sign(payload.getBytes(StandardCharsets.US_ASCII), identity);
        return "Q|" + identity.identityHash() + "|" + encoded + "|" + generation + "|" + signature;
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
