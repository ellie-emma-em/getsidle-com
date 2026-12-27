package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.util.Base64;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.PrivateMessage;

import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.InputStream;
import java.util.Arrays;
import java.util.Properties;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class HybridCryptoTest {
    private static final long NOW = 1_800_000_000_000L;

    @Test
    public void nistAcvpKeyGenerationEncapsulationAndDecapsulation() throws Exception {
        Properties vectors = new Properties();
        try (InputStream input = getClass().getResourceAsStream("mlkem768-acvp.properties")) {
            if (input == null) {
                fail("Missing pinned NIST ACVP resource");
            }
            vectors.load(input);
        }
        byte[] d = hex(vectors.getProperty("keyGen.d"));
        byte[] z = hex(vectors.getProperty("keyGen.z"));
        byte[] seed = new byte[64];
        System.arraycopy(d, 0, seed, 0, 32);
        System.arraycopy(z, 0, seed, 32, 32);
        HybridKem.KeyPair generated = HybridKem.fromSeed(seed);
        assertArrayEquals(hex(vectors.getProperty("keyGen.ek")), generated.publicKey());
        assertArrayEquals(seed, generated.seed());

        MLKEMPublicKeyParameters publicKey = new MLKEMPublicKeyParameters(
                MLKEMParameters.ml_kem_768, hex(vectors.getProperty("encapsulation.ek")));
        SecretWithEncapsulation encapsulated = MLKEMGenerator.internalGenerateEncapsulated(
                publicKey, hex(vectors.getProperty("encapsulation.m")));
        assertArrayEquals(hex(vectors.getProperty("encapsulation.c")),
                encapsulated.getEncapsulation());
        assertArrayEquals(hex(vectors.getProperty("encapsulation.k")), encapsulated.getSecret());

        MLKEMPrivateKeyParameters expanded = new MLKEMPrivateKeyParameters(
                MLKEMParameters.ml_kem_768, hex(vectors.getProperty("decapsulation.dk")));
        assertArrayEquals(hex(vectors.getProperty("decapsulation.k")),
                new MLKEMExtractor(expanded).extractSecret(
                        hex(vectors.getProperty("decapsulation.c"))));
    }

    @Test
    public void hybridRoundTripUsesFreshCiphertextsAndHasNoClassicalFallback() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        Envelope first = CryptoBox.sealDirect("hybrid hello", recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);
        Envelope second = CryptoBox.sealDirect("hybrid hello", recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);
        assertEquals(Envelope.HYBRID_VERSION, first.version());
        assertNotEquals(first.toWire(), second.toWire());
        assertEquals("hybrid hello", CryptoBox.open(first, recipient, NOW).text());
        assertEquals("hybrid hello", CryptoBox.open(second, recipient, NOW).text());
        assertTrue(CryptoBox.verifyForRelay(first, NOW));

        assertThrows(IllegalStateException.class, () -> CryptoBox.sealDirect("no fallback",
                recipient.publicKeyBytes(), null, sender, NOW));
        assertThrows(IllegalStateException.class, () -> CryptoBox.sealDirect("no fallback",
                recipient.publicKeyBytes(), new byte[HybridKem.PUBLIC_BYTES - 1], sender, NOW));
    }

    @Test
    public void directTypePrefixPreventsPrivatePayloadCollision() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        String roomId = "0123456789abcdef0123456789abcdef";
        String collision = PrivateMessage.encode(roomId, "not actually a room message");
        Envelope direct = CryptoBox.sealDirect(collision, recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);
        CryptoBox.Opened opened = CryptoBox.open(direct, recipient, NOW);
        assertEquals(collision, opened.text());
        assertTrue(opened.isDirectText());
        // LocalStore uses the authenticated type bit, not the user's M|1|-looking body, to route it.
        assertTrue(PrivateMessage.looksLike(opened.text()));

        Envelope classical = CryptoBox.sealV1("D|1|historical plain text",
                recipient.publicKeyBytes(), sender, NOW);
        assertEquals("D|1|historical plain text",
                CryptoBox.open(classical, recipient, NOW).text());
    }

    @Test
    public void authenticatedTamperingAndWrongRecipientsAlwaysFailClosed() {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        IdentityVault wrongRecipient = phone();
        Envelope original = CryptoBox.seal("authenticated plaintext", recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);

        byte[] kemCiphertext = original.kemCiphertext();
        kemCiphertext[117] ^= 1;
        Envelope resignedBadKem = resign(original, sender, kemCiphertext,
                original.kemKeyId(), original.iv(), original.ciphertext());
        assertTrue(CryptoBox.verifyEnvelopeSignature(resignedBadKem));
        // ML-KEM implicit rejection returns a secret; AES-GCM must still reject the envelope.
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(resignedBadKem, recipient, NOW));

        byte[] aesCiphertext = original.ciphertext();
        aesCiphertext[aesCiphertext.length - 1] ^= 1;
        Envelope resignedBadAes = resign(original, sender, original.kemCiphertext(),
                original.kemKeyId(), original.iv(), aesCiphertext);
        assertTrue(CryptoBox.verifyEnvelopeSignature(resignedBadAes));
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(resignedBadAes, recipient, NOW));

        byte[] iv = original.iv();
        iv[3] ^= 1;
        Envelope resignedBadIv = resign(original, sender, original.kemCiphertext(),
                original.kemKeyId(), iv, original.ciphertext());
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(resignedBadIv, recipient, NOW));

        byte[] unknownKeyId = original.kemKeyId();
        unknownKeyId[0] ^= 1;
        Envelope resignedUnknownKey = resign(original, sender, original.kemCiphertext(),
                unknownKeyId, original.iv(), original.ciphertext());
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(resignedUnknownKey, recipient, NOW));

        byte[] signature = original.signature();
        signature[signature.length - 1] ^= 1;
        Envelope badSignature = new Envelope(original.version(), original.createdAtMillis(),
                original.expiresAtMillis(), original.messageId(), original.senderId(),
                original.recipientId(), original.senderPublicKey(), original.ephemeralPublicKey(),
                original.kemKeyId(), original.kemCiphertext(), original.iv(),
                original.ciphertext(), signature);
        assertFalse(CryptoBox.verifyForRelay(badSignature, NOW));
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(badSignature, recipient, NOW));
        assertThrows(CryptoBox.CryptoException.class,
                () -> CryptoBox.open(original, wrongRecipient, NOW));
    }

    @Test
    public void directBodyLimitIsCheckedBeforeTypePrefix() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        char[] chars = new char[PrivateMessage.MAX_TEXT_BYTES];
        Arrays.fill(chars, 'x');
        String maximum = new String(chars);
        Envelope direct = CryptoBox.sealDirect(maximum, recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);
        assertEquals(maximum, CryptoBox.open(direct, recipient, NOW).text());
        assertThrows(IllegalArgumentException.class, () -> CryptoBox.sealDirect(maximum + "x",
                recipient.publicKeyBytes(), recipient.kemPublicKeyBytes(), sender, NOW));
    }

    @Test
    public void privateBodyLimitIsEightKibBeforeBase64Expansion() throws Exception {
        IdentityVault sender = phone();
        IdentityVault recipient = phone();
        String roomId = "0123456789abcdef0123456789abcdef";
        char[] chars = new char[PrivateMessage.MAX_TEXT_BYTES];
        Arrays.fill(chars, 'x');
        String maximum = new String(chars);
        String encoded = PrivateMessage.encode(roomId, maximum);
        assertTrue(encoded.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 8 * 1024);
        Envelope envelope = CryptoBox.seal(encoded, recipient.publicKeyBytes(),
                recipient.kemPublicKeyBytes(), sender, NOW);
        assertEquals(maximum, PrivateMessage.decode(
                CryptoBox.open(envelope, recipient, NOW).text()).text());
        assertThrows(IllegalArgumentException.class,
                () -> PrivateMessage.encode(roomId, maximum + "x"));
    }

    @Test
    public void malformedModulusAndSeedAreRejected() {
        String identityId = new String(new char[64]).replace('\0', '0');
        byte[] invalidModulus = new byte[HybridKem.PUBLIC_BYTES];
        Arrays.fill(invalidModulus, (byte) 0xff);
        assertThrows(IllegalArgumentException.class,
                () -> HybridKem.keyId(identityId, invalidModulus));
        assertThrows(IllegalArgumentException.class,
                () -> HybridKem.fromSeed(new byte[HybridKem.SEED_BYTES - 1]));
    }

    private static Envelope resign(Envelope original, IdentityVault sender, byte[] kemCiphertext,
                                   byte[] kemKeyId, byte[] iv, byte[] ciphertext) {
        Envelope draft = new Envelope(original.version(), original.createdAtMillis(),
                original.expiresAtMillis(), original.messageId(), original.senderId(),
                original.recipientId(), original.senderPublicKey(), original.ephemeralPublicKey(),
                kemKeyId, kemCiphertext, iv, ciphertext, new byte[]{1});
        byte[] signature = Base64.decode(CryptoBox.sign(draft.signedBytes(), sender),
                Base64.NO_WRAP | Base64.URL_SAFE | Base64.NO_PADDING);
        return new Envelope(original.version(), original.createdAtMillis(),
                original.expiresAtMillis(), original.messageId(), original.senderId(),
                original.recipientId(), original.senderPublicKey(), original.ephemeralPublicKey(),
                kemKeyId, kemCiphertext, iv, ciphertext, signature);
    }

    private static IdentityVault phone() {
        try {
            java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("EC");
            generator.initialize(new java.security.spec.ECGenParameterSpec("secp256r1"));
            return new IdentityVault(generator.generateKeyPair());
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static byte[] hex(String value) {
        return CryptoBox.hexToBytes(value);
    }

    private static void assertThrows(Class<? extends Throwable> expected, ThrowingRunnable action) {
        try {
            action.run();
            fail("Expected " + expected.getSimpleName());
        } catch (Throwable failure) {
            if (!expected.isInstance(failure)) {
                throw new AssertionError("Unexpected exception", failure);
            }
        }
    }

    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
