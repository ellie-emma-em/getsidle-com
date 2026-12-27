package com.sidle.app;

import org.bouncycastle.crypto.AsymmetricCipherKeyPair;
import org.bouncycastle.crypto.SecretWithEncapsulation;
import org.bouncycastle.crypto.generators.MLKEMKeyPairGenerator;
import org.bouncycastle.crypto.kems.MLKEMExtractor;
import org.bouncycastle.crypto.kems.MLKEMGenerator;
import org.bouncycastle.crypto.params.MLKEMKeyGenerationParameters;
import org.bouncycastle.crypto.params.MLKEMParameters;
import org.bouncycastle.crypto.params.MLKEMPrivateKeyParameters;
import org.bouncycastle.crypto.params.MLKEMPublicKeyParameters;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;

/** Android adapter for the standardized ML-KEM-768 primitive; no JCA provider is registered. */
final class HybridKem {
    static final int PUBLIC_BYTES = 1184;
    static final int CIPHERTEXT_BYTES = 1088;
    static final int SECRET_BYTES = 32;
    static final int SEED_BYTES = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private HybridKem() {
    }

    static KeyPair generate() {
        MLKEMKeyPairGenerator generator = new MLKEMKeyPairGenerator();
        generator.init(new MLKEMKeyGenerationParameters(RANDOM, MLKEMParameters.ml_kem_768));
        AsymmetricCipherKeyPair generated = generator.generateKeyPair();
        return new KeyPair((MLKEMPrivateKeyParameters) generated.getPrivate());
    }

    static KeyPair fromSeed(byte[] seed) {
        if (seed == null || seed.length != SEED_BYTES) {
            throw new IllegalArgumentException("ML-KEM seed must be 64 bytes");
        }
        return new KeyPair(new MLKEMPrivateKeyParameters(
                MLKEMParameters.ml_kem_768, seed.clone()));
    }

    static Encapsulation encapsulate(byte[] publicKey) {
        MLKEMPublicKeyParameters key = publicKey(publicKey);
        SecretWithEncapsulation generated = new MLKEMGenerator(RANDOM).generateEncapsulated(key);
        return new Encapsulation(generated.getEncapsulation(), generated.getSecret());
    }

    static byte[] decapsulate(KeyPair recipient, byte[] ciphertext) {
        if (recipient == null || ciphertext == null || ciphertext.length != CIPHERTEXT_BYTES) {
            throw new IllegalArgumentException("Invalid ML-KEM ciphertext");
        }
        return new MLKEMExtractor(recipient.privateKey).extractSecret(ciphertext.clone());
    }

    static byte[] keyId(String identityId, byte[] publicKey) {
        // Constructing the parameter object performs FIPS 203's modulus check as well as the
        // exact-length check. An invalid key must never be persisted as an authenticated profile.
        byte[] key = publicKey(publicKey).getEncoded();
        byte[] domain = "Sidle ML-KEM key id v1\0".getBytes(StandardCharsets.US_ASCII);
        byte[] identity = CryptoBox.hexToBytes(identityId);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(domain);
            digest.update(identity);
            return digest.digest(key);
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    private static MLKEMPublicKeyParameters publicKey(byte[] encoded) {
        return new MLKEMPublicKeyParameters(MLKEMParameters.ml_kem_768, checkedPublicKey(encoded));
    }

    private static byte[] checkedPublicKey(byte[] encoded) {
        if (encoded == null || encoded.length != PUBLIC_BYTES) {
            throw new IllegalArgumentException("ML-KEM-768 public key must be 1184 bytes");
        }
        return encoded.clone();
    }

    static final class KeyPair {
        private final MLKEMPrivateKeyParameters privateKey;
        private final byte[] publicKey;

        private KeyPair(MLKEMPrivateKeyParameters privateKey) {
            this.privateKey = privateKey;
            this.publicKey = privateKey.getPublicKeyParameters().getEncoded();
            if (publicKey.length != PUBLIC_BYTES) {
                throw new IllegalStateException("Unexpected ML-KEM public-key size");
            }
        }

        byte[] publicKey() {
            return publicKey.clone();
        }

        byte[] seed() {
            byte[] seed = privateKey.getSeed();
            if (seed == null || seed.length != SEED_BYTES) {
                throw new IllegalStateException("ML-KEM seed is unavailable");
            }
            return seed.clone();
        }
    }

    static final class Encapsulation {
        private final byte[] ciphertext;
        private final byte[] secret;

        private Encapsulation(byte[] ciphertext, byte[] secret) {
            if (ciphertext.length != CIPHERTEXT_BYTES || secret.length != SECRET_BYTES) {
                throw new IllegalStateException("Unexpected ML-KEM encapsulation size");
            }
            this.ciphertext = ciphertext.clone();
            this.secret = secret.clone();
        }

        byte[] ciphertext() {
            return ciphertext.clone();
        }

        byte[] takeSecret() {
            byte[] result = secret.clone();
            Arrays.fill(secret, (byte) 0);
            return result;
        }
    }
}
