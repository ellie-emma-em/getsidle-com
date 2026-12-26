package com.sidle.protocol.test;

import com.sidle.protocol.extension.Encryption;

/** Reversible test fake; deliberately not real cryptography. */
final class ReverseEncryption implements Encryption {
    @Override
    public byte[] encrypt(byte[] plaintext, byte[] peerPublicKey) {
        if (peerPublicKey.length == 0) {
            throw new IllegalArgumentException("Test peer key must not be empty");
        }
        return reverse(plaintext);
    }

    @Override
    public byte[] decrypt(byte[] ciphertext) {
        return reverse(ciphertext);
    }

    private static byte[] reverse(byte[] input) {
        byte[] output = new byte[input.length];
        for (int i = 0; i < input.length; i++) {
            output[i] = input[input.length - 1 - i];
        }
        return output;
    }
}
