package com.sidle.app;

import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;

import java.security.KeyStore;

import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;

/**
 * The Android Keystore adapter for {@link LocalKeyWrap}.
 *
 * <p>The key is created non-exportable, so sealing and opening are the only operations that exist
 * for it. A few vendor TEEs refuse 256-bit GCM wrapping keys while accepting 128-bit ones, so the
 * adapter degrades rather than leaving the phone unable to start.
 */
final class KeystoreKeyWrap extends LocalKeyWrap.AesGcm {
    private static final String KEYSTORE = "AndroidKeyStore";

    private KeystoreKeyWrap(SecretKey key) {
        super(key);
    }

    static KeystoreKeyWrap forAlias(String alias) {
        if (alias == null || alias.isEmpty()) {
            throw new IllegalArgumentException("A keystore alias is required");
        }
        return new KeystoreKeyWrap(getOrCreate(alias));
    }

    private static SecretKey getOrCreate(String alias) {
        KeyStore keyStore;
        try {
            keyStore = KeyStore.getInstance(KEYSTORE);
            keyStore.load(null);
            if (keyStore.containsAlias(alias)) {
                return (SecretKey) keyStore.getKey(alias, null);
            }
        } catch (Exception failure) {
            throw new IllegalStateException(
                    "Android Keystore is unavailable: " + IdentityVault.describe(failure), failure);
        }
        Exception firstFailure = null;
        for (int bits : new int[]{256, 128}) {
            try {
                return create(bits, alias);
            } catch (Exception failure) {
                if (firstFailure == null) {
                    firstFailure = failure;
                }
                try {
                    keyStore.deleteEntry(alias);
                } catch (Exception ignored) {
                    // A half-created alias is harmless; the next attempt reports again if it is not.
                }
            }
        }
        throw new IllegalStateException("Android Keystore refused a wrapping key: "
                + IdentityVault.describe(firstFailure), firstFailure);
    }

    private static SecretKey create(int bits, String alias) throws Exception {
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
}
