package com.sidle.protocol.core;

/**
 * The one EXIF field a portrait needs: which way up the camera was when it took the picture.
 *
 * <p>A phone camera writes the sensor's raw orientation into an APP1 segment and leaves the pixels as
 * they fell, so a portrait shown from those bytes alone is often on its side. This reads that number
 * without decoding the image, which is the same rule the rest of the core follows: a JPEG can be
 * measured, hashed and corrected by reading bytes, and only the app that displays it needs a decoder.
 *
 * <p>It is a reader of one segment, not a parser of the format: anything it does not understand is
 * {@link #NORMAL}, because a photo whose orientation cannot be read is still a photo, and refusing it
 * would lose pictures to a field nobody looked at.
 */
public final class JpegExif {

    /** No transform: the bytes are already the right way up. */
    public static final int NORMAL = 1;
    /** Mirror across the vertical axis. */
    public static final int FLIP_HORIZONTAL = 2;
    /** Half a turn. */
    public static final int ROTATE_180 = 3;
    /** Mirror across the horizontal axis. */
    public static final int FLIP_VERTICAL = 4;
    /** Mirror across the main diagonal, then turn. */
    public static final int TRANSPOSE = 5;
    /** A quarter turn clockwise, which is what a phone held upright writes. */
    public static final int ROTATE_90 = 6;
    /** Mirror across the other diagonal, then turn. */
    public static final int TRANSVERSE = 7;
    /** A quarter turn anticlockwise. */
    public static final int ROTATE_270 = 8;

    private static final int TAG_ORIENTATION = 0x0112;
    private static final int TYPE_SHORT = 3;
    /** The most IFD entries worth reading: a real IFD0 has a handful, a broken one claims thousands. */
    private static final int MAX_ENTRIES = 512;

    private JpegExif() {
    }

    /**
     * Which way up the camera was, as one of the constants here.
     *
     * <p>Answers {@link #NORMAL} for a null, truncated, corrupt or EXIF-less file. Every other value is a
     * claim about the picture's pixels, and a caller that cannot apply one must still show the picture.
     */
    public static int orientation(byte[] jpeg) {
        if (jpeg == null || jpeg.length < 4) {
            return NORMAL;
        }
        if (u8(jpeg, 0) != 0xFF || u8(jpeg, 1) != 0xD8) {
            return NORMAL;
        }
        int at = 2;
        while (at + 4 <= jpeg.length) {
            if (u8(jpeg, at) != 0xFF) {
                return NORMAL;
            }
            int marker = u8(jpeg, at + 1);
            if (marker == 0xFF) {
                at++;
                continue;
            }
            if (marker == 0xD8 || marker == 0x01 || (marker >= 0xD0 && marker <= 0xD7)) {
                at += 2;
                continue;
            }
            if (marker == 0xD9 || marker == 0xDA) {
                // The scan starts here, so there is no APP1 left to read.
                return NORMAL;
            }
            int length = (u8(jpeg, at + 2) << 8) | u8(jpeg, at + 3);
            if (length < 2 || at + 2 + length > jpeg.length) {
                return NORMAL;
            }
            if (marker == 0xE1 && length >= 8 && isExifHeader(jpeg, at + 4)) {
                return fromTiff(jpeg, at + 10, length - 8);
            }
            at += 2 + length;
        }
        return NORMAL;
    }

    private static boolean isExifHeader(byte[] data, int at) {
        return at + 6 <= data.length
                && data[at] == 'E' && data[at + 1] == 'x' && data[at + 2] == 'i'
                && data[at + 3] == 'f' && data[at + 4] == 0 && data[at + 5] == 0;
    }

    private static int fromTiff(byte[] data, int start, int length) {
        if (length < 8 || start + 8 > data.length) {
            return NORMAL;
        }
        boolean big;
        if (data[start] == 'M' && data[start + 1] == 'M') {
            big = true;
        } else if (data[start] == 'I' && data[start + 1] == 'I') {
            big = false;
        } else {
            return NORMAL;
        }
        if (u16(data, start + 2, big) != 42) {
            return NORMAL;
        }
        long ifdOffset = u32(data, start + 4, big);
        if (ifdOffset < 8L || ifdOffset > length - 2L) {
            return NORMAL;
        }
        int ifd = start + (int) ifdOffset;
        int entries = u16(data, ifd, big);
        if (entries <= 0 || entries > MAX_ENTRIES) {
            return NORMAL;
        }
        for (int i = 0; i < entries; i++) {
            int entry = ifd + 2 + i * 12;
            if (entry + 12 > data.length) {
                return NORMAL;
            }
            if (u16(data, entry, big) != TAG_ORIENTATION) {
                continue;
            }
            if (u16(data, entry + 2, big) != TYPE_SHORT || u32(data, entry + 4, big) < 1L) {
                return NORMAL;
            }
            int value = u16(data, entry + 8, big);
            return value >= NORMAL && value <= ROTATE_270 ? value : NORMAL;
        }
        return NORMAL;
    }

    private static int u8(byte[] data, int at) {
        return at < data.length ? data[at] & 0xFF : 0;
    }

    private static int u16(byte[] data, int at, boolean big) {
        int high = u8(data, at);
        int low = u8(data, at + 1);
        return big ? (high << 8) | low : (low << 8) | high;
    }

    private static long u32(byte[] data, int at, boolean big) {
        long a = u8(data, at);
        long b = u8(data, at + 1);
        long c = u8(data, at + 2);
        long d = u8(data, at + 3);
        return big ? (a << 24) | (b << 16) | (c << 8) | d : (d << 24) | (c << 16) | (b << 8) | a;
    }
}
