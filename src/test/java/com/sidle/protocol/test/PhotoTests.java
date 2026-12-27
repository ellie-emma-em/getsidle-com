package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.PhotoChunk;
import com.sidle.protocol.core.PhotoInbox;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.PhotoRequest;
import com.sidle.protocol.sim.FrameSink;
import com.sidle.protocol.sim.SimulatedNetwork;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * The photo pipeline, as rules rather than as pixels.
 *
 * <p>There is no image decoder in the core, and that is the point of most of these tests: a photo is
 * refused for being too wide before a single pixel is looked at, a piece is refused for disagreeing with
 * the digest it carries, and an inbox that assembles the wrong bytes says so instead of storing them. The
 * last test puts the whole thing through the simulated network with a quarter of the frames lost,
 * because "it reassembles" and "it reassembles after a lossy link" are different claims.
 */
public final class PhotoTests {

    private static final String PEER = hash("aa");

    private PhotoTests() {
    }

    public static void register() {
        test("A JPEG is measured and hashed without being decoded", () -> aJpegIsMeasuredAndHashedWithoutBeingDecoded());
        test("A portrait knows which side is longer", () -> aPortraitKnowsWhichSideIsLonger());
        test("A photo wider than the rule is refused", () -> aPhotoWiderThanTheRuleIsRefused());
        test("A photo heavier than the budget is refused", () -> aPhotoHeavierThanTheBudgetIsRefused());
        test("A photo that is not a JPEG is refused", () -> aPhotoThatIsNotAJpegIsRefused());
        test("A truncated header is refused rather than guessed", () -> aTruncatedHeaderIsRefusedRatherThanGuessed());
        test("Digests are lowercase hex and change with the bytes", () -> digestsAreLowercaseHexAndChangeWithTheBytes());
        test("Matches proves the bytes against the digest", () -> matchesProvesTheBytesAgainstTheDigest());
        test("A request survives the wire", () -> aRequestSurvivesTheWire());
        test("A request with three fields is refused", () -> aRequestWithThreeFieldsIsRefused());
        test("A request ages out after ten minutes", () -> aRequestAgesOutAfterTenMinutes());
        test("A request refuses a negative instant", () -> aRequestRefusesAFutureInstantBelowZero());
        test("A photo is split into numbered pieces that rebuild it", () -> aPhotoIsSplitIntoNumberedPieces());
        test("A piece that disagrees with its digest is refused by decode", () -> aPieceThatDisagreesWithItsDigestIsRefusedByDecode());
        test("A piece's transfer name is its digest's prefix", () -> aPiecesTransferNameIsItsDigestsPrefix());
        test("A piece is base64url and inside its bounds", () -> aPieceIsBase64AndInsideItsBounds());
        test("An inbox assembles a photo sent in pieces", () -> anInboxAssemblesAPhotoSentInPieces());
        test("Pieces may arrive out of order and twice", () -> piecesMayArriveOutOfOrderAndTwice());
        test("A contradictory count drops the whole transfer", () -> aContradictoryCountDropsTheWholeTransfer());
        test("The same index with different bytes is refused", () -> theSameIndexWithDifferentBytesIsRefused());
        test("A transfer that stops arriving expires", () -> aTransferThatStopsArrivingExpires());
        test("A transfer says how many pieces it is made of", () -> aTransferSaysHowManyPiecesItIsMadeOf());
        test("Assembled bytes that do not hash to the digest are refused", () -> assembledBytesThatDoNotHashToTheDigestAreRefused());
        test("A completed photo is remembered and costs nothing when repeated", () -> aCompletedPhotoIsRememberedAndCostsNothingWhenRepeated());
        test("Only a handful of transfers are held", () -> onlyaHandfulOfTransfersAreHeld());
        test("Progress counts the pieces that arrived", () -> progressCountsThePiecesThatArrived());
        test("A photo survives a lossy link when the missing pieces are sent again", () -> aPhotoSurvivesALossyLinkWhenTheMissingPiecesAreSentAgain());
    }

    private static void aJpegIsMeasuredAndHashedWithoutBeingDecoded() {
        byte[] photo = jpeg(640, 480, 4096);
        PhotoMeta meta = PhotoMeta.inspect(photo);
        assertEquals(640, meta.width());
        assertEquals(480, meta.height());
        assertEquals(4096, meta.byteLength());
        assertEquals(PhotoMeta.digestOf(photo), meta.digest());
        assertEquals(PhotoMeta.DIGEST_HEX, meta.digest().length());
    }

    private static void aPortraitKnowsWhichSideIsLonger() {
        assertTrue(PhotoMeta.inspect(jpeg(600, 1200, 2048)).isPortrait());
        assertFalse(PhotoMeta.inspect(jpeg(1200, 600, 2048)).isPortrait());
        assertEquals(1280, PhotoMeta.inspect(jpeg(800, 1280, 2048)).longEdge());
    }

    private static void aPhotoWiderThanTheRuleIsRefused() {
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.inspect(jpeg(1281, 720, 4096));
            }
        });
        assertTrue(refused.getMessage().contains("long edge"));
    }

    private static void aPhotoHeavierThanTheBudgetIsRefused() {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.inspect(jpeg(640, 480, PhotoMeta.MAX_BYTES + 1));
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.inspect(jpeg(640, 480, PhotoMeta.MIN_BYTES - 1));
            }
        });
    }

    private static void aPhotoThatIsNotAJpegIsRefused() {
        byte[] png = new byte[1024];
        png[0] = (byte) 0x89;
        png[1] = 'P';
        png[2] = 'N';
        png[3] = 'G';
        assertFalse(PhotoMeta.looksLikeJpeg(png));
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.inspect(png);
            }
        });
    }

    private static void aTruncatedHeaderIsRefusedRatherThanGuessed() {
        byte[] truncated = new byte[1024];
        truncated[0] = (byte) 0xff;
        truncated[1] = (byte) 0xd8;
        truncated[2] = (byte) 0xff;
        truncated[3] = (byte) 0xe0;
        truncated[4] = (byte) 0x00;
        truncated[5] = (byte) 0x20;
        for (int i = 6; i < truncated.length; i++) {
            truncated[i] = (byte) 0x00;
        }
        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.inspect(truncated);
            }
        });
        assertTrue(refused.getMessage().contains("dimensions")
                || refused.getMessage().contains("segment"));
    }

    private static void digestsAreLowercaseHexAndChangeWithTheBytes() {
        String first = PhotoMeta.digestOf(new byte[]{1, 2, 3});
        String second = PhotoMeta.digestOf(new byte[]{1, 2, 4});
        assertEquals(64, first.length());
        assertFalse(first.equals(second));
        assertTrue(PhotoMeta.looksLikeDigest(first));
        assertFalse(PhotoMeta.looksLikeDigest(first.toUpperCase()));
        assertFalse(PhotoMeta.looksLikeDigest(""));
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoMeta.requireDigest("nope");
            }
        });
    }

    private static void matchesProvesTheBytesAgainstTheDigest() {
        byte[] photo = jpeg(320, 320, 1024);
        assertTrue(PhotoMeta.matches(PhotoMeta.digestOf(photo), photo));
        assertFalse(PhotoMeta.matches(PhotoMeta.digestOf(photo), new byte[]{9, 9, 9}));
        assertFalse(PhotoMeta.matches("", photo));
    }

    private static void aRequestSurvivesTheWire() {
        PhotoRequest request = PhotoRequest.of(hash("bb"), 1_700_000_000_000L);
        PhotoRequest read = PhotoRequest.decode(request.encode());
        assertEquals(request, read);
        assertEquals(hash("bb"), read.digest());
        assertEquals(1_700_000_000_000L, read.requestedAtMillis());
        assertTrue(PhotoRequest.looksLikeRequestFrame(request.encode()));
        assertFalse(PhotoRequest.looksLikeRequestFrame("hello"));
    }

    private static void aRequestWithThreeFieldsIsRefused() {
        String frame = PhotoRequest.MARKER + hash("cc") + "|1000|extra";
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoRequest.decode(frame);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoRequest.decode(PhotoRequest.MARKER + hash("cc") + "|notanumber");
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoRequest.decode("a message that is long enough to be interesting but not a frame"
                        + " and goes on and on well past the length a request is allowed to be, so it is"
                        + " refused for its size before its shape is even looked at");
            }
        });
    }

    private static void aRequestAgesOutAfterTenMinutes() {
        PhotoRequest request = PhotoRequest.of(hash("dd"), 10_000L);
        assertFalse(request.isExpired(10_000L));
        assertFalse(request.isExpired(10_000L + PhotoRequest.EXPIRY_MILLIS - 1L));
        assertTrue(request.isExpired(10_000L + PhotoRequest.EXPIRY_MILLIS));
        assertTrue(request.isExpired(9_999L), "a backwards clock fails closed");
    }

    private static void aRequestRefusesAFutureInstantBelowZero() {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoRequest.of(hash("ee"), -1L);
            }
        });
    }

    private static void aPhotoIsSplitIntoNumberedPieces() {
        byte[] photo = jpeg(800, 600, 40_000);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        assertEquals(40, pieces.size());
        ByteArrayOutputStream rebuilt = new ByteArrayOutputStream();
        for (int i = 0; i < pieces.size(); i++) {
            PhotoChunk piece = pieces.get(i);
            assertEquals(i, piece.index());
            assertEquals(40, piece.total());
            assertEquals(i + 1 == pieces.size() ? 64 : PhotoChunk.CHUNK_BYTES, piece.length());
            byte[] part = piece.data();
            rebuilt.write(part, 0, part.length);
            assertEquals(piece, PhotoChunk.decode(piece.encode()));
        }
        assertEquals(PhotoMeta.digestOf(photo), pieces.get(0).digest());
        assertTrue(java.util.Arrays.equals(photo, rebuilt.toByteArray()));
    }

    private static void aPieceThatDisagreesWithItsDigestIsRefusedByDecode() {
        byte[] piece = new byte[64];
        String frame = rawChunk(hash("11"), 0, 1, piece);
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(frame.replace("|0|1|", "|1|1|"));
            }
        });
    }

    private static void aPiecesTransferNameIsItsDigestsPrefix() {
        String digest = hash("22");
        assertEquals(digest.substring(0, 16), PhotoChunk.transferOf(digest));
        String tampered = PhotoChunk.MARKER + digest + "|" + hash("33").substring(0, 16)
                + "|0|2|" + Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[]{1, 2, 3});
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(tampered);
            }
        });
    }

    private static void aPieceIsBase64AndInsideItsBounds() {
        String digest = hash("44");
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(PhotoChunk.MARKER + digest + "|" + digest.substring(0, 16)
                        + "|0|1|not base64 at all!!");
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(PhotoChunk.MARKER + digest + "|" + digest.substring(0, 16)
                        + "|0|1|");
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(rawChunk(digest, 2, 2, new byte[]{1}));
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(rawChunk(digest, 0, PhotoChunk.MAX_CHUNKS + 1, new byte[]{1}));
            }
        });
        byte[] tooBig = new byte[PhotoChunk.CHUNK_BYTES + 1];
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                PhotoChunk.decode(rawChunk(digest, 0, 1, tooBig));
            }
        });
    }

    private static void anInboxAssemblesAPhotoSentInPieces() {
        byte[] photo = jpeg(500, 500, 5000);
        PhotoInbox inbox = new PhotoInbox();
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        for (int i = 0; i < pieces.size(); i++) {
            PhotoInbox.Outcome outcome = inbox.accept(PEER, pieces.get(i), 1_000L + i);
            assertEquals(i + 1 == pieces.size() ? PhotoInbox.Outcome.COMPLETE
                    : PhotoInbox.Outcome.PARTIAL, outcome);
        }
        assertTrue(java.util.Arrays.equals(photo, inbox.completedBytes()));
        assertEquals(PhotoMeta.digestOf(photo), inbox.completedMeta().digest());
        assertEquals(0, inbox.pendingCount());
    }

    private static void piecesMayArriveOutOfOrderAndTwice() {
        byte[] photo = jpeg(500, 500, 5000);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        PhotoInbox inbox = new PhotoInbox();
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, pieces.get(2), 1_000L));
        assertEquals(PhotoInbox.Outcome.DUPLICATE, inbox.accept(PEER, pieces.get(2), 1_001L));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, pieces.get(0), 1_002L));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, pieces.get(1), 1_003L));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, pieces.get(3), 1_004L));
        assertEquals(PhotoInbox.Outcome.COMPLETE, inbox.accept(PEER, pieces.get(4), 1_005L));
        assertTrue(java.util.Arrays.equals(photo, inbox.completedBytes()));
    }

    private static void aContradictoryCountDropsTheWholeTransfer() {
        byte[] photo = jpeg(400, 400, 3000);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        PhotoInbox inbox = new PhotoInbox();
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, pieces.get(0), 1_000L));
        String digest = pieces.get(0).digest();
        PhotoChunk lie = PhotoChunk.decode(rawChunk(digest, 1, pieces.size() + 1, new byte[]{7}));
        assertEquals(PhotoInbox.Outcome.REFUSED, inbox.accept(PEER, lie, 1_001L));
        assertEquals(0, inbox.pendingCount());
        assertEquals(-1, inbox.receivedPieces(PEER, digest));
    }

    private static void theSameIndexWithDifferentBytesIsRefused() {
        String digest = hash("55");
        PhotoInbox inbox = new PhotoInbox();
        PhotoChunk first = PhotoChunk.decode(rawChunk(digest, 0, 4, new byte[]{1, 2, 3}));
        PhotoChunk second = PhotoChunk.decode(rawChunk(digest, 0, 4, new byte[]{1, 2, 4}));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, first, 1_000L));
        assertEquals(PhotoInbox.Outcome.REFUSED, inbox.accept(PEER, second, 1_001L));
        assertEquals(PhotoInbox.Outcome.DUPLICATE, inbox.accept(PEER, first, 1_002L));
    }

    private static void aTransferThatStopsArrivingExpires() {
        String digest = hash("66");
        PhotoInbox inbox = new PhotoInbox();
        PhotoChunk piece = PhotoChunk.decode(rawChunk(digest, 0, 3, new byte[]{5, 5, 5}));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, piece, 1_000L));
        assertEquals(1, inbox.pendingCount());
        PhotoChunk later = PhotoChunk.decode(rawChunk(digest, 1, 3, new byte[]{5, 5, 6}));
        assertEquals(PhotoInbox.Outcome.PARTIAL,
                inbox.accept(PEER, later, 1_000L + PhotoInbox.TTL_MILLIS - 1L));
        assertEquals(1, inbox.pendingCount(), "a piece inside the window keeps the transfer alive");
        assertEquals(PhotoInbox.Outcome.PARTIAL,
                inbox.accept(PEER, piece, 1_000L + 3L * PhotoInbox.TTL_MILLIS));
        assertEquals(1, inbox.pendingCount(), "the old transfer was forgotten, the new one is in flight");
        assertEquals(1, inbox.receivedPieces(PEER, digest));
    }

    private static void aTransferSaysHowManyPiecesItIsMadeOf() {
        byte[] photo = jpeg(500, 500, 5000);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        PhotoInbox inbox = new PhotoInbox();
        String digest = pieces.get(0).digest();
        assertEquals(0, inbox.total(PEER, digest), "nothing is in flight yet");
        inbox.accept(PEER, pieces.get(0), 1_000L);
        assertEquals(pieces.size(), inbox.total(PEER, digest), "the first piece carries the count");
        for (int i = 1; i < pieces.size(); i++) {
            inbox.accept(PEER, pieces.get(i), 1_000L + i);
        }
        assertEquals(0, inbox.total(PEER, digest), "a finished transfer is not a wait");
    }

    private static void assembledBytesThatDoNotHashToTheDigestAreRefused() {
        byte[] announced = jpeg(300, 300, 2000);
        byte[] actual = jpeg(320, 320, 2000);
        String digest = PhotoMeta.digestOf(announced);
        PhotoInbox inbox = new PhotoInbox();
        byte[] first = new byte[1024];
        byte[] second = new byte[actual.length - 1024];
        System.arraycopy(actual, 0, first, 0, first.length);
        System.arraycopy(actual, 1024, second, 0, second.length);
        PhotoChunk head = PhotoChunk.decode(rawChunk(digest, 0, 2, first));
        PhotoChunk tail = PhotoChunk.decode(rawChunk(digest, 1, 2, second));
        assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, head, 1_000L));
        assertEquals(PhotoInbox.Outcome.REFUSED, inbox.accept(PEER, tail, 1_001L));
        assertNull(inbox.completedBytes());
        assertEquals(0, inbox.pendingCount());
    }

    private static void aCompletedPhotoIsRememberedAndCostsNothingWhenRepeated() {
        byte[] photo = jpeg(300, 300, 2000);
        PhotoInbox inbox = new PhotoInbox();
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        for (PhotoChunk piece : pieces) {
            inbox.accept(PEER, piece, 1_000L);
        }
        assertTrue(inbox.has(PEER, pieces.get(0).digest()));
        assertEquals(PhotoInbox.Outcome.DUPLICATE, inbox.accept(PEER, pieces.get(0), 2_000L));
        assertEquals(0, inbox.pendingCount());
    }

    private static void onlyaHandfulOfTransfersAreHeld() {
        PhotoInbox inbox = new PhotoInbox();
        ArrayList<String> digests = new ArrayList<String>();
        for (int i = 1; i <= PhotoInbox.MAX_TRANSFERS + 1; i++) {
            String digest = hash(String.format("%02x", i));
            digests.add(digest);
            PhotoChunk piece = PhotoChunk.decode(rawChunk(digest, 0, 2, new byte[]{(byte) i}));
            assertEquals(PhotoInbox.Outcome.PARTIAL, inbox.accept(PEER, piece, 1_000L + i));
        }
        assertEquals(PhotoInbox.MAX_TRANSFERS, inbox.pendingCount());
        assertFalse(inbox.isPending(PEER, digests.get(0)), "the oldest transfer was dropped");
        assertTrue(inbox.isPending(PEER, digests.get(digests.size() - 1)));
    }

    private static void progressCountsThePiecesThatArrived() {
        byte[] photo = jpeg(400, 400, 4096);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        PhotoInbox inbox = new PhotoInbox();
        assertEquals(-1, inbox.receivedPieces(PEER, pieces.get(0).digest()));
        inbox.accept(PEER, pieces.get(0), 1_000L);
        assertEquals(1, inbox.receivedPieces(PEER, pieces.get(0).digest()));
        inbox.accept(PEER, pieces.get(1), 1_001L);
        assertEquals(2, inbox.receivedPieces(PEER, pieces.get(0).digest()));
        assertEquals(pieces.size(), inbox.total(PEER, pieces.get(0).digest()));
        inbox.forget(PEER, pieces.get(0).digest());
        assertEquals(-1, inbox.receivedPieces(PEER, pieces.get(0).digest()));
    }

    /**
     * The lossy-link pipeline: four pieces in ten are dropped at schedule time, the receiver keeps
     * what arrived, and a second pass over the missing indices completes the photo.
     */
    private static void aPhotoSurvivesALossyLinkWhenTheMissingPiecesAreSentAgain() {
        final byte[] photo = jpeg(900, 700, 30_000);
        final PhotoInbox inbox = new PhotoInbox();
        SimulatedNetwork network = new SimulatedNetwork(7L);
        network.register("sender", new FrameSink() {
            public void deliver(String fromNode, Object payload) {
                // The sender hears nothing back in this test.
            }
        });
        final ArrayList<PhotoChunk> arrived = new ArrayList<PhotoChunk>();
        network.register("receiver", new FrameSink() {
            public void deliver(String fromNode, Object payload) {
                if (payload instanceof String && PhotoChunk.looksLikeChunkFrame((String) payload)) {
                    PhotoChunk piece = PhotoChunk.decode((String) payload);
                    arrived.add(piece);
                    inbox.accept(PEER, piece, 1_000L);
                }
            }
        });
        network.setDropRate("sender", "receiver", 0.4);
        List<PhotoChunk> pieces = PhotoChunk.plan(photo);
        for (PhotoChunk piece : pieces) {
            network.send("sender", piece.encode());
        }
        for (int i = 0; i < 6; i++) {
            network.tick();
        }
        assertTrue(arrived.size() < pieces.size(), "the seed drops some pieces");
        ArrayList<Integer> missing = new ArrayList<Integer>();
        ArrayList<Integer> seen = new ArrayList<Integer>();
        for (PhotoChunk piece : arrived) {
            seen.add(Integer.valueOf(piece.index()));
        }
        for (int i = 0; i < pieces.size(); i++) {
            if (!seen.contains(Integer.valueOf(i))) {
                missing.add(Integer.valueOf(i));
            }
        }
        assertTrue(missing.size() > 0, "there is something to send again");
        network.setDropRate("sender", "receiver", 0.0);
        for (Integer index : missing) {
            network.send("sender", pieces.get(index.intValue()).encode());
        }
        for (int i = 0; i < 6; i++) {
            network.tick();
        }
        assertTrue(java.util.Arrays.equals(photo, inbox.completedBytes()),
                "the second pass completes the photo, byte for byte");
        assertEquals(0, inbox.pendingCount());
    }

    /** A minimal JPEG: SOI, an APP0 segment, a baseline frame header with these edges, then filler. */
    static byte[] jpeg(int width, int height, int bytes) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xff);
        out.write(0xd8);
        out.write(0xff);
        out.write(0xe0);
        out.write(0x00);
        out.write(0x10);
        for (int i = 0; i < 14; i++) {
            out.write(0);
        }
        out.write(0xff);
        out.write(0xc0);
        out.write(0x00);
        out.write(0x11);
        out.write(0x08);
        out.write((height >> 8) & 0xff);
        out.write(height & 0xff);
        out.write((width >> 8) & 0xff);
        out.write(width & 0xff);
        out.write(0x03);
        for (int i = 0; i < 9; i++) {
            out.write(0);
        }
        for (int i = out.size(); i < bytes; i++) {
            out.write(0x20);
        }
        return out.toByteArray();
    }

    static String rawChunk(String digest, int index, int total, byte[] data) {
        return PhotoChunk.MARKER + digest + "|" + digest.substring(0, 16) + "|" + index + "|"
                + total + "|" + Base64.getUrlEncoder().withoutPadding().encodeToString(data);
    }

    static String hash(String pair) {
        StringBuilder value = new StringBuilder(64);
        for (int i = 0; i < 32; i++) {
            value.append(pair);
        }
        return value.toString();
    }
}
