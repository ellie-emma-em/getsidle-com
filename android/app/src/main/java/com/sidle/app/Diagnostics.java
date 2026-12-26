package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;

import javax.crypto.Cipher;
import javax.crypto.KeyAgreement;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * On-device self-test for everything the app cannot verify without real hardware.
 *
 * <p>Runs each capability the startup path depends on and prints the outcome with the flattened
 * cause chain, so a phone that refuses to start can be diagnosed from its own screen instead of
 * needing a cable and logcat. Read-only with respect to the identity: it never writes preferences
 * and never touches the real wrapping key.
 */
final class Diagnostics {
    private static final String PROBE_ALIAS_256 = "sidle.diagnostic.probe.256";
    private static final String PROBE_ALIAS_128 = "sidle.diagnostic.probe.128";

    private Diagnostics() {
    }

    interface Step {
        String run() throws Exception;
    }

    static String report(Context context) {
        StringBuilder out = new StringBuilder();
        out.append("Sidle diagnostics\n");
        out.append("Android ").append(Build.VERSION.RELEASE)
                .append(" (API ").append(Build.VERSION.SDK_INT).append(")\n");
        out.append(Build.MANUFACTURER).append(' ').append(Build.MODEL)
                .append(" / ").append(Build.DEVICE).append('\n');
        out.append(version(context)).append("\n\n");

        check(out, "Keystore provider", new Step() {
            @Override
            public String run() throws Exception {
                KeyStore store = KeyStore.getInstance("AndroidKeyStore");
                store.load(null);
                return "ok, " + store.size() + " aliases, wrap key "
                        + (store.containsAlias("sidle.local.wrap.v1") ? "present" : "absent");
            }
        });
        check(out, "AES-256 GCM wrap key", new Step() {
            @Override
            public String run() throws Exception {
                return roundTrip(PROBE_ALIAS_256, 256);
            }
        });
        check(out, "AES-128 GCM wrap key", new Step() {
            @Override
            public String run() throws Exception {
                return roundTrip(PROBE_ALIAS_128, 128);
            }
        });
        check(out, "P-256 signing", new Step() {
            @Override
            public String run() throws Exception {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair pair = generator.generateKeyPair();
                Signature signature = Signature.getInstance("SHA256withECDSA");
                signature.initSign(pair.getPrivate());
                signature.update(new byte[]{1, 2, 3});
                byte[] signed = signature.sign();
                signature.initVerify(pair.getPublic());
                signature.update(new byte[]{1, 2, 3});
                return signature.verify(signed) ? "ok, verified" : "FAILED: signature did not verify";
            }
        });
        check(out, "P-256 ECDH", new Step() {
            @Override
            public String run() throws Exception {
                KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
                generator.initialize(new ECGenParameterSpec("secp256r1"));
                KeyPair mine = generator.generateKeyPair();
                KeyPair theirs = generator.generateKeyPair();
                KeyAgreement left = KeyAgreement.getInstance("ECDH");
                left.init(mine.getPrivate());
                left.doPhase(theirs.getPublic(), true);
                KeyAgreement right = KeyAgreement.getInstance("ECDH");
                right.init(theirs.getPrivate());
                right.doPhase(mine.getPublic(), true);
                byte[] a = left.generateSecret();
                byte[] b = right.generateSecret();
                return java.util.Arrays.equals(a, b)
                        ? "ok, " + a.length + "-byte shared secret" : "FAILED: secrets differ";
            }
        });
        check(out, "Preferences write", new Step() {
            @Override
            public String run() {
                SharedPreferences probe = context.getSharedPreferences(
                        "sidle.diagnostic", Context.MODE_PRIVATE);
                boolean stored = probe.edit().putString("probe", "1").commit();
                probe.edit().remove("probe").apply();
                return stored ? "ok" : "FAILED: commit returned false";
            }
        });
        check(out, "Bluetooth LE advertising", new Step() {
            @Override
            public String run() {
                android.bluetooth.BluetoothManager manager =
                        (android.bluetooth.BluetoothManager) context.getSystemService(
                                Context.BLUETOOTH_SERVICE);
                if (manager == null) {
                    return "FAILED: no Bluetooth service on this device";
                }
                android.bluetooth.BluetoothAdapter adapter = manager.getAdapter();
                if (adapter == null) {
                    return "FAILED: no Bluetooth adapter (not a Bluetooth device)";
                }
                if (!adapter.isEnabled()) {
                    return "Bluetooth is off";
                }
                boolean advertiser = adapter.getBluetoothLeAdvertiser() != null;
                return "ok, LE peripherals=" + adapter.isMultipleAdvertisementSupported()
                        + ", advertiser=" + advertiser;
            }
        });
        check(out, "Bluetooth permissions", new Step() {
            @Override
            public String run() {
                return BleMesh.hasPermissions(context) ? "granted" : "NOT granted";
            }
        });
        check(out, "Identity stored", new Step() {
            @Override
            public String run() {
                SharedPreferences vault = context.getSharedPreferences(
                        "sidle.vault", Context.MODE_PRIVATE);
                boolean pub = vault.contains("public_key");
                boolean priv = vault.contains("private_key");
                if (!pub && !priv) {
                    return "none yet (first run has not completed)";
                }
                return "public_key=" + pub + ", private_key=" + priv;
            }
        });

        out.append("\nNo identity or message data was modified by this check.");
        return out.toString();
    }

    private static String version(Context context) {
        try {
            return "com.sidle.app "
                    + context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).versionName;
        } catch (Exception ignored) {
            return "com.sidle.app";
        }
    }

    /** Creates a throwaway Keystore AES key, round-trips a value, then deletes it. */
    private static String roundTrip(String alias, int bits) throws Exception {
        KeyStore store = KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        if (store.containsAlias(alias)) {
            store.deleteEntry(alias);
        }
        KeyGenerator generator = KeyGenerator.getInstance(
                "AES", "AndroidKeyStore");
        generator.init(new android.security.keystore.KeyGenParameterSpec.Builder(
                alias,
                android.security.keystore.KeyProperties.PURPOSE_ENCRYPT
                        | android.security.keystore.KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(android.security.keystore.KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(
                        android.security.keystore.KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(bits)
                .setRandomizedEncryptionRequired(true)
                .build());
        SecretKey key = generator.generateKey();
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, key);
        byte[] iv = cipher.getIV();
        byte[] sealed = cipher.doFinal(new byte[]{7, 7, 7});
        cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(128, iv));
        byte[] opened = cipher.doFinal(sealed);
        store.deleteEntry(alias);
        return opened.length == 3 ? "ok, " + bits + "-bit GCM round-trip" : "FAILED: bad plaintext";
    }

    private static void check(StringBuilder out, String label, Step step) {
        out.append(label).append(": ");
        try {
            out.append(step.run());
        } catch (Throwable failure) {
            out.append("FAILED - ").append(IdentityVault.describe(failure));
        }
        out.append('\n');
    }
}
