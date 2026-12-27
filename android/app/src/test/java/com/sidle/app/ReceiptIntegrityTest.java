package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.util.Base64;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomFrame;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.List;

/**
 * What a receipt is allowed to mean, and how long this phone keeps owing one.
 *
 * <p>A receipt says "the envelope with this id reached this phone". Three things have to be true
 * for that sentence to be worth anything, and each is a separate case here: the id has to be tied
 * to the bytes that were actually opened, a control frame has to be judged by the controller
 * before it is answered for, and a receipt that has not been sent yet has to survive the app being
 * closed. Failures in any of the three are silent on the wire and only visible from the inside,
 * which is why they are pinned here rather than through a radio.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class ReceiptIntegrityTest {
    private static final long NOW = 1_700_000_000_000L;

    @Test
    public void aRepeatUnderAKnownIdEarnsAReceiptOnlyForBytesThisPhoneOpened() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipientVault = phone();
        LocalStore recipient = store("receipt-binding", recipientVault);

        Envelope accepted = CryptoBox.seal("the words that arrived",
                recipientVault.publicKeyBytes(), recipientVault.kemPublicKeyBytes(), sender, NOW);
        LocalStore.Received first = recipient.receiveEnvelope(accepted, NOW,
                FloodPolicy.MAX_HOPS);
        assertEquals("the envelope opened as a message", LocalStore.Received.MESSAGE, first.kind);
        assertEquals("so a receipt is owed", 1, recipient.takeAcknowledgements(NOW, 10).size());

        // The accepted bytes offered again keep the receipt alive, which is the point of repeating
        // it: a lost receipt heals on the next offer rather than leaving a queue entry to expire.
        LocalStore.Received again = recipient.receiveEnvelope(accepted, NOW + 130_000L,
                FloodPolicy.MAX_HOPS);
        assertEquals(LocalStore.Received.DUPLICATE, again.kind);
        assertEquals("the same bytes are still worth repeating a receipt for",
                1, recipient.takeAcknowledgements(NOW + 130_000L, 10).size());

        // The same id over different bytes neither earns a receipt nor renews the one this phone
        // still owes for the accepted bytes, so that receipt runs out of life instead of being
        // extended by a sender that re-signed its own id.
        Envelope rebound = rebind(accepted, sender);
        LocalStore.Received conflicted = recipient.receiveEnvelope(rebound, NOW + 260_000L,
                FloodPolicy.MAX_HOPS);
        assertEquals("the id is known, so it is a duplicate", LocalStore.Received.DUPLICATE,
                conflicted.kind);
        assertTrue("an id already seen cannot answer for bytes this phone never opened",
                recipient.takeAcknowledgements(NOW + 260_000L, 10).isEmpty());
    }

    @Test
    public void aSeenIdFromBeforeTheBindingExistedCannotEarnAReceipt() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipientVault = phone();
        String namespace = "receipt-legacy-seen";
        Envelope crafted = CryptoBox.seal("bytes written against a legacy entry",
                recipientVault.publicKeyBytes(), recipientVault.kemPublicKeyBytes(), sender, NOW);
        // What a build without envelope bindings wrote down: the ids, and nothing else.
        writeLegacySeen(namespace, recipientVault, crafted.messageIdHex());
        LocalStore recipient = store(namespace, recipientVault);

        LocalStore.Received received = recipient.receiveEnvelope(rebind(crafted, sender), NOW,
                FloodPolicy.MAX_HOPS);
        assertEquals(LocalStore.Received.DUPLICATE, received.kind);
        assertTrue("an id with no binding fails closed rather than being vouched for",
                recipient.takeAcknowledgements(NOW, 10).isEmpty());
    }

    @Test
    public void aMembershipControlIsAcknowledgedOnlyOnceItIsAccepted() throws Exception {
        IdentityVault inviter = phone();
        IdentityVault thisPhone = phone();
        LocalStore store = store("control-acceptance", thisPhone);
        GroupId room = GroupId.fromSeed("control-acceptance-room");
        Envelope invitation = CryptoBox.seal(RoomFrame.invite(room, "Just us", NOW).encode(),
                thisPhone.publicKeyBytes(), thisPhone.kemPublicKeyBytes(), inviter, NOW);

        LocalStore.Received received = store.receiveEnvelope(invitation, NOW,
                FloodPolicy.MAX_HOPS);
        assertEquals(LocalStore.Received.FRAME, received.kind);
        assertTrue("storage cannot answer for a control it has not judged",
                store.takeAcknowledgements(NOW, 10).isEmpty());
        assertEquals("and an unjudged control is not suppressed either", LocalStore.Received.FRAME,
                store.receiveEnvelope(invitation, NOW, FloodPolicy.MAX_HOPS).kind);

        store.acceptControl(invitation, NOW);
        assertEquals("an accepted control is answered for", 1,
                store.takeAcknowledgements(NOW, 10).size());
        assertEquals("and only then does it become a replay", LocalStore.Received.DUPLICATE,
                store.receiveEnvelope(invitation, NOW, FloodPolicy.MAX_HOPS).kind);
    }

    @Test
    public void anOwedReceiptSurvivesAnOrdinaryReload() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipientVault = phone();
        LocalStore store = store("receipt-reload", recipientVault);
        Envelope envelope = CryptoBox.seal("still owed an answer to",
                recipientVault.publicKeyBytes(), recipientVault.kemPublicKeyBytes(), sender, NOW);
        store.receiveEnvelope(envelope, NOW, FloodPolicy.MAX_HOPS);

        LocalStore reopened = store("receipt-reload", recipientVault);
        List<String> owed = reopened.takeAcknowledgements(NOW, 10);
        assertEquals("a receipt owed a moment ago is still owed after a restart", 1, owed.size());
        assertTrue("and it still names the envelope it belongs to",
                owed.get(0).contains(envelope.messageIdHex()));

        assertEquals("a receipt already sent is not owed again", 1,
                reopened.takeAcknowledgements(NOW, 10).size());
        assertFalse("a receipt older than its lifetime is not resurrected",
                reopened.takeAcknowledgements(NOW + 120_001L, 10).size() > 0);
    }

    /** A receipt older than its lifetime was dropped before the restart, so it stays dropped. */
    @Test
    public void anExpiredReceiptIsNotRestoredByAReload() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipientVault = phone();
        LocalStore store = store("receipt-expiry-reload", recipientVault);
        Envelope envelope = CryptoBox.seal("too old to answer for",
                recipientVault.publicKeyBytes(), recipientVault.kemPublicKeyBytes(), sender, NOW);
        store.receiveEnvelope(envelope, NOW, FloodPolicy.MAX_HOPS);
        assertTrue(store.takeAcknowledgements(NOW + 120_001L, 10).isEmpty());

        LocalStore reopened = store("receipt-expiry-reload", recipientVault);
        assertTrue(reopened.takeAcknowledgements(NOW + 120_001L, 10).isEmpty());
        assertTrue(reopened.takeAcknowledgements(NOW, 10).isEmpty());
    }

    /**
     * The same header, a different body, signed all over again by the same sender: everything
     * about it is valid except that it is not the envelope this phone already has.
     */
    private static Envelope rebind(Envelope source, IdentityVault sender) throws Exception {
        byte[] iv = new byte[12];
        byte[] ciphertext = new byte[source.ciphertext().length];
        for (int i = 0; i < iv.length; i++) {
            iv[i] = (byte) (0xA0 + i);
            ciphertext[i] = (byte) (0x5A + i);
        }
        Envelope draft = new Envelope(Envelope.HYBRID_VERSION, source.createdAtMillis(),
                source.expiresAtMillis(), source.messageId(), source.senderId(),
                source.recipientId(), source.senderPublicKey(), source.ephemeralPublicKey(),
                source.kemKeyId(), source.kemCiphertext(), iv, ciphertext, new byte[]{1});
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(sender.privateKey());
        signer.update(draft.signedBytes());
        return new Envelope(Envelope.HYBRID_VERSION, source.createdAtMillis(),
                source.expiresAtMillis(), source.messageId(), source.senderId(),
                source.recipientId(), source.senderPublicKey(), source.ephemeralPublicKey(),
                source.kemKeyId(), source.kemCiphertext(), iv, ciphertext, signer.sign());
    }

    /** Writes the state blob an older build produced: a list of seen ids and nothing beside it. */
    private static void writeLegacySeen(String namespace, IdentityVault vault, String id)
            throws Exception {
        JSONArray seen = new JSONArray();
        seen.put(id);
        JSONObject root = new JSONObject();
        root.put("seen", seen);
        byte[] encrypted = vault.encryptLocal(root.toString().getBytes(StandardCharsets.UTF_8));
        RuntimeEnvironment.getApplication().getApplicationContext()
                .getSharedPreferences("sidle.state." + namespace, Context.MODE_PRIVATE)
                .edit()
                .putString("state.blob", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .commit();
    }

    private static LocalStore store(String namespace, IdentityVault vault) {
        return new LocalStore(RuntimeEnvironment.getApplication(), vault, namespace);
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
