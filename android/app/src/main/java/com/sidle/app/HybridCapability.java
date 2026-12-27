package com.sidle.app;

import android.util.Base64;

import com.sidle.protocol.core.PeerProfile;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Signed discovery binding between an existing P-256 identity and its ML-KEM-768 public key. */
final class HybridCapability {
    static final long GENERATION = 1L;

    private HybridCapability() {
    }

    static String frame(IdentityVault vault) {
        byte[] publicKey = vault.kemPublicKeyBytes();
        String encoded = encode(publicKey);
        String signature = CryptoBox.sign(payload(vault.identityHash(), encoded, GENERATION), vault);
        return "Q|" + vault.identityHash() + "|" + encoded + "|" + GENERATION + "|" + signature;
    }

    static PeerProfile verifiedProfile(PeerProfile known, String frame) {
        if (known == null || !known.hasPublicKey()) {
            throw new IllegalArgumentException("Meet the identity before accepting its hybrid key");
        }
        String[] fields = frame == null ? new String[0] : frame.split("\\|", -1);
        if (fields.length != 5 || !"Q".equals(fields[0])) {
            throw new IllegalArgumentException("Hybrid capability field count");
        }
        String identity = fields[1];
        long generation = Long.parseLong(fields[3]);
        byte[] publicKey = decode(fields[2]);
        if (!identity.equals(known.identityHash()) || generation <= 0L
                || publicKey.length != HybridKem.PUBLIC_BYTES) {
            throw new IllegalArgumentException("Hybrid capability identity or key");
        }
        HybridKem.keyId(identity, publicKey);
        if (!CryptoBox.verify(payload(identity, fields[2], generation), fields[4],
                known.publicKey())) {
            throw new IllegalArgumentException("Hybrid capability signature");
        }
        if (known.hasHybridKey()) {
            if (generation < known.kemGeneration()) {
                throw new IllegalArgumentException("Hybrid capability rollback");
            }
            if (generation == known.kemGeneration()
                    && !Arrays.equals(publicKey, known.kemPublicKey())) {
                throw new IllegalArgumentException("Conflicting hybrid capability");
            }
            if (generation == known.kemGeneration()) {
                return known;
            }
        }
        return known.withHybridKey(publicKey, generation, fields[4]);
    }

    /** Stored/imported profiles are trusted only when the original signed binding still verifies. */
    static boolean verifies(PeerProfile profile) {
        if (profile == null || !profile.hasHybridKey() || !profile.hasPublicKey()) {
            return false;
        }
        try {
            String encoded = encode(profile.kemPublicKey());
            if (!IdentityVault.sha256Hex(profile.publicKey()).equals(profile.identityHash())) {
                return false;
            }
            HybridKem.keyId(profile.identityHash(), profile.kemPublicKey());
            return profile.kemGeneration() > 0L && CryptoBox.verify(
                    payload(profile.identityHash(), encoded, profile.kemGeneration()),
                    profile.kemSignature(), profile.publicKey());
        } catch (RuntimeException rejected) {
            return false;
        }
    }

    private static byte[] payload(String identity, String encodedKey, long generation) {
        return ("Sidle hybrid capability v1|" + identity + "|" + encodedKey + "|" + generation)
                .getBytes(StandardCharsets.US_ASCII);
    }

    private static String encode(byte[] value) {
        return Base64.encodeToString(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static byte[] decode(String value) {
        return Base64.decode(value, Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }
}
