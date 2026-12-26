package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import android.content.Context;

import com.sidle.protocol.core.PhotoMeta;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;

/**
 * The photo folder: bytes out of it are the bytes its name claims.
 *
 * <p>A portrait is stored under the digest of its own bytes, so the folder is self-checking: a file that
 * no longer hashes to its name is not served, and a name that is not a digest cannot reach outside the
 * folder. That rule is the whole reason a peer's key can name a portrait at all, and it is checked here
 * on the JVM rather than by taking a photograph.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class PhotoFilesTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    private File folder;

    @Before
    public void freshFolder() {
        folder = new File(app().getCacheDir(), "photo-test");
        deleteTree(folder);
        assertTrue(folder.isDirectory() || folder.mkdirs());
    }

    /** A minimal JPEG: SOI, an APP0 segment, a baseline frame header with these edges, then filler. */
    private static byte[] jpeg(int width, int height, int bytes) {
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

    private static void deleteTree(File file) {
        if (file == null || !file.exists()) {
            return;
        }
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteTree(child);
            }
        }
        file.delete();
    }

    @Test
    public void aStoredPhotoComesBackByteForByte() {
        PhotoFiles photos = new PhotoFiles(folder);
        byte[] bytes = jpeg(64, 48, 400);
        String digest = PhotoMeta.inspect(bytes).digest();
        assertTrue(photos.store(digest, bytes));
        assertArrayEquals(bytes, photos.load(digest));
        assertEquals(1, photos.storedCount());
        assertEquals(bytes.length, photos.storedBytes());
        assertEquals(bytes.length, photos.fileFor(digest).length());
    }

    @Test
    public void aDigestThisPhoneDoesNotHoldReadsAsNothing() {
        PhotoFiles photos = new PhotoFiles(folder);
        String digest = PhotoMeta.inspect(jpeg(8, 8, 256)).digest();
        assertNull(photos.load(digest));
        assertEquals(0, photos.storedCount());
        assertEquals(0L, photos.storedBytes());
    }

    @Test
    public void bytesThatAreNotWhatTheDigestNamesAreRefused() {
        PhotoFiles photos = new PhotoFiles(folder);
        byte[] bytes = jpeg(64, 48, 400);
        String other = PhotoMeta.inspect(jpeg(16, 16, 320)).digest();
        try {
            photos.store(other, bytes);
            fail("storing a photo under somebody else's digest must be refused");
        } catch (IllegalArgumentException expected) {
            // A name is a claim about the bytes, and this is where the claim is checked.
        }
        assertEquals(0, photos.storedCount());
    }

    @Test
    public void aNameThatIsNotADigestCannotReachOutsideTheFolder() {
        PhotoFiles photos = new PhotoFiles(folder);
        String[] attempts = {"../../escape", "not-a-digest", "", "abcdef"};
        for (String attempt : attempts) {
            try {
                photos.fileFor(attempt);
                fail("a name that is not a digest must not become a path: " + attempt);
            } catch (RuntimeException expected) {
                // PhotoMeta.requireDigest is the guard, and it is what stops a peer naming a file.
            }
        }
    }

    @Test
    public void aFileThatNoLongerMatchesItsNameIsNotServed() throws IOException {
        PhotoFiles photos = new PhotoFiles(folder);
        byte[] bytes = jpeg(64, 48, 400);
        String digest = PhotoMeta.inspect(bytes).digest();
        assertTrue(photos.store(digest, bytes));
        File file = photos.fileFor(digest);
        FileOutputStream out = new FileOutputStream(file);
        try {
            out.write(new byte[] {1, 2, 3, 4});
        } finally {
            out.close();
        }
        // The name is still there, the bytes are not the photo, so nothing is shown.
        assertNull(photos.load(digest));
    }

    @Test
    public void deletingIsOnceAndThenNever() {
        PhotoFiles photos = new PhotoFiles(folder);
        byte[] bytes = jpeg(64, 48, 400);
        String digest = PhotoMeta.inspect(bytes).digest();
        assertTrue(photos.store(digest, bytes));
        assertTrue(photos.delete(digest));
        assertFalse(photos.delete(digest));
        assertNull(photos.load(digest));
        assertEquals(0, photos.storedCount());
    }

    @Test
    public void deletingEverythingLeavesAnEmptyFolder() {
        PhotoFiles photos = new PhotoFiles(folder);
        for (int i = 0; i < 3; i++) {
            byte[] bytes = jpeg(16 + i, 16, 256 + i);
            assertTrue(photos.store(PhotoMeta.inspect(bytes).digest(), bytes));
        }
        assertEquals(3, photos.storedCount());
        photos.deleteAll();
        assertEquals(0, photos.storedCount());
        assertEquals(0L, photos.storedBytes());
    }
}
