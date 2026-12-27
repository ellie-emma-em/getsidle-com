package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.sidle.protocol.core.Identity;

import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;

import javax.crypto.KeyAgreement;

/**
 * Owns the installation's two long-lived keys and everything that touches the device key.
 *
 * <p>The identity is a P-256 pair, generated in software so that ECDH is available from API 26.
 * Beside it sits one ML-KEM-768 key, never advertised unsigned and never exported. Both private
 * keys are stored sealed by {@link LocalKeyWrap}; only public keys and identity hashes are ever put
 * on the mesh. The P-256 key decides the identity hash, so adding the hybrid key did not move
 * anybody's identity.
 *
 * <p>A stored key is never replaced behind the owner's back. If the sealed material cannot be read
 * or does not match its public half, start-up fails loudly instead of quietly minting a new
 * identity that nobody has met.
 */
public final class IdentityVault {
    private static final String PREFS = "sidle.vault";
    private static final String PREF_PRIVATE = "private_key";
    private static final String PREF_PUBLIC = "public_key";
    private static final String PREF_KEM_PRIVATE = "kem_private_key_v1";
    private static final String PREF_KEM_PUBLIC = "kem_public_key_v1";
    private static final String WRAP_ALIAS = "sidle.local.wrap.v1";
    private static final SecureRandom RANDOM = new SecureRandom();

    private final LocalKeyWrap wrap;
    private final PrivateKey privateKey;
    private final PublicKey publicKey;
    private final byte[] publicKeyBytes;
    private final String identityHash;
    private final Identity identity;
    private final HybridKem.KeyPair kemKeyPair;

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
        SharedPreferences preferences = context.getSharedPreferences(
                PREFS + suffix, Context.MODE_PRIVATE);
        this.wrap = KeystoreKeyWrap.forAlias(WRAP_ALIAS + suffix);
        Stored stored = readOrCreateIdentity(preferences, wrap);
        this.privateKey = stored.privateKey;
        this.publicKey = stored.publicKey;
        this.publicKeyBytes = stored.publicKeyBytes;
        this.identityHash = stored.identityHash;
        this.identity = Identity.fromIdentityHash(identityHash);
        this.kemKeyPair = stored.kemKeyPair;
    }

    /**
     * The same identity rules with an injected wrapping key and preference file.
     *
     * <p>This is what lets a build-time test do what a phone does — generate, seal, persist, reload,
     * and fail on damaged material — without an Android Keystore. Production always comes through
     * {@link #load(Context, String)}, which supplies the device-bound implementation.
     */
    IdentityVault(SharedPreferences preferences, LocalKeyWrap wrap) {
        if (preferences == null || wrap == null) {
            throw new NullPointerException("A preference file and a wrapping key are required");
        }
        this.wrap = wrap;
        Stored stored = readOrCreateIdentity(preferences, wrap);
        this.privateKey = stored.privateKey;
        this.publicKey = stored.publicKey;
        this.publicKeyBytes = stored.publicKeyBytes;
        this.identityHash = stored.identityHash;
        this.identity = Identity.fromIdentityHash(identityHash);
        this.kemKeyPair = stored.kemKeyPair;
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
        this.wrap = LocalKeyWrap.software();
        this.privateKey = pair.getPrivate();
        this.publicKey = pair.getPublic();
        this.publicKeyBytes = publicKey.getEncoded();
        this.identityHash = sha256Hex(publicKeyBytes);
        this.identity = Identity.fromIdentityHash(identityHash);
        this.kemKeyPair = HybridKem.generate();
    }

    /** Everything read from, or written to, the preference file at start-up. */
    private static final class Stored {
        private final PrivateKey privateKey;
        private final PublicKey publicKey;
        private final byte[] publicKeyBytes;
        private final String identityHash;
        private final HybridKem.KeyPair kemKeyPair;

        Stored(PrivateKey privateKey, PublicKey publicKey, byte[] publicKeyBytes,
               String identityHash, HybridKem.KeyPair kemKeyPair) {
            this.privateKey = privateKey;
            this.publicKey = publicKey;
            this.publicKeyBytes = publicKeyBytes;
            this.identityHash = identityHash;
            this.kemKeyPair = kemKeyPair;
        }
    }

    private static Stored readOrCreateIdentity(SharedPreferences preferences, LocalKeyWrap wrap) {
        String storedPublic = preferences.getString(PREF_PUBLIC, null);
        String storedPrivate = preferences.getString(PREF_PRIVATE, null);
        boolean firstRun = storedPublic == null || storedPrivate == null;
        try {
            KeyFactory factory = KeyFactory.getInstance("EC");
            PrivateKey privateKey;
            PublicKey publicKey;
            byte[] publicKeyBytes;
            if (firstRun) {
                KeyPair pair = generateKeyPair();
                publicKey = pair.getPublic();
                privateKey = pair.getPrivate();
                publicKeyBytes = publicKey.getEncoded();
                // Both values are produced before the write, so a failure here leaves no half state.
                String encodedPublic = Base64.encodeToString(publicKeyBytes, Base64.NO_WRAP);
                String encodedPrivate = Base64.encodeToString(
                        wrap.seal(privateKey.getEncoded()), Base64.NO_WRAP);
                preferences.edit()
                        .putString(PREF_PUBLIC, encodedPublic)
                        .putString(PREF_PRIVATE, encodedPrivate)
                        .commit();
            } else {
                publicKeyBytes = Base64.decode(storedPublic, Base64.NO_WRAP);
                publicKey = factory.generatePublic(new X509EncodedKeySpec(publicKeyBytes));
                byte[] encrypted = Base64.decode(storedPrivate, Base64.NO_WRAP);
                privateKey = factory.generatePrivate(
                        new PKCS8EncodedKeySpec(wrap.open(encrypted)));
            }
            String identityHash = sha256Hex(publicKeyBytes);
            return new Stored(privateKey, publicKey, publicKeyBytes, identityHash,
                    loadOrCreateKemKey(preferences, wrap));
        } catch (Exception failure) {
            throw new IllegalStateException((firstRun
                    ? "A new Sidle identity could not be created on this phone: "
                    : "The stored Sidle identity could not be read back: ")
                    + describe(failure), failure);
        }
    }

    /**
     * Reads the ML-KEM seed, or makes one on first run.
     *
     * <p>The write is synchronous on purpose: the public half is advertised as soon as this phone
     * starts talking, and a seed that had not reached disk would leave every peer holding a key
     * this phone could no longer answer with. A partially written or mismatched pair is fatal
     * rather than regenerated for the same reason.
     */
    private static HybridKem.KeyPair loadOrCreateKemKey(SharedPreferences preferences,
                                                        LocalKeyWrap wrap) {
        String storedPublic = preferences.getString(PREF_KEM_PUBLIC, null);
        String storedPrivate = preferences.getString(PREF_KEM_PRIVATE, null);
        try {
            if (storedPublic == null && storedPrivate == null) {
                HybridKem.KeyPair generated = HybridKem.generate();
                byte[] seed = generated.seed();
                String encodedPrivate;
                try {
                    encodedPrivate = Base64.encodeToString(wrap.seal(seed), Base64.NO_WRAP);
                } finally {
                    java.util.Arrays.fill(seed, (byte) 0);
                }
                boolean written = preferences.edit()
                        .putString(PREF_KEM_PUBLIC, Base64.encodeToString(
                                generated.publicKey(), Base64.NO_WRAP))
                        .putString(PREF_KEM_PRIVATE, encodedPrivate)
                        .commit();
                if (!written) {
                    throw new IllegalStateException(
                            "The hybrid private-chat key could not be written to this phone");
                }
                return generated;
            }
            if (storedPublic == null || storedPrivate == null) {
                throw new IllegalStateException("The stored hybrid key is incomplete");
            }
            byte[] seed = wrap.open(Base64.decode(storedPrivate, Base64.NO_WRAP));
            HybridKem.KeyPair restored;
            try {
                restored = HybridKem.fromSeed(seed);
            } finally {
                java.util.Arrays.fill(seed, (byte) 0);
            }
            byte[] expectedPublic = Base64.decode(storedPublic, Base64.NO_WRAP);
            if (!MessageDigest.isEqual(expectedPublic, restored.publicKey())) {
                throw new IllegalStateException("The stored hybrid key does not match its public key");
            }
            return restored;
        } catch (IllegalStateException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new IllegalStateException("The hybrid private-chat key could not be read: "
                    + describe(failure), failure);
        }
    }

    /** Flattens a failure's cause chain so the fatal screen and the log name the real cause. */
    static String describe(Throwable failure) {
        StringBuilder text = new StringBuilder();
        Throwable current = failure;
        int depth = 0;
        while (current != null && depth < 6) {
            String name = current.getClass().getSimpleName();
            if (name.isEmpty()) {
                name = current.getClass().getName();
            }
            if (depth > 0) {
                text.append(" <- ");
            }
            text.append(name);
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

    /** The ML-KEM-768 public key this identity advertises, signed by its P-256 key. */
    public byte[] kemPublicKeyBytes() {
        return kemKeyPair.publicKey();
    }

    /** The identifier an envelope names to prove it used exactly this hybrid key. */
    public byte[] kemKeyId() {
        return HybridKem.keyId(identityHash, kemPublicKeyBytes());
    }

    public byte[] decapsulateKem(byte[] ciphertext) {
        return HybridKem.decapsulate(kemKeyPair, ciphertext);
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

    /** Seals local state with the device key; the store keeps nothing readable at rest. */
    public byte[] encryptLocal(byte[] plaintext) {
        return wrap.seal(plaintext);
    }

    public byte[] decryptLocal(byte[] payload) {
        return wrap.open(payload);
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
}
