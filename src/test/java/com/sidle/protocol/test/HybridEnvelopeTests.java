package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.Envelope;

import java.util.Arrays;
import java.util.Base64;

/** Byte-level compatibility and strictness checks for the version 1 and hybrid version 2 codecs. */
public final class HybridEnvelopeTests {
    /* Independently generated from the published binary layouts; these are codec bytes, not keys. */
    private static final String V1_GOLDEN =
            "Rk4xAQEBAAAAAAGLz-VoAwAAAYvQHFaDanF4f4aNlJuiqbC3vsXM04mQl56lrLO6wcjP1t3k6_L5AAcOFRwjKjE4P0ZNVFti" +
            "qK-2vcTL0tng5-71_AMKERgfJi00O0JJUFdeZWxzeoEAQcfO1dzj6vH4_wYNFBsiKTA3PkVMU1phaG92fYSLkpmgp661vMPK" +
            "0djf5u30-wIJEBceJSwzOkFIT1ZdZGtyeYCHAEHm7fT7AgkQFx4lLDM6QUhPVl1ka3J5gIeOlZyjqrG4v8bN1Nvi6fD3_gUM" +
            "ExohKC82PURLUllgZ251fIOKkZifpgUMExohKC82PURLUgC0JCsyOUBHTlVcY2pxeH-GjZSboqmwt77FzNPa4ejv9v0ECxIZ" +
            "ICcuNTxDSlFYX2ZtdHuCiZCXnqWss7rByM_W3eTr8vkABw4VHCMqMTg_Rk1UW2JpcHd-hYyTmqGor7a9xMvS2eDn7vX8AwoR" +
            "GB8mLTQ7QklQV15lbHN6gYiPlp2kq7K5wMfO1dzj6vH4_wYNFBsiKTA3PkVMU1phaG92fYSLkpmgp661vMPK0djf5u30-wIJ" +
            "AEZDSlFYX2ZtdHuCiZCXnqWss7rByM_W3eTr8vkABw4VHCMqMTg_Rk1UW2JpcHd-hYyTmqGor7a9xMvS2eDn7vX8AwoRGB8m";
    private static final String V1_AAD_GOLDEN =
            "iZCXnqWss7rByM_W3eTr8vkABw4VHCMqMTg_Rk1UW2Kor7a9xMvS2eDn7vX8AwoRGB8mLTQ7QklQV15lbHN6gWpxeH-GjZSboqmwt77FzNMAAAGLz-VoAwAAAYvQHFaD";
    private static final String V2_GOLDEN =
            "Rk4xAQIBAAAAAAGLz-VoKQAAAYvQHFapBAsSGSAnLjU8Q0pRWF9mbSMqMTg_Rk1UW2JpcHd-hYyTmqGor7a9xMvS2eDn7vX8" +
            "QklQV15lbHN6gYiPlp2kq7K5wMfO1dzj6vH4_wYNFBsAQWFob3Z9hIuSmaCnrrW8w8rR2N_m7fT7AgkQFx4lLDM6QUhPVl1k" +
            "a3J5gIeOlZyjqrG4v8bN1Nvi6fD3_gUMExohAEGAh46VnKOqsbi_xs3U2-Lp8Pf-BQwTGiEoLzY9REtSWWBnbnV8g4qRmJ-m" +
            "rbS7wsnQ197l7PP6AQgPFh0kKzI5QJ-mrbS7wsnQ197l7PP6AQgPFh0kKzI5QEdOVVxjanF4BEC-xczT2uHo7_b9BAsSGSAn" +
            "LjU8Q0pRWF9mbXR7gomQl56lrLO6wcjP1t3k6_L5AAcOFRwjKjE4P0ZNVFtiaXB3foWMk5qhqK-2vcTL0tng5-71_AMKERgf" +
            "Ji00O0JJUFdeZWxzeoGIj5adpKuyucDHztXc4-rx-P8GDRQbIikwNz5FTFNaYWhvdn2Ei5KZoKeutbzDytHY3-bt9PsCCRAX" +
            "HiUsMzpBSE9WXWRrcnmAh46VnKOqsbi_xs3U2-Lp8Pf-BQwTGiEoLzY9REtSWWBnbnV8g4qRmJ-mrbS7wsnQ197l7PP6AQgP" +
            "Fh0kKzI5QEdOVVxjanF4f4aNlJuiqbC3vsXM09rh6O_2_QQLEhkgJy41PENKUVhfZm10e4KJkJeepayzusHIz9bd5Ovy-QAH" +
            "DhUcIyoxOD9GTVRbYmlwd36FjJOaoaivtr3Ey9LZ4Ofu9fwDChEYHyYtNDtCSVBXXmVsc3qBiI-WnaSrsrnAx87V3OPq8fj_" +
            "Bg0UGyIpMDc-RUxTWmFob3Z9hIuSmaCnrrW8w8rR2N_m7fT7AgkQFx4lLDM6QUhPVl1ka3J5gIeOlZyjqrG4v8bN1Nvi6fD3" +
            "_gUMExohKC82PURLUllgZ251fIOKkZifpq20u8LJ0Nfe5ezz-gEIDxYdJCsyOUBHTlVcY2pxeH-GjZSboqmwt77FzNPa4ejv" +
            "9v0ECxIZICcuNTxDSlFYX2ZtdHuCiZCXnqWss7rByM_W3eTr8vkABw4VHCMqMTg_Rk1UW2JpcHd-hYyTmqGor7a9xMvS2eDn" +
            "7vX8AwoRGB8mLTQ7QklQV15lbHN6gYiPlp2kq7K5wMfO1dzj6vH4_wYNFBsiKTA3PkVMU1phaG92fYSLkpmgp661vMPK0djf" +
            "5u30-wIJEBceJSwzOkFIT1ZdZGtyeYCHjpWco6qxuL_GzdTb4unw9_4FDBMaISgvNj1ES1JZYGdudXyDipGYn6attLvCydDX" +
            "3uXs8_oBCA8WHSQrMjlAR05VXGNqcXh_ho2Um6KpsLe-xczT2uHo7_b9BAsSGSAnLjU8Q0pRWF9mbXR7gomQl56lrLO6wcjP" +
            "1t3k6_L5AAcOFRwjKjE4P0ZNVFtiaXB3foWMk5qhqK-2vcTL0tng5-71_AMKERgfJi00O0JJUFdeZWxzeoGIj5adpKuyucDH" +
            "ztXc4-rx-P8GDRQbIikwNz5FTFNaYWhvdn2Ei5KZoKeutbzDytHY3-bt9PsCCRAXHiUsMzpBSE9WXWRrcnmAh46VnKOqsbi_" +
            "xs3U2-Lp8Pf-BQwTGiEoLzY9REtSWWBnbnV8g4qRmJ-mrbS7wsnQ197l7PP6AQgPFh0kKzI5QEdOVVxjanF4f4aNlJuiqbC3" +
            "vsXM09rh6O_2_QQLEhkgJy41PENKUVhfZm10e4KJkJeepayzusHIz9bd5Ovy-QAHDhUcIyoxOD9GTVRbYmlwd93k6_L5AAcO" +
            "FRwjKgC0_AMKERgfJi00O0JJUFdeZWxzeoGIj5adpKuyucDHztXc4-rx-P8GDRQbIikwNz5FTFNaYWhvdn2Ei5KZoKeutbzD" +
            "ytHY3-bt9PsCCRAXHiUsMzpBSE9WXWRrcnmAh46VnKOqsbi_xs3U2-Lp8Pf-BQwTGiEoLzY9REtSWWBnbnV8g4qRmJ-mrbS7" +
            "wsnQ197l7PP6AQgPFh0kKzI5QEdOVVxjanF4f4aNlJuiqbC3vsXM09rhAEYbIikwNz5FTFNaYWhvdn2Ei5KZoKeutbzDytHY" +
            "3-bt9PsCCRAXHiUsMzpBSE9WXWRrcnmAh46VnKOqsbi_xs3U2-Lp8Pf-";

    /* Offsets for the fixed-size fields in V2_GOLDEN (both sized public keys are 65 bytes). */
    private static final int KEM_KEY_ID_OFFSET = 238;
    private static final int KEM_CIPHERTEXT_LENGTH_OFFSET = 270;
    private static final int KEM_CIPHERTEXT_OFFSET = 272;
    private static final int IV_OFFSET = 1360;
    private static final int CIPHERTEXT_LENGTH_OFFSET = 1372;
    private static final int CIPHERTEXT_OFFSET = 1374;
    private static final int SIGNATURE_LENGTH_OFFSET = 1554;
    private static final int V2_WIRE_BYTES = 1626;

    private HybridEnvelopeTests() {
    }

    public static void register() {
        versionOneGoldenRemainsByteForByteCompatible();
        versionTwoGoldenRoundTripsEveryField();
        versionTwoLayoutUsesFixedKeyIdAndIvAndAnExactKemLength();
        versionTwoConstructorEnforcesHybridOnlyFieldsAndLengths();
        versionTwoInputsAndAccessorsAreDefensiveCopies();
        versionTwoAssociatedDataAndSignatureCoverTheirExactRanges();
        tamperingWithAnyVersionTwoHeaderByteIsRejectedOrAuthenticated();
        ciphertextTamperingChangesSignedBytesWithoutChangingHeaderAad();
        versionTwoRejectsWrongKemCiphertextLengthsOnTheWire();
        versionTwoRejectsTruncationAtEveryByte();
        versionTwoRejectsTrailingData();
    }

    private static void versionOneGoldenRemainsByteForByteCompatible() {
        test("v1 golden fixture retains its historical bytes and 96-byte AAD", () -> {
            byte[] goldenBytes = Base64.getUrlDecoder().decode(V1_GOLDEN);
            Envelope decoded = Envelope.fromBytes(goldenBytes);
            assertEquals(Byte.valueOf(Envelope.VERSION), Byte.valueOf(decoded.version()));
            assertFalse(decoded.isHybrid());
            assertEquals(Integer.valueOf(0), Integer.valueOf(decoded.kemKeyId().length));
            assertEquals(Integer.valueOf(0), Integer.valueOf(decoded.kemCiphertext().length));
            assertEquals(V1_GOLDEN, decoded.toWire());
            assertEquals(V1_GOLDEN, legacySample().toWire());
            assertEquals(V1_AAD_GOLDEN, base64Url(decoded.aad()));
            assertEquals(decoded, Envelope.fromWire(V1_GOLDEN));
            assertSameFields(legacySample(), decoded);
        });
    }

    private static void versionTwoGoldenRoundTripsEveryField() {
        test("v2 golden fixture round-trips every classical and hybrid field", () -> {
            Envelope decoded = Envelope.fromWire(V2_GOLDEN);
            assertEquals(Byte.valueOf(Envelope.HYBRID_VERSION), Byte.valueOf(decoded.version()));
            assertTrue(decoded.isHybrid());
            assertEquals(V2_GOLDEN, decoded.toWire());
            assertEquals(V2_GOLDEN, hybridSample().toWire());
            assertSameFields(hybridSample(), decoded);
            assertEquals(decoded, Envelope.fromBytes(Base64.getUrlDecoder().decode(V2_GOLDEN)));
        });
    }

    private static void versionTwoLayoutUsesFixedKeyIdAndIvAndAnExactKemLength() {
        test("v2 layout has a fixed 32-byte key id, 1088-byte KEM ciphertext and 12-byte IV", () -> {
            byte[] wire = hybridSample().toBytes();
            assertEquals(Integer.valueOf(V2_WIRE_BYTES), Integer.valueOf(wire.length));
            assertEquals(Integer.valueOf(65), Integer.valueOf(readUnsignedShort(wire, 104)));
            assertEquals(Integer.valueOf(65), Integer.valueOf(readUnsignedShort(wire, 171)));
            assertEquals(Integer.valueOf(Envelope.KEM_CIPHERTEXT_BYTES),
                    Integer.valueOf(readUnsignedShort(wire, KEM_CIPHERTEXT_LENGTH_OFFSET)));
            assertArrayEquals(hybridSample().kemKeyId(),
                    Arrays.copyOfRange(wire, KEM_KEY_ID_OFFSET, KEM_CIPHERTEXT_LENGTH_OFFSET),
                    "the key id occupies exactly 32 bytes and has no length prefix");
            assertArrayEquals(hybridSample().kemCiphertext(),
                    Arrays.copyOfRange(wire, KEM_CIPHERTEXT_OFFSET, IV_OFFSET),
                    "the KEM ciphertext starts immediately after its two-byte length");
            assertArrayEquals(hybridSample().iv(),
                    Arrays.copyOfRange(wire, IV_OFFSET, CIPHERTEXT_LENGTH_OFFSET),
                    "the IV is a fixed 12-byte field");
            assertEquals(Integer.valueOf(hybridSample().ciphertext().length),
                    Integer.valueOf(readUnsignedShort(wire, CIPHERTEXT_LENGTH_OFFSET)));
            assertEquals(Integer.valueOf(hybridSample().signature().length),
                    Integer.valueOf(readUnsignedShort(wire, SIGNATURE_LENGTH_OFFSET)));
        });
    }

    private static void versionTwoConstructorEnforcesHybridOnlyFieldsAndLengths() {
        test("v2 constructor rejects wrong key-id, KEM-ciphertext, IV and payload lengths", () -> {
            byte[] keyId = hybridSample().kemKeyId();
            byte[] kemCiphertext = hybridSample().kemCiphertext();
            byte[] iv = hybridSample().iv();
            byte[] ciphertext = hybridSample().ciphertext();
            for (int length : new int[] {0, 31, 33}) {
                assertThrows(IllegalArgumentException.class,
                        () -> hybridWith(new byte[length], kemCiphertext, iv, ciphertext));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> hybridWith(null, kemCiphertext, iv, ciphertext));
            for (int length : new int[] {0, 1, 1087, 1089}) {
                assertThrows(IllegalArgumentException.class,
                        () -> hybridWith(keyId, new byte[length], iv, ciphertext));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> hybridWith(keyId, null, iv, ciphertext));
            for (int length : new int[] {0, 11, 13}) {
                assertThrows(IllegalArgumentException.class,
                        () -> hybridWith(keyId, kemCiphertext, new byte[length], ciphertext));
            }
            assertThrows(IllegalArgumentException.class,
                    () -> hybridWith(keyId, kemCiphertext, null, ciphertext));
            assertThrows(IllegalArgumentException.class,
                    () -> hybridWith(keyId, kemCiphertext, iv, new byte[0]));
            assertThrows(IllegalArgumentException.class,
                    () -> hybridWith(keyId, kemCiphertext, iv,
                            new byte[Envelope.MAX_WIRE_BYTES + 1]));
            assertThrows(IllegalArgumentException.class, () -> withVersion((byte) 3));
            assertThrows(IllegalArgumentException.class,
                    () -> versionOneWithHybridFields(new byte[32], new byte[0]));
            assertThrows(IllegalArgumentException.class,
                    () -> versionOneWithHybridFields(new byte[0], new byte[1088]));
        });
    }

    private static void versionTwoInputsAndAccessorsAreDefensiveCopies() {
        test("v2 hybrid inputs and accessors cannot mutate a sealed envelope", () -> {
            byte[] keyId = hybridSample().kemKeyId();
            byte[] kemCiphertext = hybridSample().kemCiphertext();
            byte[] iv = hybridSample().iv();
            Envelope envelope = hybridWith(keyId, kemCiphertext, iv, hybridSample().ciphertext());
            Arrays.fill(keyId, (byte) 0);
            Arrays.fill(kemCiphertext, (byte) 0);
            Arrays.fill(iv, (byte) 0);
            assertSameHybridFields(hybridSample(), envelope);

            byte[] returnedKeyId = envelope.kemKeyId();
            byte[] returnedKemCiphertext = envelope.kemCiphertext();
            byte[] returnedIv = envelope.iv();
            Arrays.fill(returnedKeyId, (byte) 0);
            Arrays.fill(returnedKemCiphertext, (byte) 0);
            Arrays.fill(returnedIv, (byte) 0);
            assertSameHybridFields(hybridSample(), envelope);
        });
    }

    private static void versionTwoAssociatedDataAndSignatureCoverTheirExactRanges() {
        test("v2 AAD is the complete header and signed bytes end before the signature length", () -> {
            Envelope envelope = hybridSample();
            byte[] wire = envelope.toBytes();
            byte[] aad = envelope.aad();
            byte[] signed = envelope.signedBytes();
            assertEquals(Integer.valueOf(CIPHERTEXT_LENGTH_OFFSET), Integer.valueOf(aad.length));
            assertArrayEquals(Arrays.copyOf(wire, CIPHERTEXT_LENGTH_OFFSET), aad,
                    "AAD ends after the IV and before the payload ciphertext length");
            assertEquals(Integer.valueOf(SIGNATURE_LENGTH_OFFSET), Integer.valueOf(signed.length));
            assertArrayEquals(Arrays.copyOf(wire, SIGNATURE_LENGTH_OFFSET), signed,
                    "the signature input includes the payload ciphertext but excludes the signature");
            assertArrayEquals(Arrays.copyOf(signed, aad.length), aad,
                    "the signed bytes retain the authenticated header");
        });
    }

    private static void tamperingWithAnyVersionTwoHeaderByteIsRejectedOrAuthenticated() {
        test("every v2 header tamper is rejected or changes the authenticated bytes", () -> {
            Envelope original = hybridSample();
            byte[] wire = original.toBytes();
            byte[] originalAad = original.aad();
            for (int i = 0; i < CIPHERTEXT_LENGTH_OFFSET; i++) {
                byte[] tampered = wire.clone();
                tampered[i] ^= 1;
                Envelope decoded;
                try {
                    decoded = Envelope.fromBytes(tampered);
                } catch (IllegalArgumentException malformed) {
                    continue;
                }
                assertFalse(Arrays.equals(originalAad, decoded.aad()),
                        "header byte " + i + " changed without changing AAD");
                assertArrayEquals(tampered, decoded.toBytes(),
                        "an accepted header mutation must still decode canonically at byte " + i);
            }
        });
    }

    private static void ciphertextTamperingChangesSignedBytesWithoutChangingHeaderAad() {
        test("v2 ciphertext and signature tampering have distinct authentication coverage", () -> {
            Envelope original = hybridSample();
            byte[] wire = original.toBytes();
            for (int i = CIPHERTEXT_OFFSET; i < SIGNATURE_LENGTH_OFFSET - 2; i++) {
                byte[] tampered = wire.clone();
                tampered[i] ^= 1;
                Envelope decoded = Envelope.fromBytes(tampered);
                assertArrayEquals(original.aad(), decoded.aad(),
                        "payload ciphertext is not part of header AAD at byte " + i);
                assertFalse(Arrays.equals(original.signedBytes(), decoded.signedBytes()),
                        "ciphertext byte " + i + " escaped the signature input");
            }

            byte[] tamperedSignature = wire.clone();
            tamperedSignature[tamperedSignature.length - 1] ^= 1;
            Envelope decoded = Envelope.fromBytes(tamperedSignature);
            assertArrayEquals(original.signedBytes(), decoded.signedBytes(),
                    "the signature itself is excluded from signed bytes");
            assertFalse(Arrays.equals(original.toBytes(), decoded.toBytes()),
                    "the changed signature remains part of the wire packet");
        });
    }

    private static void versionTwoRejectsWrongKemCiphertextLengthsOnTheWire() {
        test("v2 wire decoder requires the KEM ciphertext length to be exactly 1088", () -> {
            byte[] wire = hybridSample().toBytes();
            for (int length : new int[] {0, 1, 1087, 1089, 65535}) {
                byte[] malformed = wire.clone();
                writeUnsignedShort(malformed, KEM_CIPHERTEXT_LENGTH_OFFSET, length);
                assertRejected(malformed, "KEM ciphertext length " + length);
            }
        });
    }

    private static void versionTwoRejectsTruncationAtEveryByte() {
        test("v2 decoder rejects every proper prefix of a valid packet", () -> {
            byte[] wire = hybridSample().toBytes();
            for (int length = 0; length < wire.length; length++) {
                assertRejected(Arrays.copyOf(wire, length), "truncation to " + length + " bytes");
            }
            assertRejected(removeByte(wire, KEM_KEY_ID_OFFSET + 7), "byte removed from key id");
            assertRejected(removeByte(wire, IV_OFFSET + 7), "byte removed from IV");
        });
    }

    private static void versionTwoRejectsTrailingData() {
        test("v2 decoder rejects zero and nonzero trailing data", () -> {
            byte[] wire = hybridSample().toBytes();
            assertRejected(append(wire, (byte) 0), "one zero trailing byte");
            assertRejected(append(wire, (byte) 0x80), "one nonzero trailing byte");
            assertRejected(Arrays.copyOf(wire, wire.length + 17), "seventeen trailing bytes");
        });
    }

    private static Envelope legacySample() {
        int seed = 3;
        return new Envelope(1_700_000_000_000L + seed, 1_700_003_600_000L + seed,
                fill(16, seed), fill(32, seed + 1), fill(32, seed + 2), fill(65, seed + 3),
                fill(65, seed + 4), fill(12, seed + 5), fill(180, seed + 6), fill(70, seed + 7));
    }

    private static Envelope hybridSample() {
        int seed = 41;
        return new Envelope(Envelope.HYBRID_VERSION,
                1_700_000_000_000L + seed, 1_700_003_600_000L + seed,
                fill(16, seed), fill(32, seed + 1), fill(32, seed + 2), fill(65, seed + 3),
                fill(65, seed + 4), fill(32, seed + 5), fill(1088, seed + 6),
                fill(12, seed + 7), fill(180, seed + 8), fill(70, seed + 9));
    }

    private static Envelope hybridWith(byte[] keyId, byte[] kemCiphertext,
                                       byte[] iv, byte[] ciphertext) {
        Envelope sample = hybridSample();
        return new Envelope(Envelope.HYBRID_VERSION, sample.createdAtMillis(), sample.expiresAtMillis(),
                sample.messageId(), sample.senderId(), sample.recipientId(), sample.senderPublicKey(),
                sample.ephemeralPublicKey(), keyId, kemCiphertext, iv, ciphertext, sample.signature());
    }

    private static Envelope withVersion(byte version) {
        Envelope sample = hybridSample();
        return new Envelope(version, sample.createdAtMillis(), sample.expiresAtMillis(),
                sample.messageId(), sample.senderId(), sample.recipientId(), sample.senderPublicKey(),
                sample.ephemeralPublicKey(), sample.kemKeyId(), sample.kemCiphertext(), sample.iv(),
                sample.ciphertext(), sample.signature());
    }

    private static Envelope versionOneWithHybridFields(byte[] keyId, byte[] kemCiphertext) {
        Envelope sample = legacySample();
        return new Envelope(Envelope.VERSION, sample.createdAtMillis(), sample.expiresAtMillis(),
                sample.messageId(), sample.senderId(), sample.recipientId(), sample.senderPublicKey(),
                sample.ephemeralPublicKey(), keyId, kemCiphertext, sample.iv(), sample.ciphertext(),
                sample.signature());
    }

    private static void assertSameFields(Envelope expected, Envelope actual) {
        assertEquals(Long.valueOf(expected.createdAtMillis()), Long.valueOf(actual.createdAtMillis()));
        assertEquals(Long.valueOf(expected.expiresAtMillis()), Long.valueOf(actual.expiresAtMillis()));
        assertEquals(expected.messageIdHex(), actual.messageIdHex());
        assertEquals(expected.senderIdHex(), actual.senderIdHex());
        assertEquals(expected.recipientIdHex(), actual.recipientIdHex());
        assertArrayEquals(expected.senderPublicKey(), actual.senderPublicKey(), "sender public key");
        assertArrayEquals(expected.ephemeralPublicKey(), actual.ephemeralPublicKey(), "ephemeral public key");
        assertSameHybridFields(expected, actual);
        assertArrayEquals(expected.ciphertext(), actual.ciphertext(), "payload ciphertext");
        assertArrayEquals(expected.signature(), actual.signature(), "signature");
    }

    private static void assertSameHybridFields(Envelope expected, Envelope actual) {
        assertArrayEquals(expected.kemKeyId(), actual.kemKeyId(), "KEM key id");
        assertArrayEquals(expected.kemCiphertext(), actual.kemCiphertext(), "KEM ciphertext");
        assertArrayEquals(expected.iv(), actual.iv(), "IV");
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual, String what) {
        assertTrue(Arrays.equals(expected, actual), what + " differs");
    }

    private static int readUnsignedShort(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }

    private static void writeUnsignedShort(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 8);
        bytes[offset + 1] = (byte) value;
    }

    private static byte[] append(byte[] bytes, byte value) {
        byte[] longer = Arrays.copyOf(bytes, bytes.length + 1);
        longer[bytes.length] = value;
        return longer;
    }

    private static byte[] removeByte(byte[] bytes, int index) {
        byte[] shortened = new byte[bytes.length - 1];
        System.arraycopy(bytes, 0, shortened, 0, index);
        System.arraycopy(bytes, index + 1, shortened, index, bytes.length - index - 1);
        return shortened;
    }

    private static void assertRejected(byte[] bytes, String what) {
        try {
            Envelope.fromBytes(bytes);
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected malformed envelope rejection: " + what);
    }

    private static String base64Url(byte[] bytes) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    private static byte[] fill(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (seed * 31 + i * 7 + 13);
        }
        return bytes;
    }
}
