package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.JpegExif;

import java.io.ByteArrayOutputStream;

/**
 * Which way up a photo is, read from the bytes instead of from a decoder.
 *
 * <p>The core has no image library, so the one field a portrait needs is read here, by hand, and tested
 * by building the segments it reads. The tests are mostly about the ways a real file goes wrong: an
 * APP1 that runs past the end of the file, an IFD that claims a thousand entries, a number that is not
 * one of the eight the format allows. In every one of those the answer is "no idea", and the app shows
 * the picture as it fell rather than losing it.
 */
public final class JpegExifTests {

    private JpegExifTests() {
    }

    public static void register() {
        test("A JPEG without EXIF is already the right way up", () -> aJpegWithoutExifIsAlreadyUpright());
        test("A big-endian APP1 says the camera was turned", () -> aBigEndianApp1SaysTheCameraWasTurned());
        test("A little-endian APP1 is read too", () -> aLittleEndianApp1IsReadToo());
        test("Orientation is found after other tags", () -> orientationIsFoundAfterOtherTags());
        test("A segment before the APP1 is walked past", () -> aSegmentBeforeTheApp1IsWalkedPast());
        test("An APP1 that runs past the end of the file is ignored", () -> anApp1ThatRunsPastTheEndIsIgnored());
        test("A TIFF header that is not a TIFF header is ignored", () -> aTiffHeaderThatIsNotOneIsIgnored());
        test("An IFD that claims too many entries is ignored", () -> anIfdThatClaimsTooManyEntriesIsIgnored());
        test("An orientation outside the eight is ignored", () -> anOrientationOutsideTheEightIsIgnored());
        test("EXIF present but no orientation tag means upright", () -> noOrientationTagMeansUpright());
        test("Something that is not a JPEG is not measured", () -> somethingThatIsNotAJpegIsNotMeasured());
        test("A null file is not measured", () -> aNullFileIsNotMeasured());
    }

    // ---- the tests ----

    private static void aJpegWithoutExifIsAlreadyUpright() {
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(new byte[0])));
    }

    private static void aBigEndianApp1SaysTheCameraWasTurned() {
        byte[] file = jpeg(app1(true, JpegExif.ROTATE_90));
        assertEquals(JpegExif.ROTATE_90, JpegExif.orientation(file));
    }

    private static void aLittleEndianApp1IsReadToo() {
        byte[] file = jpeg(app1(false, JpegExif.ROTATE_270));
        assertEquals(JpegExif.ROTATE_270, JpegExif.orientation(file));
    }

    private static void orientationIsFoundAfterOtherTags() {
        byte[] file = jpeg(app1WithTags(true, JpegExif.ROTATE_180));
        assertEquals(JpegExif.ROTATE_180, JpegExif.orientation(file));
    }

    private static void aSegmentBeforeTheApp1IsWalkedPast() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        writeSegment(out, 0xE0, new byte[]{'J', 'F', 'I', 'F', 0, 1, 1, 0});
        writeSegment(out, 0xE1, app1(true, JpegExif.ROTATE_90));
        out.write(0xFF);
        out.write(0xD9);
        assertEquals(JpegExif.ROTATE_90, JpegExif.orientation(out.toByteArray()));
    }

    private static void anApp1ThatRunsPastTheEndIsIgnored() {
        byte[] whole = jpeg(app1(true, JpegExif.ROTATE_90));
        byte[] cut = new byte[whole.length - 20];
        System.arraycopy(whole, 0, cut, 0, cut.length);
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(cut));
    }

    private static void aTiffHeaderThatIsNotOneIsIgnored() {
        byte[] payload = app1(true, JpegExif.ROTATE_90);
        payload[8] = 'X';
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(payload)));
        payload = app1(true, JpegExif.ROTATE_90);
        payload[9] = 'Y';
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(payload)));
    }

    private static void anIfdThatClaimsTooManyEntriesIsIgnored() {
        byte[] payload = app1(true, JpegExif.ROTATE_90);
        // The count sits at TIFF offset 8, which is payload offset 14.
        payload[14] = 0x7F;
        payload[15] = (byte) 0xFF;
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(payload)));
    }

    private static void anOrientationOutsideTheEightIsIgnored() {
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(app1(true, 9))));
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(app1(true, 0))));
    }

    private static void noOrientationTagMeansUpright() {
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(jpeg(app1WithoutOrientation())));
    }

    private static void somethingThatIsNotAJpegIsNotMeasured() {
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(png));
    }

    private static void aNullFileIsNotMeasured() {
        assertEquals(JpegExif.NORMAL, JpegExif.orientation(null));
    }

    // ---- files built by hand, which is the only decoder these tests need ----

    /** A JPEG big enough to have somewhere to put a segment: SOI, the segment, EOI. */
    private static byte[] jpeg(byte[] segment) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write(0xFF);
        out.write(0xD8);
        if (segment.length > 0) {
            writeSegment(out, 0xE1, segment);
        }
        out.write(0xFF);
        out.write(0xD9);
        return out.toByteArray();
    }

    private static void writeSegment(ByteArrayOutputStream out, int marker, byte[] payload) {
        int length = payload.length + 2;
        out.write(0xFF);
        out.write(marker);
        out.write((length >> 8) & 0xFF);
        out.write(length & 0xFF);
        out.write(payload, 0, payload.length);
    }

    /** An APP1 payload: "Exif\0\0", a TIFF header, and an IFD0 with one orientation entry. */
    private static byte[] app1(boolean bigEndian, int orientation) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('E');
        out.write('x');
        out.write('i');
        out.write('f');
        out.write(0);
        out.write(0);
        tiff(out, bigEndian, orientation, 1);
        return out.toByteArray();
    }

    /** An APP1 whose IFD0 puts a different tag first, so the reader has to look past it. */
    private static byte[] app1WithTags(boolean bigEndian, int orientation) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('E');
        out.write('x');
        out.write('i');
        out.write('f');
        out.write(0);
        out.write(0);
        tiff(out, bigEndian, orientation, 2);
        return out.toByteArray();
    }

    /** An APP1 with a valid IFD0 that says nothing about orientation. */
    private static byte[] app1WithoutOrientation() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('E');
        out.write('x');
        out.write('i');
        out.write('f');
        out.write(0);
        out.write(0);
        tiff(out, true, -1, 1);
        return out.toByteArray();
    }

    /**
     * A TIFF header and one IFD.
     *
     * <p>{@code entries} decides how many rows the IFD has; when {@code orientation} is negative the one
     * row is a different tag, which is what a file written by a camera that stored no orientation looks
     * like structurally.
     */
    private static void tiff(ByteArrayOutputStream out, boolean bigEndian, int orientation,
            int entries) {
        out.write(bigEndian ? 'M' : 'I');
        out.write(bigEndian ? 'M' : 'I');
        u16(out, 42, bigEndian);
        u32(out, 8, bigEndian);
        u16(out, entries, bigEndian);
        if (orientation < 0 || entries == 2) {
            // A tag that is not orientation, with an inline SHORT value.
            u16(out, 0x011A, bigEndian);
            u16(out, 3, bigEndian);
            u32(out, 1, bigEndian);
            u16(out, 72, bigEndian);
            u16(out, 0, bigEndian);
        }
        if (orientation >= 0) {
            u16(out, 0x0112, bigEndian);
            u16(out, 3, bigEndian);
            u32(out, 1, bigEndian);
            u16(out, orientation, bigEndian);
            u16(out, 0, bigEndian);
        }
        u32(out, 0, bigEndian);
    }

    private static void u16(ByteArrayOutputStream out, int value, boolean bigEndian) {
        if (bigEndian) {
            out.write((value >> 8) & 0xFF);
            out.write(value & 0xFF);
        } else {
            out.write(value & 0xFF);
            out.write((value >> 8) & 0xFF);
        }
    }

    private static void u32(ByteArrayOutputStream out, long value, boolean bigEndian) {
        if (bigEndian) {
            out.write((int) (value >> 24) & 0xFF);
            out.write((int) (value >> 16) & 0xFF);
            out.write((int) (value >> 8) & 0xFF);
            out.write((int) value & 0xFF);
        } else {
            out.write((int) value & 0xFF);
            out.write((int) (value >> 8) & 0xFF);
            out.write((int) (value >> 16) & 0xFF);
            out.write((int) (value >> 24) & 0xFF);
        }
    }
}
