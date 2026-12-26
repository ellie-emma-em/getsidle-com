package com.sidle.app;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;

import com.sidle.protocol.core.JpegExif;
import com.sidle.protocol.core.PhotoMeta;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * The portrait files this phone holds, one file per digest.
 *
 * <p>A photo is stored under the hash of its own bytes, so the name of the file is the whole proof of
 * what is in it: a file that does not hash to its name is a file this phone will not show. Files live in
 * the app's private directory and are never handed to another app, and the index of which digests are
 * here is kept in the encrypted store, so deleting the store row is what forgets a photo.
 *
 * <p>Transcoding is deliberately here rather than in the portable core: the core can measure and hash a
 * JPEG without decoding it, but turning a phone's 12 megapixel camera file into something that fits a
 * mesh packet needs a decoder, and a decoder is a device. The rule it enforces is the core's rule
 * ({@link PhotoMeta#MAX_LONG_EDGE} and {@link PhotoMeta#MAX_BYTES}), so a photo this app produces is one
 * every phone will accept.
 */
public final class PhotoFiles {
    private static final String FOLDER = "photos";
    private static final String SUFFIX = ".jpg";
    /** Long-edge factors tried in order, so a photo shrinks only as far as it has to. */
    private static final double[] SCALE_STEPS = {1.0d, 0.85d, 0.72d, 0.6d, 0.5d, 0.42d, 0.34d};
    /** JPEG qualities tried in order, from the best that looks the same to the smallest that still reads. */
    private static final int[] QUALITY_STEPS = {88, 82, 76, 70, 62, 54, 46};

    private final File folder;

    public PhotoFiles(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), FOLDER));
    }

    /**
     * The same rules over a folder the caller owns.
     *
     * <p>Used by the on-device self-test so two phones can be simulated in one process without
     * fighting over {@code files/}: the digest check, the portrait cap and the quality search do
     * not care where the folder is, only that the bytes in it match their names.
     */
    PhotoFiles(File folder) {
        this.folder = folder;
    }

    /** Where one photo lives. The digest is checked, so a caller cannot name a file outside the folder. */
    public File fileFor(String digest) {
        return new File(folder, PhotoMeta.requireDigest(digest) + SUFFIX);
    }

    /** The bytes of one photo, or null when this phone does not hold it. */
    public synchronized byte[] load(String digest) {
        File file = fileFor(digest);
        if (!file.isFile()) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            ByteArrayOutputStream out = new ByteArrayOutputStream((int) file.length());
            byte[] buffer = new byte[8 * 1024];
            int read;
            while ((read = in.read(buffer)) > 0) {
                out.write(buffer, 0, read);
            }
            byte[] bytes = out.toByteArray();
            // The file name is a claim about the bytes; a file that no longer matches is not shown.
            return PhotoMeta.matches(digest, bytes) ? bytes : null;
        } catch (IOException unreadable) {
            return null;
        } finally {
            closeQuietly(in);
        }
    }

    /**
     * Writes one photo, replacing whatever the digest named before.
     *
     * <p>Written to a temporary name and renamed, so a crash mid-write leaves either the old file or none,
     * never half a portrait that the index would then claim to hold.
     */
    public synchronized boolean store(String digest, byte[] jpeg) {
        PhotoMeta meta = PhotoMeta.inspect(jpeg);
        if (!meta.digest().equals(PhotoMeta.requireDigest(digest))) {
            throw new IllegalArgumentException("Those bytes are not the photo that digest names");
        }
        File target = fileFor(digest);
        File parent = target.getParentFile();
        if (parent == null || (!parent.isDirectory() && !parent.mkdirs())) {
            return false;
        }
        File temporary = new File(parent, digest + ".part");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(temporary);
            out.write(jpeg);
            out.flush();
            out.close();
            out = null;
            return temporary.renameTo(target);
        } catch (IOException cannotWrite) {
            temporary.delete();
            return false;
        } finally {
            closeQuietly(out);
        }
    }

    /** Removes one photo, and says whether there was one to remove. */
    public synchronized boolean delete(String digest) {
        File file = fileFor(digest);
        return file.isFile() && file.delete();
    }

    public synchronized int storedCount() {
        String[] names = folder.list();
        return names == null ? 0 : names.length;
    }

    public synchronized long storedBytes() {
        File[] files = folder.listFiles();
        if (files == null) {
            return 0L;
        }
        long total = 0L;
        for (File file : files) {
            total += file.length();
        }
        return total;
    }

    public synchronized void deleteAll() {
        File[] files = folder.listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            file.delete();
        }
    }

    /**
     * Turns a picked image into a photo this mesh will carry.
     *
     * <p>Returns null when the bytes are not an image a decoder will open. Otherwise the long edge is cut
     * to {@link PhotoMeta#MAX_LONG_EDGE}, the EXIF rotation is applied so a portrait is not shown sideways,
     * and the JPEG quality walks down only until the file fits {@link PhotoMeta#MAX_BYTES}. The result is
     * checked with the same inspection every receiving phone runs, so what is stored here is what will be
     * accepted there.
     */
    public static byte[] transcode(byte[] original) {
        if (original == null || original.length == 0) {
            return null;
        }
        Bitmap decoded = decode(original);
        if (decoded == null) {
            return null;
        }
        Bitmap current = decoded;
        try {
            current = upright(current, original);
            int longEdge = Math.max(current.getWidth(), current.getHeight());
            double base = longEdge > PhotoMeta.MAX_LONG_EDGE
                    ? (double) PhotoMeta.MAX_LONG_EDGE / (double) longEdge : 1.0d;
            for (double step : SCALE_STEPS) {
                double factor = base * step;
                Bitmap candidate = scale(current, factor);
                boolean scaled = candidate != current;
                try {
                    for (int quality : QUALITY_STEPS) {
                        byte[] jpeg = compress(candidate, quality);
                        if (jpeg == null || jpeg.length > PhotoMeta.MAX_BYTES
                                || jpeg.length < PhotoMeta.MIN_BYTES) {
                            continue;
                        }
                        if (!PhotoMeta.looksLikeJpeg(jpeg)) {
                            continue;
                        }
                        PhotoMeta meta = PhotoMeta.inspect(jpeg);
                        if (meta.longEdge() <= PhotoMeta.MAX_LONG_EDGE) {
                            return jpeg;
                        }
                    }
                } finally {
                    if (scaled) {
                        candidate.recycle();
                    }
                }
            }
            return null;
        } finally {
            if (current != decoded && !current.isRecycled()) {
                current.recycle();
            }
            decoded.recycle();
        }
    }

    private static Bitmap decode(byte[] original) {
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(original, 0, original.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            return null;
        }
        BitmapFactory.Options options = new BitmapFactory.Options();
        options.inSampleSize = sampleSize(bounds.outWidth, bounds.outHeight);
        options.inPreferredConfig = Bitmap.Config.ARGB_8888;
        return BitmapFactory.decodeByteArray(original, 0, original.length, options);
    }

    /** Halves the decoded bitmap until it is at most twice the size this app will ever keep. */
    private static int sampleSize(int width, int height) {
        int longest = Math.max(width, height);
        int sample = 1;
        while (longest / (sample * 2) >= PhotoMeta.MAX_LONG_EDGE) {
            sample *= 2;
        }
        return sample;
    }

    /**
     * Turns a portrait the way its camera said it was held.
     *
     * <p>The number comes from {@link JpegExif}, which reads it out of the bytes without a decoder, so
     * this method only has to map eight cases onto a matrix. A photo whose orientation is unreadable is
     * shown as it fell: the pixels are still a picture, and a sideways picture is better than none.
     */
    private static Bitmap upright(Bitmap bitmap, byte[] original) {
        int orientation = JpegExif.orientation(original);
        Matrix matrix = new Matrix();
        switch (orientation) {
            case JpegExif.ROTATE_90:
                matrix.postRotate(90f);
                break;
            case JpegExif.ROTATE_180:
                matrix.postRotate(180f);
                break;
            case JpegExif.ROTATE_270:
                matrix.postRotate(270f);
                break;
            case JpegExif.FLIP_HORIZONTAL:
                matrix.postScale(-1f, 1f);
                break;
            case JpegExif.FLIP_VERTICAL:
                matrix.postScale(1f, -1f);
                break;
            case JpegExif.TRANSPOSE:
                matrix.postScale(-1f, 1f);
                matrix.postRotate(90f);
                break;
            case JpegExif.TRANSVERSE:
                matrix.postScale(-1f, 1f);
                matrix.postRotate(270f);
                break;
            default:
                return bitmap;
        }
        try {
            Bitmap turned = Bitmap.createBitmap(bitmap, 0, 0, bitmap.getWidth(),
                    bitmap.getHeight(), matrix, true);
            if (turned != bitmap) {
                bitmap.recycle();
            }
            return turned;
        } catch (RuntimeException cannotTurn) {
            return bitmap;
        }
    }

    private static Bitmap scale(Bitmap bitmap, double factor) {
        if (factor >= 0.999d) {
            return bitmap;
        }
        int width = Math.max(1, (int) Math.round(bitmap.getWidth() * factor));
        int height = Math.max(1, (int) Math.round(bitmap.getHeight() * factor));
        try {
            return Bitmap.createScaledBitmap(bitmap, width, height, true);
        } catch (RuntimeException cannotScale) {
            return bitmap;
        }
    }

    private static byte[] compress(Bitmap bitmap, int quality) {
        ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) {
            return null;
        }
        return out.toByteArray();
    }

    private static void closeQuietly(java.io.Closeable stream) {
        if (stream == null) {
            return;
        }
        try {
            stream.close();
        } catch (IOException ignored) {
            // Closing a stream that is already gone changes nothing that matters here.
        }
    }
}
