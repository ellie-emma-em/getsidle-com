package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import com.sidle.protocol.core.Identity;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Owns the installation's P-256 key pair and all Android Keystore operations.
 *
 * The private key is generated in software (so P-256 ECDH is available from API 26), then
 * persisted encrypted with a non-exportable AES-GCM key held by Android Keystore. Public keys
 * and identity hashes are the only values ever put on the mesh.
 */
public final class IdentityVault {
    private static final String PREFS = "sidle.vault";
    private static final String PREF_PRIVATE = "private_key";
    private static final String PREF_PUBLIC = "public_key";
    private static final String KEYSTORE = "AndroidKeyStore";
    private static final String WRAP_ALIAS = "sidle.local.wrap.v1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final String wrapAlias;
    private final SharedPreferences preferences;
    private final SecretKey wrapKey;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;
    private final byte[] publicKeyBytes;
    private final String identityHash;
    private final Identity identity;

    public static IdentityVault load(Context context) {
        return load(context, "");
    }

    /**
     * A second identity, kept apart from the first.
     *
     * <p>The namespace suffixes both the preferences file and the keystore alias, so two of these
     * in one process are two phones: separate keys, separate hashes, separate stores. Production
     * passes {@code ""} and is unchanged; the on-device self-test passes a name per simulated phone.
     */
    public static IdentityVault load(Context context, String namespace) {
        return new IdentityVault(context.getApplicationContext(), namespace);
    }

    private IdentityVault(Context context, String namespace) {
        String suffix = namespace == null || namespace.isEmpty() ? "" : "." + namespace;
        this.wrapAlias = WRAP_ALIAS + suffix;
        preferences = context.getSharedPreferences(PREFS + suffix, Context.MODE_PRIVATE);
        wrapKey = getOrCreateWrapKey();
        String storedPublic = preferences.getString(PREF_PUBLIC, null);
        String storedPrivate = preferences.getString(PREF_PRIVATE, null);
        boolean firstRun = storedPublic == null || storedPrivate == null;
        try {
            KeyFactory factory = KeyFactory.getInstance("EC");
            if (firstRun) {
                KeyPair pair = generateKeyPair();
                publicKey = pair.getPublic();
                privateKey = pair.getPrivate();
                publicKeyBytes = publicKey.getEncoded();
                // Both values are produced before the write, so a failure here leaves no half state.
                String encodedPublic = Base64.encodeToString(publicKeyBytes, Base64.NO_WRAP);
                String encodedPrivate = Base64.encodeToString(
                        encryptLocal(privateKey.getEncoded()), Base64.NO_WRAP);
                preferences.edit()
                        .putString(PREF_PUBLIC, encodedPublic)
                        .putString(PREF_PRIVATE, encodedPrivate)
                        .apply();
            } else {
                publicKeyBytes = Base64.decode(storedPublic, Base64.NO_WRAP);
                publicKey = factory.generatePublic(new X509EncodedKeySpec(publicKeyBytes));
                byte[] encrypted = Base64.decode(storedPrivate, Base64.NO_WRAP);
                privateKey = factory.generatePrivate(
                        new PKCS8EncodedKeySpec(decryptLocal(encrypted)));
            }
            identityHash = sha256Hex(publicKeyBytes);
            identity = Identity.fromIdentityHash(identityHash);
        } catch (Exception failure) {
            throw new IllegalStateException((firstRun
                    ? "A new Sidle identity could not be created on this phone: "
                    : "The stored Sidle identity could not be read back: ")
                    + describe(failure), failure);
        }
    }

    /**
     * An identity held entirely in memory, for JVM tests: no keystore and no preferences, so two
     * phones can be stood up without a device. Signing, agreement and local encryption are the real
     * ones — only where the keys live differs. A phone's identity always comes from {@link #load}.
     */
    IdentityVault(KeyPair pair) {
        if (pair == null) {
            throw new NullPointerException("An identity needs a key pair");
        }
        this.wrapAlias = "";
        this.preferences = null;
        try {
            KeyGenerator generator = KeyGenerator.getInstance("AES");
            generator.init(256);
            this.wrapKey = generator.generateKey();
        } catch (Exception failure) {
            throw new IllegalStateException("AES is required", failure);
        }
        this.privateKey = pair.getPrivate();
        this.publicKey = pair.getPublic();
        this.publicKeyBytes = publicKey.getEncoded();
        this.identityHash = sha256Hex(publicKeyBytes);
        this.identity = Identity.fromIdentityHash(identityHash);
    }

    /** Flattens a failure's cause chain so the fatal screen and the log name the real cause. */
    static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth < 4) {
            if (depth > 0) {
                text.append(" <- ");
            }
            text.append(current.getClass().getSimpleName());
            String message = current.getMessage();
            if (message != null && !message.isEmpty()) {
                text.append(": ").append(message);
            }
            current = current.getCause();
            depth++;
        }
        return text.toString();
    }

    public Identity identity() {
        return identity;
    }

    public String identityHash() {
        return identityHash;
    }

    public String shortId() {
        return identityHash.substring(0, 8);
    }

    public byte[] publicKeyBytes() {
        return publicKeyBytes.clone();
    }

    public PublicKey publicKey() {
        return publicKey;
    }

    public byte[] sign(byte[] data) {
        try {
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initSign(privateKey);
            signature.update(data);
            return signature.sign();
        } catch (Exception failure) {
            throw new IllegalStateException("Signing failed", failure);
        }
    }

    public boolean verify(byte[] publicKeyBytes, byte[] data, byte[] signatureBytes) {
        try {
            PublicKey key = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(publicKeyBytes));
            Signature signature = Signature.getInstance("SHA256withECDSA");
            signature.initVerify(key);
            signature.update(data);
            return signature.verify(signatureBytes);
        } catch (Exception failure) {
            return false;
        }
    }

    public byte[] agree(PrivateKey mine, PublicKey theirs) {
        try {
            KeyAgreement agreement = KeyAgreement.getInstance("ECDH");
            agreement.init(mine);
            agreement.doPhase(theirs, true);
            return agreement.generateSecret();
        } catch (Exception failure) {
            throw new IllegalStateException("Key agreement failed", failure);
        }
    }

    public PrivateKey privateKey() {
        return privateKey;
    }

    public byte[] encryptLocal(byte[] plaintext) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            // The wrapping key is created with setRandomizedEncryptionRequired(true), so Android
            // Keystore generates the IV itself and rejects any caller-supplied one on encrypt.
            // Asking it to choose and then reading getIV() is the only portable sequence.
            cipher.init(Cipher.ENCRYPT_MODE, wrapKey);
            byte[] iv = cipher.getIV();
            if (iv == null || iv.length == 0) {
                throw new IllegalStateException("Android Keystore did not supply an IV");
            }
            byte[] ciphertext = cipher.doFinal(plaintext);
            // Layout is length-prefixed so the reader never assumes a fixed GCM IV size.
            byte[] out = new byte[1 + iv.length + ciphertext.length];
            out[0] = (byte) iv.length;
            System.arraycopy(iv, 0, out, 1, iv.length);
            System.arraycopy(ciphertext, 0, out, 1 + iv.length, ciphertext.length);
            return out;
        } catch (Exception failure) {
            throw new IllegalStateException("Local encryption failed", failure);
        }
    }

    public byte[] decryptLocal(byte[] payload) {
        try {
            if (payload.length < 1 + 12 + 16) {
                throw new IllegalArgumentException("Encrypted payload is truncated");
            }
            int ivLength = payload[0] & 0xff;
            if (ivLength < 12 || ivLength > 16 || payload.length < 1 + ivLength + 16) {
                throw new IllegalArgumentException("Encrypted payload has a bad IV length");
            }
            byte[] iv = new byte[ivLength];
            System.arraycopy(payload, 1, iv, 0, ivLength);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, wrapKey, new GCMParameterSpec(128, iv));
            return cipher.doFinal(payload, 1 + ivLength, payload.length - 1 - ivLength);
        } catch (Exception failure) {
            throw new IllegalStateException("Local decryption failed", failure);
        }
    }

    private SecretKey getOrCreateWrapKey() {
        KeyStore keyStore;
        try {
            keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(wrapAlias)) {
                return (SecretKey) keyStore.getKey(wrapAlias, null);
            }
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "Android Keystore is unavailable: " + describe(failure), failure);
        }
        // A few vendor TEEs refuse 256-bit GCM wrapping keys while accepting 128-bit ones. Both
        // sizes are unextractable, and 128-bit is beyond brute force for the only threat this key
        // faces, so degrade rather than leaving the phone unable to start.
        Exception firstFailure = null;
        for (int bits : new int[]{256, 128}) {
            try {
                return createWrapKey(bits, wrapAlias);
            } catch (Exception failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                }
                try {
                    keyStore.deleteEntry(wrapAlias);
                } catch (Exception ignored) {
                    // A half-created alias is harmless; the next attempt reports again if it is not.
                }
            }
        }
        throw new IllegalStateException(
                "Android Keystore refused a wrapping key: " + describe(firstFailure), firstFailure);
    }

    private static SecretKey createWrapKey(int bits, String alias) throws Exception {
        KeyGenerator generator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES, KEYSTORE);
        generator.init(new KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(bits)
                .setRandomizedEncryptionRequired(true)
                .build());
        return generator.generateKey();
    }

    private static KeyPair generateKeyPair() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
        generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
        return generator.generateKeyPair();
    }

    public static String sha256Hex(byte[] value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value);
            char[] hex = new char[digest.length * 2];
            final char[] alphabet = "0123456789abcdef".toCharArray();
            for (int i = 0; i < digest.length; i++) {
                int unsigned = digest[i] & 0xff;
                hex[i * 2] = alphabet[unsigned >>> 4];
                hex[i * 2 + 1] = alphabet[unsigned & 0x0f];
            }
            return new String(hex);
        } catch (Exception impossible) {
            throw new IllegalStateException("SHA-256 is required", impossible);
        }
    }

    public static byte[] utf8(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
