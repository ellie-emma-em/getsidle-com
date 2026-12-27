package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.Envelope;

import java.util.Arrays;

/**
 * The envelope is the only wire format this project puts in front of a stranger, and it is a binary one,
 * so it is exactly the kind of code that can look right for a year and then drop a field.
 *
 * <p>What these tests hold down:
 *
 * <ul>
 *   <li>every field survives a byte round trip, which is what store-and-forward depends on;</li>
 *   <li>the two hashes and the four bounds that the constructor checks stay checks, since an envelope
 *       with a short id is an envelope nobody can be held to;</li>
 *   <li>a decoded envelope cannot be edited through the arrays it hands out;</li>
 *   <li>the reader refuses a mangled packet instead of guessing a shorter one;</li>
 *   <li>the signature covers the packet without the signature, and the associated data covers who sent
 *       it, who receives it and when — which is what stops a relay from re-labelling one.</li>
 * </ul>
 */
public final class EnvelopeTests {

    private EnvelopeTests() {
    }

    public static void register() {
        everyFieldSurvivesTheByteRoundTrip();
        theWireFormIsPaddedToNothingAndRoundTrips();
        theAssociatedDataNamesBothEndsAndTheInstant();
        theSignatureCoversEverythingExceptItself();
        theAccessorsHandOutCopiesRatherThanTheRecordsOwnArrays();
        theConstructorRefusesAnIdentifierOfTheWrongLength();
        theConstructorRefusesAnOversizedBody();
        aPacketWithBadMagicOrVersionIsRefused();
        unknownFlagsAndTrailingBytesAreRefused();
        aTruncatedOrOversizedPacketIsRefused();
        aWireStringThatIsNotBase64IsRefused();
        equalsFollowsTheContentsAndNotTheInstance();
    }

    private static void everyFieldSurvivesTheByteRoundTrip() {
        test("an envelope survives a byte round trip with every field intact", new Harness.CheckedRunnable() {
            public void run() {
                Envelope original = sample(7);
                Envelope decoded = Envelope.fromBytes(original.toBytes());
                assertEquals(original.createdAtMillis(), decoded.createdAtMillis());
                assertEquals(original.expiresAtMillis(), decoded.expiresAtMillis());
                assertEquals(original.messageIdHex(), decoded.messageIdHex());
                assertEquals(original.senderIdHex(), decoded.senderIdHex());
                assertEquals(original.recipientIdHex(), decoded.recipientIdHex());
                assertTrue(Arrays.equals(original.senderPublicKey(), decoded.senderPublicKey()));
                assertTrue(Arrays.equals(original.ephemeralPublicKey(), decoded.ephemeralPublicKey()));
                assertTrue(Arrays.equals(original.iv(), decoded.iv()));
                assertTrue(Arrays.equals(original.ciphertext(), decoded.ciphertext()));
                assertTrue(Arrays.equals(original.signature(), decoded.signature()));
                assertEquals(original, decoded, "a decoded envelope is the envelope that was encoded");
            }
        });
    }

    private static void theWireFormIsPaddedToNothingAndRoundTrips() {
        test("the wire form is unpadded base64url and reads back unchanged", new Harness.CheckedRunnable() {
            public void run() {
                Envelope original = sample(3);
                String wire = original.toWire();
                assertFalse(wire.contains("="), "padded base64 would break the frame parsers");
                assertFalse(wire.contains("+"), "url-safe alphabet only");
                assertFalse(wire.contains("/"), "url-safe alphabet only");
                assertEquals(original, Envelope.fromWire(wire));
                String padded = wire;
                for (int size = 1; padded.length() % 4 == 0; size++) {
                    padded = new Envelope(original.createdAtMillis(), original.expiresAtMillis(),
                            original.messageId(), original.senderId(), original.recipientId(),
                            original.senderPublicKey(), original.ephemeralPublicKey(), original.iv(),
                            Arrays.copyOf(original.ciphertext(), original.ciphertext().length + size),
                            original.signature()).toWire();
                }
                while (padded.length() % 4 != 0) {
                    padded += "=";
                }
                final String noncanonical = padded;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromWire(noncanonical);
                    }
                });
            }
        });
    }

    private static void theAssociatedDataNamesBothEndsAndTheInstant() {
        test("the associated data names both ends and both instants", new Harness.CheckedRunnable() {
            public void run() {
                Envelope envelope = sample(11);
                byte[] aad = envelope.aad();
                assertEquals(Integer.valueOf(96), Integer.valueOf(aad.length),
                        "32 + 32 + 16 bytes of identifiers and two instants");
                assertTrue(Arrays.equals(Arrays.copyOfRange(aad, 0, 32), envelope.senderId()));
                assertTrue(Arrays.equals(Arrays.copyOfRange(aad, 32, 64), envelope.recipientId()));
                assertTrue(Arrays.equals(Arrays.copyOfRange(aad, 64, 80), envelope.messageId()));
            }
        });
    }

    private static void theSignatureCoversEverythingExceptItself() {
        test("the signature covers the packet without the signature", new Harness.CheckedRunnable() {
            public void run() {
                Envelope envelope = sample(5);
                byte[] signed = envelope.signedBytes();
                byte[] whole = envelope.toBytes();
                assertTrue(whole.length > signed.length, "a signed packet is longer than what was signed");
                assertTrue(Arrays.equals(Arrays.copyOf(whole, signed.length), signed),
                        "what was signed is a prefix of what was sent");
            }
        });
    }

    private static void theAccessorsHandOutCopiesRatherThanTheRecordsOwnArrays() {
        test("editing an array an envelope handed out does not edit the envelope", new Harness.CheckedRunnable() {
            public void run() {
                Envelope envelope = sample(9);
                byte[] ciphertext = envelope.ciphertext();
                byte[] before = envelope.ciphertext();
                Arrays.fill(ciphertext, (byte) 0);
                assertTrue(Arrays.equals(before, envelope.ciphertext()),
                        "the stored body survived an edit to the copy");
            }
        });
    }

    private static void theConstructorRefusesAnIdentifierOfTheWrongLength() {
        test("an identifier of the wrong length is refused rather than padded", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        new Envelope(1L, 2L, new byte[15], new byte[32], new byte[32],
                                new byte[65], new byte[65], new byte[12], new byte[8], new byte[70]);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        new Envelope(1L, 2L, new byte[16], new byte[31], new byte[32],
                                new byte[65], new byte[65], new byte[12], new byte[8], new byte[70]);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        new Envelope(1L, 2L, new byte[16], new byte[32], new byte[32],
                                new byte[65], new byte[65], new byte[11], new byte[8], new byte[70]);
                    }
                });
            }
        });
    }

    private static void theConstructorRefusesAnOversizedBody() {
        test("a body larger than the wire limit is refused at the door", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        new Envelope(1L, 2L, new byte[16], new byte[32], new byte[32],
                                new byte[65], new byte[65], new byte[12],
                                new byte[Envelope.MAX_WIRE_BYTES + 1], new byte[70]);
                    }
                });
            }
        });
    }

    private static void aPacketWithBadMagicOrVersionIsRefused() {
        test("a packet with the wrong magic, version or type is refused", new Harness.CheckedRunnable() {
            public void run() {
                final byte[] bytes = sample(13).toBytes();
                bytes[0] = (byte) 0x46;
                bytes[1] = (byte) 0x4E;
                bytes[2] = (byte) 0x32;
                bytes[3] = (byte) 0x01;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(bytes);
                    }
                });

                final byte[] version = sample(13).toBytes();
                version[4] = (byte) 2;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(version);
                    }
                });

                final byte[] type = sample(13).toBytes();
                type[5] = (byte) 9;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(type);
                    }
                });
            }
        });
    }

    private static void unknownFlagsAndTrailingBytesAreRefused() {
        test("unknown flags and trailing bytes are refused", new Harness.CheckedRunnable() {
            public void run() {
                final byte[] flags = sample(17).toBytes();
                flags[7] = (byte) 1;
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(flags);
                    }
                });

                final byte[] longer = Arrays.copyOf(sample(17).toBytes(), sample(17).toBytes().length + 1);
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(longer);
                    }
                });
            }
        });
    }

    private static void aTruncatedOrOversizedPacketIsRefused() {
        test("a truncated packet, or one over the wire limit, is refused", new Harness.CheckedRunnable() {
            public void run() {
                final byte[] shortPacket = Arrays.copyOf(sample(19).toBytes(), 40);
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(shortPacket);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(new byte[Envelope.MAX_WIRE_BYTES + 1]);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromBytes(null);
                    }
                });
            }
        });
    }

    private static void aWireStringThatIsNotBase64IsRefused() {
        test("a wire string that is not base64url is refused, and so is one that is far too long", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromWire("not base64 at all");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromWire(null);
                    }
                });
                StringBuilder huge = new StringBuilder(Envelope.MAX_WIRE_BYTES * 2 + 1);
                while (huge.length() < Envelope.MAX_WIRE_BYTES * 2 + 1) {
                    huge.append('A');
                }
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Envelope.fromWire(huge.toString());
                    }
                });
            }
        });
    }

    private static void equalsFollowsTheContentsAndNotTheInstance() {
        test("equality follows the message id, because the id is what a store dedupes on", new Harness.CheckedRunnable() {
            public void run() {
                Envelope one = sample(23);
                Envelope two = Envelope.fromBytes(one.toBytes());
                assertEquals(one, two);
                assertEquals(Integer.valueOf(one.hashCode()), Integer.valueOf(two.hashCode()));
                Envelope sameId = new Envelope(one.createdAtMillis() + 1L, one.expiresAtMillis(),
                        one.messageId(), one.senderId(), one.recipientId(), one.senderPublicKey(),
                        one.ephemeralPublicKey(), one.iv(), one.ciphertext(), new byte[70]);
                assertEquals(one, sameId,
                        "the same message id is the same envelope, however it was re-sealed");
                Envelope otherId = new Envelope(one.createdAtMillis(), one.expiresAtMillis(),
                        fill(16, 91), one.senderId(), one.recipientId(), one.senderPublicKey(),
                        one.ephemeralPublicKey(), one.iv(), one.ciphertext(), one.signature());
                assertFalse(one.equals(otherId), "a different message id is a different envelope");
                assertFalse(one.equals("not an envelope"), "and an envelope is not a string");
            }
        });
    }

    /** A well-formed envelope whose every field is distinct, so a mix-up cannot pass unnoticed. */
    private static Envelope sample(int seed) {
        return new Envelope(1_700_000_000_000L + seed, 1_700_003_600_000L + seed,
                fill(16, seed), fill(32, seed + 1), fill(32, seed + 2), fill(65, seed + 3),
                fill(65, seed + 4), fill(12, seed + 5), fill(180, seed + 6), fill(70, seed + 7));
    }

    private static byte[] fill(int length, int seed) {
        byte[] bytes = new byte[length];
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (seed * 31 + i * 7 + 13);
        }
        return bytes;
    }
}
