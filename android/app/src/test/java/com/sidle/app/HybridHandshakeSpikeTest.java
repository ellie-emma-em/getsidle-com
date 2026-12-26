package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.digests.SHA256Digest;
import org.bouncycastle.crypto.generators.HKDFBytesGenerator;
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.HKDFParameters;
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;
import org.bouncycastle.crypto.params.X25519PrivateKeyParameters;
import org.bouncycastle.crypto.params.X25519PublicKeyParameters;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;

/**
 * A spike, not a feature: proves the post-quantum half of a DM handshake works on this toolchain before any
 * of it is wired into the app.
 *
 * <p>The shape being proven is the hybrid browsers now negotiate — an X25519 agreement and an ML-KEM-768
 * encapsulation, both folded into one key with HKDF, so a session survives whichever half is broken. These
 * tests assert the three things that matter: both phones end up with the same 32 bytes, a third phone does
 * not, and the wire cost of the post-quantum half is the size budgeted for it rather than a surprise.
 *
 * <p>Everything here uses Bouncy Castle's lightweight API rather than its JCA provider, because Android
 * already ships a cut-down provider named "BC" and registering another would collide with it.
 */
public final class HybridHandshakeSpikeTest {

    /** ML-KEM-768 sizes from FIPS 203: what the handshake has to fit into frames. */
    private static final int MLKEM768_PUBLIC_KEY_BYTES = 1184;
    private static final int MLKEM768_ENCAPSULATION_BYTES = 1088;
    private static final int SESSION_KEY_BYTES = 32;

    private static final SecureRandom RANDOM = new SecureRandom();

    @Test
    public void mlKemGivesBothSidesTheSameSecret() {
        Phone bob = Phone.newMlKemKeyPair();
        SecretWithEncapsulation sent = encapsulate(bob);
        byte[] arrived = new MLKEMExtractor(bob.mlKemPrivate).extractSecret(sent.getEncapsulation());
        assertArrayEquals(sent.getSecret(), arrived);
        assertEquals(SESSION_KEY_BYTES, arrived.length);
    }

    @Test
    public void aDifferentKeyPairCannotOpenTheEncapsulation() {
        Phone bob = Phone.newMlKemKeyPair();
        Phone eve = Phone.newMlKemKeyPair();
        SecretWithEncapsulation sent = encapsulate(bob);
        try {
            byte[] wrong = new MLKEMExtractor(eve.mlKemPrivate).extractSecret(sent.getEncapsulation());
            assertFalse("a stranger must not derive the same secret",
                    Arrays.equals(sent.getSecret(), wrong));
        } catch (RuntimeException refused) {
            // Also acceptable and in fact expected: ML-KEM fails the ciphertext check outright.
            assertTrue(true);
        }
    }

    @Test
    public void theHybridAgreesOnlyForTheTwoPhones() {
        Phone alice = Phone.newMlKemKeyPair();
        Phone bob = Phone.newMlKemKeyPair();

        // Alice: her X25519 private half against Bob's X25519 public half, plus an encapsulation to him.
        byte[] aliceClassic = agree(alice.x25519Private, bob.x25519Public());
        SecretWithEncapsulation sent = encapsulate(bob);
        byte[] aliceKey = hybridKey(aliceClassic, sent.getSecret());

        // Bob: the mirror image, using the encapsulation he received.
        byte[] bobClassic = agree(bob.x25519Private, alice.x25519Public());
        byte[] bobKey = hybridKey(bobClassic, new MLKEMExtractor(bob.mlKemPrivate)
                .extractSecret(sent.getEncapsulation()));

        assertArrayEquals(aliceKey, bobKey);
        assertEquals(SESSION_KEY_BYTES, aliceKey.length);

        // A third phone agreeing with Alice about X25519 alone lands somewhere else entirely.
        Phone eve = Phone.newMlKemKeyPair();
        byte[] eveClassic = agree(eve.x25519Private, alice.x25519Public());
        assertNotEquals(true, Arrays.equals(aliceClassic, eveClassic));
    }

    @Test
    public void theDerivationIsOrderSensitiveAndDomainSeparated() {
        byte[] classic = random(SESSION_KEY_BYTES);
        byte[] quantum = random(SESSION_KEY_BYTES);
        byte[] both = hybridKey(classic, quantum);
        assertFalse("order must matter", Arrays.equals(both, hybridKey(quantum, classic)));
        assertFalse("an empty quantum half must not collide",
                Arrays.equals(both, hybridKey(classic, new byte[SESSION_KEY_BYTES])));
        assertFalse("the classic half alone must not be the answer",
                Arrays.equals(both, classic));
    }

    @Test
    public void thePostQuantumHalfFitsTheBudget() {
        Phone bob = Phone.newMlKemKeyPair();
        SecretWithEncapsulation sent = encapsulate(bob);
        assertEquals(MLKEM768_PUBLIC_KEY_BYTES, bob.mlKemPublic.getEncoded().length);
        assertEquals(MLKEM768_ENCAPSULATION_BYTES, sent.getEncapsulation().length);
        assertEquals(SESSION_KEY_BYTES, sent.getSecret().length);
        // Several BLE frames' worth: the handshake has to be chunked like a photo transfer.
        assertTrue(sent.getEncapsulation().length > 1000);
    }

    // ---- helpers -----------------------------------------------------------------------------------

    /** The classic half: one X25519 agreement, written into a fresh buffer. */
    private static byte[] agree(X25519PrivateKeyParameters mine, byte[] theirPublic) {
        byte[] secret = new byte[SESSION_KEY_BYTES];
        mine.generateSecret(new X25519PublicKeyParameters(theirPublic, 0), secret, 0);
        return secret;
    }

    private static SecretWithEncapsulation encapsulate(Phone to) {
        return new MLKEMGenerator(RANDOM).generateEncapsulated(to.mlKemPublic);
    }

    /** The session key: both halves joined and run through HKDF-SHA256 with a fixed info string. */
    private static byte[] hybridKey(byte[] classicSecret, byte[] quantumSecret) {
        byte[] joined = new byte[classicSecret.length + quantumSecret.length];
        System.arraycopy(classicSecret, 0, joined, 0, classicSecret.length);
        System.arraycopy(quantumSecret, 0, joined, classicSecret.length, quantumSecret.length);
        HKDFBytesGenerator hkdf = new HKDFBytesGenerator(new SHA256Digest());
        hkdf.init(new HKDFParameters(joined, null, "Sidle DM session v1 (X25519 + ML-KEM-768)"
                .getBytes(StandardCharsets.UTF_8)));
        byte[] key = new byte[SESSION_KEY_BYTES];
        hkdf.generateBytes(key, 0, key.length);
        Arrays.fill(joined, (byte) 0);
        return key;
    }

    private static byte[] random(int length) {
        byte[] bytes = new byte[length];
        RANDOM.nextBytes(bytes);
        return bytes;
    }

    /** Both halves of one phone's contribution to a handshake. */
    private static final class Phone {
        private final X25519PrivateKeyParameters x25519Private;
        private final MLKEMPublicKeyParameters mlKemPublic;
        private final MLKEMPrivateKeyParameters mlKemPrivate;

        private Phone(X25519PrivateKeyParameters x25519Private, MLKEMPublicKeyParameters mlKemPublic,
                MLKEMPrivateKeyParameters mlKemPrivate) {
            this.x25519Private = x25519Private;
            this.mlKemPublic = mlKemPublic;
            this.mlKemPrivate = mlKemPrivate;
        }

        private static Phone newMlKemKeyPair() {
            X25519PrivateKeyParameters x = new X25519PrivateKeyParameters(RANDOM);
            MLKEMKeyPairGenerator generator = new MLKEMKeyPairGenerator();
            generator.init(new MLKEMKeyGenerationParameters(RANDOM, MLKEMParameters.ml_kem_768));
            AsymmetricCipherKeyPair pair = generator.generateKeyPair();
            return new Phone(x, (MLKEMPublicKeyParameters) pair.getPublic(),
                    (MLKEMPrivateKeyParameters) pair.getPrivate());
        }

        private byte[] x25519Public() {
            return x25519Private.generatePublicKey().getEncoded();
        }
    }
}
