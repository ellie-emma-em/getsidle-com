package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.Profile;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;

/**
 * A name is the one field in this app a person reads before deciding to open a message, so the tests here
 * are about the two ways a name can lie: by belonging to somebody else's key, and by being edited in
 * flight.
 *
 * <p>There is no cryptography in the core, so what is exercised is the framing: the claim is bound to a
 * hash, the signature covers the hash as well as the name, a name that cannot be displayed is refused
 * rather than stored, and a claim that does not check out is refused by name — {@link Profile#requireSigned}
 * returns nothing at all rather than a "probably".
 */
public final class ProfileTests {

    /** Stands in for ECDSA: a digest of the claim, checked the same way it was made. */
    private static final Profile.Signer SIGNER = new Profile.Signer() {
        public byte[] sign(byte[] payload) throws Exception {
            return MessageDigest.getInstance("SHA-256").digest(payload);
        }
    };

    private static final Profile.Checker CHECKER = new Profile.Checker() {
        public boolean verify(byte[] payload, byte[] signature) throws Exception {
            return Arrays.equals(MessageDigest.getInstance("SHA-256").digest(payload), signature);
        }
    };

    /** The signer of a different phone: it signs with its own idea of a claim. */
    private static final Profile.Checker STRANGER = new Profile.Checker() {
        public boolean verify(byte[] payload, byte[] signature) throws Exception {
            return false;
        }
    };

    private ProfileTests() {
    }

    public static void register() {
        aSignedClaimSurvivesTheWire();
        theSignatureCoversTheHashAsWellAsTheName();
        aNameIsTrimmedBeforeItIsSignedAndShown();
        aNameThatCannotBeDisplayedIsRefused();
        controlCharactersAtTheEdgesAreTrimmedAway();
        theChosenNameIsThePublishedName();
        aNameHasALengthLimit();
        anIdentityHashMustBeLowercaseHexOfTheRightLength();
        aPhotoDigestIsEitherAbsentOrAFullDigest();
        aClaimFromAnotherKeyIsRefused();
        anEditedInstantIsRefused();
        aNewerClaimSupersedesAndAnEqualOneDoesNot();
        aClaimIsNotMistakenForTypedText();
        aFrameWithMissingFieldsOrBadBase64IsRefused();
        aSignatureIsNeverPrinted();
    }

    private static void aSignedClaimSurvivesTheWire() {
        test("a signed claim is readable again from the wire, byte for byte", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile signed = Profile.sign(hash("a"), "Ruth", 1_700_000_000_000L, "", SIGNER);
                Profile read = Profile.decode(signed.encode());
                assertEquals(signed, read);
                assertEquals("Ruth", read.name());
                assertEquals(hash("a"), read.identityHash());
                assertEquals(Long.valueOf(1_700_000_000_000L), Long.valueOf(read.updatedAtMillis()));
                assertFalse(read.hasPhoto(), "no portrait was announced");
                assertEquals("", read.photoDigest());
                assertTrue(assertSameBytes(signed.payload(), read.payload()),
                        "the claim is what was signed");
            }
        });
    }

    private static void theSignatureCoversTheHashAsWellAsTheName() {
        test("the same name on another hash is a different claim, and its signature does not carry", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile ruth = Profile.sign(hash("a"), "Ruth", 5L, "", SIGNER);
                Profile impostor = Profile.sign(hash("b"), "Ruth", 5L, "", SIGNER);
                assertFalse(assertSameBytes(ruth.payload(), impostor.payload()),
                        "the hash is inside what was signed");
                assertFalse(assertSameBytes(ruth.signature(), impostor.signature()),
                        "so the same name on another key signs differently");
                // The frame names its hash; taking Ruth's frame and rewriting the hash breaks the pair.
                String tampered = ruth.encode().replace(hash("a"), hash("b"));
                Profile claimed = Profile.decode(tampered);
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        Profile.decode(tampered).requireSigned(CHECKER);
                    }
                });
                assertEquals(hash("b"), claimed.identityHash(), "the frame was refused for its signature, "
                        + "not for its grammar");
            }
        });
    }

    private static void aNameIsTrimmedBeforeItIsSignedAndShown() {
        test("a name is trimmed before it is signed, so the claim and the display agree", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile padded = Profile.sign(hash("a"), "   Ruth  ", 5L, "", SIGNER);
                assertEquals("Ruth", padded.name());
                String frame = padded.encode();
                assertFalse(frame.contains("  Ruth"), "the padding never reaches the wire");
                assertEquals("Ruth", Profile.decode(frame).name());
                assertEquals(padded, Profile.decode(frame).requireSigned(CHECKER));
            }
        });
    }

    private static void aNameThatCannotBeDisplayedIsRefused() {
        test("a name that cannot be displayed honestly is refused", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                assertRefusedName("");
                assertRefusedName("   ");
                assertRefusedName("Ruth|Smith");
                assertRefusedName("Ruth\nSmith");
                assertRefusedName("Ruth\u0007Smith");
                assertRefusedName("Ruth\u007f");
                assertRefusedName(null);
            }
        });
    }

    private static void theChosenNameIsThePublishedName() {
        test("a name typed here is cleaned by the same rule that checks one arriving", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                assertEquals("Ruth", Profile.cleanName("  Ruth  "));
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        Profile.cleanName("   ");
                    }
                });
            }
        });
    }

    private static void controlCharactersAtTheEdgesAreTrimmedAway() {
        test("a control character at the edge is trimmed away rather than refused", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile padded = Profile.sign(hash("a"), "\u0007Ruth\u0007", 5L, "", SIGNER);
                assertEquals("Ruth", padded.name(), "trim removes what a screen cannot show anyway");
            }
        });
    }

    private static void aNameHasALengthLimit() {
        test("a name is at most the stated number of characters, and exactly that is allowed", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                char[] longest = new char[Profile.MAX_NAME_CHARS];
                Arrays.fill(longest, 'a');
                Profile allowed = Profile.sign(hash("a"), new String(longest), 5L, "", SIGNER);
                assertEquals(Integer.valueOf(Profile.MAX_NAME_CHARS),
                        Integer.valueOf(allowed.name().length()));
                final String tooLong = new String(longest) + "a";
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        Profile.sign(hash("a"), tooLong, 5L, "", SIGNER);
                    }
                });
            }
        });
    }

    private static void anIdentityHashMustBeLowercaseHexOfTheRightLength() {
        test("an identity hash must be 64 lowercase hex characters", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                assertRefusedHash("0123456789abcdef");
                assertRefusedHash("0123456789ABCDEF0123456789abcdef0123456789abcdef0123456789abcdef");
                assertRefusedHash("zz23456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef");
            }
        });
    }

    private static void aPhotoDigestIsEitherAbsentOrAFullDigest() {
        test("a photo digest is either absent or a full lowercase digest", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile withPortrait = Profile.sign(hash("a"), "Ruth", 5L, hash("pic"), SIGNER);
                assertTrue(withPortrait.hasPhoto());
                Profile read = Profile.decode(withPortrait.encode());
                assertEquals(hash("pic"), read.photoDigest());
                assertTrue(read.hasPhoto());
                assertTrue(assertSameBytes(withPortrait.payload(), read.payload()),
                        "the digest is signed along with the name");
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        Profile.sign(hash("a"), "Ruth", 5L, "abc", SIGNER);
                    }
                });
            }
        });
    }

    private static void aClaimFromAnotherKeyIsRefused() {
        test("a claim whose signature does not check out is refused, not shown", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                final Profile signed = Profile.sign(hash("a"), "Ruth", 5L, "", SIGNER);
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        signed.requireSigned(STRANGER);
                    }
                });
                assertEquals(signed, signed.requireSigned(CHECKER), "the honest answer passes");
            }
        });
    }

    private static void anEditedInstantIsRefused() {
        test("an edited instant is refused: a name cannot be made to look fresh", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile signed = Profile.sign(hash("a"), "Ruth", 5L, "", SIGNER);
                String frame = signed.encode().replace("|5|", "|9|");
                final Profile edited = Profile.decode(frame);
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() throws Exception {
                        Profile.decode(frame).requireSigned(CHECKER);
                    }
                });
                assertEquals(Long.valueOf(9L), Long.valueOf(edited.updatedAtMillis()),
                        "the edit parsed; only the signature noticed");
            }
        });
    }

    private static void aNewerClaimSupersedesAndAnEqualOneDoesNot() {
        test("a newer claim supersedes; an equal or older one does not", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile older = Profile.sign(hash("a"), "Ruth", 5L, "", SIGNER);
                Profile newer = Profile.sign(hash("a"), "Ruth Smith", 9L, "", SIGNER);
                assertTrue(newer.supersedes(older));
                assertFalse(older.supersedes(newer), "a rename is not undone by an old frame");
                assertFalse(newer.supersedes(newer), "the same instant changes nothing, so a replay is a no-op");
                Profile otherKey = Profile.sign(hash("b"), "Ruth", 99L, "", SIGNER);
                assertFalse(otherKey.supersedes(older), "a claim only supersedes its own hash");
                assertTrue(older.supersedes(null), "the first claim is always adopted");
            }
        });
    }

    private static void aClaimIsNotMistakenForTypedText() {
        test("a claim frame is not mistaken for typed text, and a long frame is refused", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile signed = Profile.sign(hash("a"), "Ruth", 5L, "", SIGNER);
                assertTrue(Profile.looksLikeProfileFrame(signed.encode()));
                assertFalse(Profile.looksLikeProfileFrame("hello"));
                assertFalse(Profile.looksLikeProfileFrame(null));
                StringBuilder longFrame = new StringBuilder(Profile.MARKER);
                while (longFrame.length() <= Profile.MAX_FRAME_CHARS) {
                    longFrame.append('a');
                }
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Profile.decode(longFrame.toString());
                    }
                });
            }
        });
    }

    private static void aFrameWithMissingFieldsOrBadBase64IsRefused() {
        test("a frame with missing fields, a bad instant or a bad signature is refused", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Profile.decode(Profile.MARKER + hash("a") + "|Ruth|5|");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Profile.decode(Profile.MARKER + hash("a") + "|Ruth|soon|-|AAAA");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Profile.decode(Profile.MARKER + hash("a") + "|Ruth|5|-|not base64");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        Profile.decode("Ruth|this is not a frame");
                    }
                });
            }
        });
    }

    private static void aSignatureIsNeverPrinted() {
        test("printing a profile prints the name and the hash, never the signature", new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile signed = Profile.sign(hash("a"), "Ruth", 5L, hash("pic"), SIGNER);
                String printed = signed.toString();
                assertTrue(printed.contains("Ruth"));
                assertTrue(printed.contains(hash("a").substring(0, 8)));
                assertTrue(printed.contains("portrait"), "a portrait claim says so");
                String encodedSignature = Profile.decode(signed.encode()).encode();
                int signatureStart = encodedSignature.lastIndexOf('|') + 1;
                assertFalse(printed.contains(encodedSignature.substring(signatureStart)),
                        "the signature stays out of logs and screenshots");
            }
        });
    }

    private static void assertRefusedName(final String name) {
        Class<? extends Throwable> expected =
                name == null ? NullPointerException.class : IllegalArgumentException.class;
        assertThrows(expected, new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile.sign(hash("a"), name, 5L, "", SIGNER);
            }
        });
    }

    private static void assertRefusedHash(final String identityHash) {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() throws Exception {
                Profile.sign(identityHash, "Ruth", 5L, "", SIGNER);
            }
        });
    }

    private static boolean assertSameBytes(byte[] left, byte[] right) {
        return Arrays.equals(left, right);
    }

    /** A stable 64-hex stand-in for a real identity hash. */
    static String hash(String label) {
        try {
            return hex(MessageDigest.getInstance("SHA-256")
                    .digest(label.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is required of every JRE", impossible);
        }
    }

    static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            out.append(Character.forDigit((b >> 4) & 0xf, 16));
            out.append(Character.forDigit(b & 0xf, 16));
        }
        return out.toString();
    }
}
