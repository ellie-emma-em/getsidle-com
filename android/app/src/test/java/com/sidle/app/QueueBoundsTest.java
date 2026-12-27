package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RoomLine;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Queue limits, forwarding counts and expiry, exercised through the real persistent store. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class QueueBoundsTest {

    @Test
    public void outgoingMessagesStartWithTheFullHopBudget() throws Exception {
        IdentityVault recipient = phone();
        LocalStore store = store("outgoing-ttl", phone());
        addPeer(store, recipient);
        long now = System.currentTimeMillis();

        String id = store.sendMessage(recipient.identityHash(), "hello", now);
        List<LocalStore.Offer> offers = store.pendingEnvelopes(now, 1, null);

        assertEquals(1, offers.size());
        assertEquals(id, offers.get(0).envelope.messageIdHex());
        assertEquals(FloodPolicy.MAX_HOPS, offers.get(0).ttlRemaining);
    }

    @Test
    public void relaysDecrementExactlyOnceAndStopAtZero() throws Exception {
        long now = System.currentTimeMillis();
        Envelope envelope = relayEnvelope(now);
        LocalStore first = store("relay-first", phone());
        LocalStore second = store("relay-second", phone());
        LocalStore last = store("relay-last", phone());

        LocalStore.Received one = first.receiveEnvelope(envelope, now, FloodPolicy.MAX_HOPS);
        assertTrue(one.carried);
        assertEquals(FloodPolicy.MAX_HOPS - 1,
                first.pendingEnvelopes(now, 1, null).get(0).ttlRemaining);

        LocalStore.Received two = second.receiveEnvelope(envelope, now, FloodPolicy.MAX_HOPS - 1);
        assertTrue(two.carried);
        assertEquals(FloodPolicy.MAX_HOPS - 2,
                second.pendingEnvelopes(now, 1, null).get(0).ttlRemaining);

        LocalStore.Received three = last.receiveEnvelope(envelope, now, 1);
        assertFalse(three.carried);
        assertEquals(0, last.pendingEnvelopeCount());
    }

    @Test
    public void aRelayCannotInflateTheHopBudget() throws Exception {
        long now = System.currentTimeMillis();
        LocalStore store = store("relay-clamped-ttl", phone());

        LocalStore.Received received = store.receiveEnvelope(relayEnvelope(now), now, 99);

        assertTrue(received.carried);
        assertEquals(FloodPolicy.MAX_HOPS - 1,
                store.pendingEnvelopes(now, 1, null).get(0).ttlRemaining);
    }

    @Test
    public void relayExpiryUsesTheOperationClock() throws Exception {
        long now = System.currentTimeMillis();
        LocalStore store = store("relay-operation-clock", phone());

        LocalStore.Received received = store.receiveEnvelope(relayEnvelope(now),
                now + FloodPolicy.MAX_AGE_MILLIS + 1L, FloodPolicy.MAX_HOPS);

        assertFalse(received.carried);
        assertEquals(0, store.pendingEnvelopeCount());
    }

    @Test
    public void envelopeCountLimitEvictsOldestAndSurvivesReload() {
        IdentityVault recipient = phone();
        IdentityVault vault = phone();
        LocalStore store = store("envelope-count", vault);
        addPeer(store, recipient);
        long now = System.currentTimeMillis();
        String first = store.sendMessage(recipient.identityHash(), "first", now);
        String last = first;
        for (int i = 1; i <= 160; i++) {
            last = store.sendMessage(recipient.identityHash(), "message " + i, now + i);
        }

        assertEquals(160, store.pendingEnvelopeCount());
        Set<String> ids = envelopeIds(store, now + 1000L);
        assertFalse(ids.contains(first));
        assertTrue(ids.contains(last));

        LocalStore restored = store("envelope-count", vault);
        assertEquals(160, restored.pendingEnvelopeCount());
        Set<String> restoredIds = envelopeIds(restored, now + 1000L);
        assertFalse(restoredIds.contains(first));
        assertTrue(restoredIds.contains(last));
    }

    @Test
    public void envelopeByteLimitEvictsOldestBeforeTheCountLimit() {
        IdentityVault recipient = phone();
        IdentityVault vault = phone();
        LocalStore store = store("envelope-bytes", vault);
        addPeer(store, recipient);
        long now = System.currentTimeMillis();
        String body = repeated('x', 8000);
        String first = store.sendMessage(recipient.identityHash(), body, now);
        String last = first;
        for (int i = 1; i < 60; i++) {
            last = store.sendMessage(recipient.identityHash(), body + i, now + i);
        }

        assertTrue("the byte budget must be reached before 60 items",
                store.pendingEnvelopeCount() < 60);
        Set<String> ids = envelopeIds(store, now + 1000L);
        assertFalse(ids.contains(first));
        assertTrue(ids.contains(last));

        LocalStore restored = store("envelope-bytes", vault);
        Set<String> restoredIds = envelopeIds(restored, now + 1000L);
        assertEquals(ids, restoredIds);
        assertFalse(restoredIds.contains(first));
        assertTrue(restoredIds.contains(last));
    }

    @Test
    public void broadcastCountLimitEvictsOldestAndSurvivesReload() {
        IdentityVault vault = phone();
        LocalStore store = store("broadcast-count", vault);
        long now = System.currentTimeMillis();
        String first = store.sendRoomLine(OpenRoom.id().value(), "first", now).id();
        String last = first;
        for (int i = 1; i <= 96; i++) {
            last = store.sendRoomLine(OpenRoom.id().value(), "line " + i, now + i).id();
        }

        assertEquals(96, store.broadcastCount());
        Set<String> ids = broadcastIds(store, now + 1000L);
        assertFalse(ids.contains(first));
        assertTrue(ids.contains(last));

        LocalStore restored = store("broadcast-count", vault);
        assertEquals(96, restored.broadcastCount());
        Set<String> restoredIds = broadcastIds(restored, now + 1000L);
        assertFalse(restoredIds.contains(first));
        assertTrue(restoredIds.contains(last));
    }

    @Test
    public void broadcastByteLimitEvictsOldestBeforeTheCountLimit() {
        IdentityVault vault = phone();
        LocalStore store = store("broadcast-bytes", vault);
        long now = System.currentTimeMillis();
        String body = repeated('\u00e9', 4000);
        String first = store.sendRoomLine(OpenRoom.id().value(), body, now).id();
        String last = first;
        for (int i = 1; i < 50; i++) {
            last = store.sendRoomLine(OpenRoom.id().value(), body, now + i).id();
        }

        assertTrue("the byte budget must be reached before 50 items", store.broadcastCount() < 50);
        Set<String> ids = broadcastIds(store, now + 1000L);
        assertFalse(ids.contains(first));
        assertTrue(ids.contains(last));

        LocalStore restored = store("broadcast-bytes", vault);
        Set<String> restoredIds = broadcastIds(restored, now + 1000L);
        assertEquals(ids, restoredIds);
        assertFalse(restoredIds.contains(first));
        assertTrue(restoredIds.contains(last));
    }

    @Test
    public void expiredBroadcastRemovalSurvivesReload() {
        IdentityVault vault = phone();
        LocalStore store = store("broadcast-expiry", vault);
        long now = System.currentTimeMillis();
        store.sendRoomLine(OpenRoom.id().value(), "temporary", now);
        assertEquals(1, store.broadcastCount());

        assertTrue(store.pendingBroadcasts(now + FloodPolicy.MAX_AGE_MILLIS + 1L, 10).isEmpty());
        assertEquals(0, store.broadcastCount());
        assertEquals(0, store("broadcast-expiry", vault).broadcastCount());
    }

    @Test
    public void expiredAcknowledgementRemovalSurvivesReload() throws Exception {
        IdentityVault vault = phone();
        IdentityVault sender = phone();
        LocalStore store = store("ack-expiry", vault);
        long now = System.currentTimeMillis();
        Envelope envelope = CryptoBox.seal("hello", vault.publicKeyBytes(), sender, now);
        store.receiveEnvelope(envelope, now, FloodPolicy.MAX_HOPS);
        assertEquals(1, store.takeAcknowledgements(now, 10).size());

        assertTrue(store.takeAcknowledgements(now + 120_001L, 10).isEmpty());
        assertTrue(store("ack-expiry", vault).takeAcknowledgements(now, 10).isEmpty());
    }

    private static LocalStore store(String namespace, IdentityVault vault) {
        return new LocalStore(RuntimeEnvironment.getApplication(), vault, namespace);
    }

    private static void addPeer(LocalStore store, IdentityVault peer) {
        long now = System.currentTimeMillis();
        store.upsertProfile(new PeerProfile(peer.identityHash(), peer.publicKeyBytes(),
                Collections.<String>emptySet(), now, now, 0, true));
    }

    private static Envelope relayEnvelope(long now) {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        return CryptoBox.seal("opaque to every carrier", recipient.publicKeyBytes(), sender, now);
    }

    private static Set<String> envelopeIds(LocalStore store, long now) {
        Set<String> ids = new HashSet<String>();
        for (LocalStore.Offer offer : store.pendingEnvelopes(now, 200, null)) {
            ids.add(offer.envelope.messageIdHex());
        }
        return ids;
    }

    private static Set<String> broadcastIds(LocalStore store, long now) {
        Set<String> ids = new HashSet<String>();
        for (String frame : store.pendingBroadcasts(now, 200)) {
            ids.add(RoomLine.decode(frame).messageId());
        }
        return ids;
    }

    private static String repeated(char value, int count) {
        char[] chars = new char[count];
        java.util.Arrays.fill(chars, value);
        return new String(chars);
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
