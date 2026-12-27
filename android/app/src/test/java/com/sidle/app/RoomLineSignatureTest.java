package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.RoomLine;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.util.Base64;

/**
 * A room line is one signed copy, and the signature is what makes a room honest.
 *
 * <p>A room has no key of its own, so nothing about a room line is secret: any phone that hears it
 * can read it. What a signature buys is the other half — a relay may drop a line or carry it
 * further, but it cannot change a word of it without the check failing, and it cannot put words in
 * somebody else's mouth.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class RoomLineSignatureTest {

    private static final long T0 = 1_700_000_000_000L;
    private static final String MESSAGE_ID = "fedcba9876543210fedcba9876543210";

    private static KeyPair keys() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"));
        return generator.generateKeyPair();
    }

    private static String sign(byte[] payload, KeyPair pair) throws Exception {
        Signature signer = Signature.getInstance("SHA256withECDSA");
        signer.initSign(pair.getPrivate());
        signer.update(payload);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(signer.sign());
    }

    private static RoomLine signedLine(KeyPair author, String body) throws Exception {
        String id = IdentityVault.sha256Hex(author.getPublic().getEncoded());
        RoomLine draft = RoomLine.draft(GroupId.fromSeed("gate"), MESSAGE_ID, id, T0, body);
        return draft.withSignature(sign(draft.signedBytes(), author));
    }

    @Test
    public void theAuthorSignatureCoversTheWordsAndTheRoom() throws Exception {
        KeyPair author = keys();
        RoomLine line = signedLine(author, "meet at the gate");
        assertTrue("the author's own signature checks out",
                CryptoBox.verify(line.signedBytes(), line.signature(), author.getPublic().getEncoded()));
    }

    @Test
    public void aChangedWordIsRefused() throws Exception {
        KeyPair author = keys();
        RoomLine line = signedLine(author, "meet at the gate");
        String id = IdentityVault.sha256Hex(author.getPublic().getEncoded());
        RoomLine tampered = RoomLine.draft(GroupId.fromSeed("gate"), MESSAGE_ID, id, T0,
                "meet at the bank").withSignature(line.signature());
        assertFalse("a relay that edits the body cannot make the signature fit",
                CryptoBox.verify(tampered.signedBytes(), tampered.signature(),
                        author.getPublic().getEncoded()));
    }

    @Test
    public void aLineCannotBeAttributedToSomebodyElse() throws Exception {
        KeyPair author = keys();
        KeyPair impostor = keys();
        String claimed = IdentityVault.sha256Hex(author.getPublic().getEncoded());
        RoomLine draft = RoomLine.draft(GroupId.fromSeed("gate"), MESSAGE_ID, claimed, T0, "hand over the key");
        RoomLine forged = draft.withSignature(sign(draft.signedBytes(), impostor));
        assertFalse("a signature by another phone does not read as the author's",
                CryptoBox.verify(forged.signedBytes(), forged.signature(),
                        author.getPublic().getEncoded()));
        assertTrue("it only fits the key that made it",
                CryptoBox.verify(forged.signedBytes(), forged.signature(),
                        impostor.getPublic().getEncoded()));
    }

    @Test
    public void aCarrierMayLowerTheCountAndChangeNothingElse() throws Exception {
        KeyPair author = keys();
        RoomLine line = signedLine(author, "gate, nine");
        RoomLine carried = line.withTtl(FloodPolicy.nextTtl(line.ttl()));
        assertEquals(RoomLine.START_TTL, line.ttl());
        assertTrue("a relay passes on one fewer forward", carried.ttl() < line.ttl());
        assertTrue("and the line it passes on is still the author's",
                CryptoBox.verify(carried.signedBytes(), carried.signature(),
                        author.getPublic().getEncoded()));
        assertEquals("the words travel unchanged", line.body(), carried.body());
    }

    @Test
    public void aCopyThatWasReEncodedStillVerifies() throws Exception {
        KeyPair author = keys();
        RoomLine line = signedLine(author, "a|b,c|d \u00e9");
        RoomLine decoded = RoomLine.decode(line.encode());
        assertTrue("the wire format keeps the bytes that were signed",
                CryptoBox.verify(decoded.signedBytes(), decoded.signature(),
                        author.getPublic().getEncoded()));
        assertEquals(line, decoded);
    }
}
