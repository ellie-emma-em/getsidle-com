package com.sidle.protocol.extension;

/** On-device end-to-end encryption seam. */
public interface Encryption {
    /** Encrypts plaintext for the supplied peer public key. */
    byte[] encrypt(byte[] plaintext, byte[] peerPublicKey);

    /** Decrypts ciphertext using device-held key material. */
    byte[] decrypt(byte[] ciphertext);
}
