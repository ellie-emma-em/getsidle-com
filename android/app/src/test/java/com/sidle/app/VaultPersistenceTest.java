package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Arrays;

/**
 * What a phone must do with its stored identity between launches.
 *
 * <p>This runs the real sealing, persistence and reload path with an injected wrapping key, which is
 * the only piece Android Keystore would otherwise contribute. The questions are the ones a restart
 * asks: is it still me, can anybody else read it, and does damaged material stop the app instead of
 * quietly handing out a new identity that nobody has met.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class VaultPersistenceTest {
    private static final String PREF_PRIVATE = "private_key";
    private static final String PREF_PUBLIC = "public_key";
    private static final String PREF_KEM_PRIVATE = "kem_private_key_v1";
    private static final String PREF_KEM_PUBLIC = "kem_public_key_v1";

    @Test
    public void aSecondLaunchIsStillTheSamePhone() {
        SharedPreferences preferences = preferences("survives-reload");
        LocalKeyWrap wrap = LocalKeyWrap.software();
        IdentityVault first = new IdentityVault(preferences, wrap);

        IdentityVault second = new IdentityVault(preferences, wrap);

        assertEquals(first.identityHash(), second.identityHash());
        assertArrayEquals(first.publicKeyBytes(), second.publicKeyBytes());
        assertArrayEquals(first.kemPublicKeyBytes(), second.kemPublicKeyBytes());
        assertArrayEquals(first.kemKeyId(), second.kemKeyId());
        assertTrue("the private key was sealed, not stored", sealed(preferences, PREF_PRIVATE));
        assertTrue(sealed(preferences, PREF_KEM_PRIVATE));
    }

    @Test
    public void anotherWrappingKeyCannotOpenTheStoredIdentity() {
        SharedPreferences preferences = preferences("wrong-key");
        new IdentityVault(preferences, LocalKeyWrap.software());

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new IdentityVault(preferences, LocalKeyWrap.software()));

        assertTrue(failure.getMessage(),
                failure.getMessage().contains("could not be read"));
        assertFalse("a failed read must not mint a replacement identity",
                failure.getMessage().contains("could not be created"));
    }

    @Test
    public void damagedIdentityMaterialStopsTheAppAndIsLeftAlone() {
        SharedPreferences preferences = preferences("damaged-identity");
        LocalKeyWrap wrap = LocalKeyWrap.software();
        IdentityVault original = new IdentityVault(preferences, wrap);
        String storedPublic = preferences.getString(PREF_PUBLIC, null);

        preferences.edit().putString(PREF_PRIVATE,
                Base64.encodeToString(new byte[]{1, 2, 3}, Base64.NO_WRAP)).commit();

        assertThrows(IllegalStateException.class, () -> new IdentityVault(preferences, wrap));
        assertEquals("the old public key is kept, so the owner can see what went wrong",
                storedPublic, preferences.getString(PREF_PUBLIC, null));
        assertEquals(original.identityHash(),
                IdentityVault.sha256Hex(Base64.decode(storedPublic, Base64.NO_WRAP)));
    }

    @Test
    public void aHybridKeyThatDoesNotMatchItsPublicHalfIsFatal() {
        SharedPreferences preferences = preferences("mismatched-kem");
        LocalKeyWrap wrap = LocalKeyWrap.software();
        IdentityVault other = new IdentityVault(preferences("mismatched-kem-other"), wrap);
        new IdentityVault(preferences, wrap);

        preferences.edit().putString(PREF_KEM_PUBLIC, Base64.encodeToString(
                other.kemPublicKeyBytes(), Base64.NO_WRAP)).commit();

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new IdentityVault(preferences, wrap));
        assertTrue(failure.getMessage(), failure.getMessage().contains("does not match"));
    }

    @Test
    public void halfAHybridKeyIsIncompleteRatherThanRegenerated() {
        SharedPreferences preferences = preferences("half-kem");
        LocalKeyWrap wrap = LocalKeyWrap.software();
        new IdentityVault(preferences, wrap);

        preferences.edit().remove(PREF_KEM_PRIVATE).commit();

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> new IdentityVault(preferences, wrap));
        assertTrue(failure.getMessage(), failure.getMessage().contains("incomplete"));
    }

    @Test
    public void localStateRoundTripsAndRefusesTampering() {
        IdentityVault vault = new IdentityVault(preferences("local-state"), LocalKeyWrap.software());
        byte[] plaintext = "a message at rest".getBytes(java.nio.charset.StandardCharsets.UTF_8);

        byte[] sealed = vault.encryptLocal(plaintext);
        assertFalse("the bytes on disk are not the words",
                new String(sealed, java.nio.charset.StandardCharsets.UTF_8).contains("message"));
        assertArrayEquals(plaintext, vault.decryptLocal(sealed));

        byte[] tampered = sealed.clone();
        tampered[tampered.length - 1] ^= 0x01;
        assertThrows(IllegalStateException.class, () -> vault.decryptLocal(tampered));
        assertThrows(IllegalArgumentException.class,
                () -> vault.decryptLocal(Arrays.copyOf(sealed, 4)));
    }

    private static SharedPreferences preferences(String name) {
        return RuntimeEnvironment.getApplication()
                .getSharedPreferences("sidle.vault." + name, Context.MODE_PRIVATE);
    }

    /** Whether a stored value is ciphertext rather than the key it stands for. */
    private static boolean sealed(SharedPreferences preferences, String key) {
        String stored = preferences.getString(key, null);
        if (stored == null) {
            return false;
        }
        byte[] raw = Base64.decode(stored, Base64.NO_WRAP);
        // A PKCS#8 private key begins with SEQUENCE, 0x30; sealed bytes begin with an IV length.
        return raw.length > 0 && (raw[0] & 0xff) != 0x30;
    }
}
