package com.sidle.app;

import java.security.SecureRandom;

import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The boundary between Sidle and the phone's own device-bound key.
 *
 * <p>Everything Sidle keeps on disk — the identity's private key, the ML-KEM seed, the message
 * store — is stored sealed by a key the application never handles. On a phone that key lives in
 * Android Keystore and cannot be exported; in a JVM test it is an ordinary in-memory AES key. Both
 * paths run the same sealing code, so the test exercises the real layout rather than a stand-in for
 * it.
 */
interface LocalKeyWrap {

    /** Seals bytes for storage on this device. */
    byte[] seal(byte[] plaintext);

    /** Opens bytes this device sealed. */
    byte[] open(byte[] payload);

    /** A wrapping key held only in memory, for tests and for identities that never touch disk. */
    static LocalKeyWrap software() {
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            return new AesGcm(generator.generateKey());
        } catch (Exception failure) {
            throw new IllegalStateException("AES is required", failure);
        }
    }

    /**
     * AES-256-GCM with a length-prefixed IV.
     *
     * <p>The prefix is one byte, so the reader never assumes a fixed IV size. A keystore-backed key
     * supplies its own random IV and rejects a caller-chosen one; an ordinary key is asked to
     * generate one the same way, which is why one implementation covers both.
     */
    class AesGcm implements LocalKeyWrap {
        private static final SecureRandom RANDOM = new SecureRandom();

        private final SecretKey key;

        AesGcm(SecretKey key) {
            if (key == null) {
                throw new NullPointerException("A wrapping key is required");
            }
            this.key = key;
        }

        @Override
        public byte[] seal(byte[] plaintext) {
            if (plaintext == null) {
                throw new NullPointerException("Nothing to seal");
            }
            try {
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE, key);
                byte[] iv = cipher.getIV();
                if (iv == null || iv.length == 0) {
                    // Defensive: a provider that neither chose nor reported an IV gets one here.
                    byte[] chosen = new byte[12];
                    RANDOM.nextBytes(chosen);
                    cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(128, chosen));
                    iv = chosen;
                }
                if (iv.length > 255) {
                    throw new IllegalStateException("The IV is too long to prefix");
                }
                byte[] ciphertext = cipher.doFinal(plaintext);
                byte[] out = new byte[1 + iv.length + ciphertext.length];
                out[0] = (byte) iv.length;
                System.arraycopy(iv, 0, out, 1, iv.length);
                System.arraycopy(ciphertext, 0, out, 1 + iv.length, ciphertext.length);
                return out;
            } catch (Exception failure) {
                throw new IllegalStateException("Local encryption failed", failure);
            }
        }

        @Override
        public byte[] open(byte[] payload) {
            if (payload == null || payload.length < 1 + 12 + 16) {
                throw new IllegalArgumentException("Encrypted payload is truncated");
            }
            int ivLength = payload[0] & 0xff;
            if (ivLength < 12 || ivLength > 16 || payload.length < 1 + ivLength + 16) {
                throw new IllegalArgumentException("Encrypted payload has a bad IV length");
            }
            try {
                byte[] iv = new byte[ivLength];
                System.arraycopy(payload, 1, iv, 0, ivLength);
                Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
                return cipher.doFinal(payload, 1 + ivLength, payload.length - 1 - ivLength);
            } catch (Exception failure) {
                throw new IllegalStateException("Local decryption failed", failure);
            }
        }
    }
}
