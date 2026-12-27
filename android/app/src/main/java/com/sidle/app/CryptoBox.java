package com.sidle.app;

import android.util.Base64;

import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.MessageDigest;
import java.security.PublicKey;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.X509EncodedKeySpec;
import java.util.Arrays;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;

/**
 * P-256 ECDH + HKDF-SHA256 + AES-256-GCM + ECDSA message envelope implementation.
 * Each message uses a fresh ephemeral key. The recipient authenticates the sender from the
 * public key embedded in the envelope and its SHA-256 identity hash.
 */
public final class CryptoBox {
    private static final int MAX_TEXT_BYTES = 8 * 1024;
    // One lifetime for a message: how long it may be forwarded is how long it may be held.
    private static final long MAX_LIFETIME_MILLIS = FloodPolicy.MAX_AGE_MILLIS;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] INFO =
            "Sidle message key v1".getBytes(StandardCharsets.US_ASCII);

    private CryptoBox() {
    }

    public static Envelope seal(String text, byte[] recipientPublicKey, IdentityVault vault,
                                long nowMillis) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("Message is empty");
        }
        byte[] plaintext = text.getBytes(StandardCharsets.UTF_8);
        if (plaintext.length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("Message is too large");
        }
        try {
            byte[] messageId = new byte[16];
            RANDOM.nextBytes(messageId);
            byte[] senderId = hexToBytes(vault.identityHash());
            byte[] recipientId = hexToBytes(IdentityVault.sha256Hex(recipientPublicKey));
            byte[] senderPublic = vault.publicKeyBytes();
            PublicKey recipient = KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(recipientPublicKey));

            KeyPairGenerator generator = KeyPairGenerator.getInstance("EC");
            generator.initialize(new ECGenParameterSpec("secp256r1"), RANDOM);
            KeyPair ephemeral = generator.generateKeyPair();

            byte[] shared = vault.agree(ephemeral.getPrivate(), recipient);
            byte[] key = hkdf(shared, senderId, recipientId, messageId);
            byte[] iv = new byte[12];
            RANDOM.nextBytes(iv);
            long created = nowMillis;
            long expires = nowMillis + MAX_LIFETIME_MILLIS;

            Envelope aadSource = new Envelope(created, expires, messageId, senderId, recipientId,
                    senderPublic, ephemeral.getPublic().getEncoded(), iv, new byte[]{1},
                    new byte[]{1});
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            cipher.updateAAD(aadSource.aad());
            byte[] ciphertext = cipher.doFinal(plaintext);

            Envelope draft = new Envelope(created, expires, messageId, senderId, recipientId,
                    senderPublic, ephemeral.getPublic().getEncoded(), iv, ciphertext,
                    new byte[]{1});
            byte[] signature;
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(vault.privateKey());
            signer.update(draft.signedBytes());
            signature = signer.sign();
            return new Envelope(created, expires, messageId, senderId, recipientId,
                    senderPublic, ephemeral.getPublic().getEncoded(), iv, ciphertext, signature);
        } catch (Exception failure) {
            throw new IllegalStateException("Message encryption failed", failure);
        }
    }

    /**
     * A receipt a recipient can be held to: "I, this identity, received the envelope with this
     * wire id". The signature covers both, so a member cannot confirm somebody else's message to
     * their own credit, and a passing phone cannot invent a receipt for a message it only relayed.
     *
     * <p>The frame is {@code A|<wire id>|<acker id>|<signature>}. A receiver with no key of their
     * own cannot sign, and a sender with no key for the acker cannot check the claim, so in both
     * cases the honest answer is "no evidence" rather than a guess.
     */
    public static String receiptFrame(String wireIdHex, IdentityVault vault) {
        return "A|" + wireIdHex + "|" + vault.identityHash() + "|"
                + receiptSignature(wireIdHex, vault.identityHash(), vault);
    }

    public static String receiptSignature(String wireIdHex, String ackerIdHex, IdentityVault vault) {
        try {
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(vault.privateKey());
            signer.update(receiptPayload(wireIdHex, ackerIdHex));
            return Base64.encodeToString(signer.sign(),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (Exception failure) {
            throw new IllegalStateException("Receipt signing failed", failure);
        }
    }

    public static boolean verifyReceipt(String wireIdHex, String ackerIdHex, String signature,
            byte[] ackerPublicKey) {
        if (signature == null || signature.isEmpty() || ackerPublicKey == null) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(
                    new X509EncodedKeySpec(ackerPublicKey)));
            verifier.update(receiptPayload(wireIdHex, ackerIdHex));
            return verifier.verify(Base64.decode(signature,
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING));
        } catch (Exception rejected) {
            return false;
        }
    }

    /**
     * Signs the bytes of a room line with this phone's identity key.
     *
     * <p>A room has no key to share, so the signature is the only thing standing between one
     * person's words and somebody else's: a relay may drop the line, but it cannot alter a
     * character of it without the check failing at the far end.
     */
    public static String sign(byte[] payload, IdentityVault vault) {
        try {
            Signature signer = Signature.getInstance("SHA256withECDSA");
            signer.initSign(vault.privateKey());
            signer.update(payload);
            return Base64.encodeToString(signer.sign(),
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
        } catch (Exception failure) {
            throw new IllegalStateException("Signing failed", failure);
        }
    }

    /** True when {@code signature} is the author's, over exactly these bytes. */
    public static boolean verify(byte[] payload, String signature, byte[] authorPublicKey) {
        if (payload == null || signature == null || signature.isEmpty()
                || authorPublicKey == null) {
            return false;
        }
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(
                    new X509EncodedKeySpec(authorPublicKey)));
            verifier.update(payload);
            return verifier.verify(Base64.decode(signature,
                    Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING));
        } catch (Exception rejected) {
            return false;
        }
    }

    private static byte[] receiptPayload(String wireIdHex, String ackerIdHex) {
        return ("Sidle receipt v1|" + wireIdHex + "|" + ackerIdHex)
                .getBytes(StandardCharsets.US_ASCII);
    }

    public static Opened open(Envelope envelope, IdentityVault vault, long nowMillis)
            throws CryptoException {
        if (!envelope.recipientIdHex().equals(vault.identityHash())) {
            throw new CryptoException("This envelope is not addressed to this identity");
        }
        if (nowMillis > envelope.expiresAtMillis()) {
            throw new CryptoException("This envelope has expired");
        }
        if (envelope.createdAtMillis() > nowMillis + 5L * 60L * 1000L) {
            throw new CryptoException("This envelope has an invalid creation time");
        }
        String claimedSender = IdentityVault.sha256Hex(envelope.senderPublicKey());
        if (!claimedSender.equals(envelope.senderIdHex())) {
            throw new CryptoException("Sender identity does not match its public key");
        }
        try {
            Signature verifier = Signature.getInstance("SHA256withECDSA");
            verifier.initVerify(KeyFactory.getInstance("EC").generatePublic(
                    new X509EncodedKeySpec(envelope.senderPublicKey())));
            verifier.update(envelope.signedBytes());
            if (!verifier.verify(envelope.signature())) {
                throw new CryptoException("Sender signature is invalid");
            }
            PublicKey ephemeral = KeyFactory.getInstance("EC").generatePublic(
                    new X509EncodedKeySpec(envelope.ephemeralPublicKey()));
            byte[] shared = vault.agree(vault.privateKey(), ephemeral);
            byte[] key = hkdf(shared, envelope.senderId(), envelope.recipientId(),
                    envelope.messageId());
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, envelope.iv()));
            cipher.updateAAD(envelope.aad());
            byte[] plaintext = cipher.doFinal(envelope.ciphertext());
            if (plaintext.length > MAX_TEXT_BYTES) {
                throw new CryptoException("Message is too large");
            }
            return new Opened(envelope.senderIdHex(), envelope.messageIdHex(),
                    new String(plaintext, StandardCharsets.UTF_8), envelope.createdAtMillis());
        } catch (CryptoException failure) {
            throw failure;
        } catch (Exception failure) {
            throw new CryptoException("Message authentication or decryption failed", failure);
        }
    }

    private static byte[] hkdf(byte[] shared, byte[] senderId, byte[] recipientId,
                               byte[] messageId) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        byte[] saltInput = concat("Sidle envelope salt v1".getBytes(StandardCharsets.US_ASCII),
                senderId, recipientId, messageId);
        byte[] salt = MessageDigest.getInstance("SHA-256").digest(saltInput);
        mac.init(new SecretKeySpec(salt, "HmacSHA256"));
        byte[] prk = mac.doFinal(shared);
        mac.init(new SecretKeySpec(prk, "HmacSHA256"));
        mac.update(INFO);
        mac.update((byte) 1);
        return Arrays.copyOf(mac.doFinal(), 32);
    }

    private static byte[] concat(byte[]... values) {
        int size = 0;
        for (byte[] value : values) {
            size += value.length;
        }
        byte[] out = new byte[size];
        int offset = 0;
        for (byte[] value : values) {
            System.arraycopy(value, 0, out, offset, value.length);
            offset += value.length;
        }
        return out;
    }

    public static byte[] hexToBytes(String hex) {
        if (hex == null || (hex.length() & 1) != 0) {
            throw new IllegalArgumentException("Invalid hex");
        }
        byte[] out = new byte[hex.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }

    public static final class Opened {
        private final String senderId;
        private final String messageId;
        private final String text;
        private final long createdAtMillis;

        Opened(String senderId, String messageId, String text, long createdAtMillis) {
            this.senderId = senderId;
            this.messageId = messageId;
            this.text = text;
            this.createdAtMillis = createdAtMillis;
        }

        public String senderId() {
            return senderId;
        }

        public String messageId() {
            return messageId;
        }

        public String text() {
            return text;
        }

        public long createdAtMillis() {
            return createdAtMillis;
        }
    }

    public static final class CryptoException extends Exception {
        CryptoException(String message) {
            super(message);
        }

        CryptoException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
