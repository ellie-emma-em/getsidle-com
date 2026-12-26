package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.PhotoIndex;
import com.sidle.protocol.core.PhotoMeta;

import java.util.List;

/**
 * What the phone is allowed to keep, tested without a filesystem.
 *
 * <p>The index is the half of the photo cache that can be tested on a stock JDK: it decides which file is
 * about to be deleted, and the app does the deleting. A cache that grows without a bound is a disk filling
 * up with other people's faces, so the interesting tests are the ones where something is evicted and the
 * caller is told exactly which digest to unlink.
 */
public final class PhotoIndexTests {

    private PhotoIndexTests() {
    }

    public static void register() {
        test("A stored photo is remembered with its size and instant", () -> aStoredPhotoIsRememberedWithItsSizeAndInstant());
        test("The same digest is never stored twice", () -> theSameDigestIsNeverStoredTwice());
        test("The thirty-third photo evicts the least recently used one", () -> theThirtyThirdPhotoEvictsTheLeastRecentlyUsedOne());
        test("Touching a photo keeps it out of the eviction", () -> touchingAPhotoKeepsItOutOfTheEviction());
        test("The byte budget evicts until the cache fits", () -> theByteBudgetEvictsUntilTheCacheFits());
        test("A photo larger than the whole budget is refused", () -> aPhotoLargerThanTheWholeBudgetIsRefused());
        test("Removing a photo names it, and an unknown one is null", () -> removingAPhotoNamesItAndAnUnknownOneIsNull());
        test("Restore brings rows back without rerunning the rules", () -> restoreBringsRowsBackWithoutRerunningTheRules());
    }

    private static void aStoredPhotoIsRememberedWithItsSizeAndInstant() {
        PhotoIndex index = new PhotoIndex();
        List<String> evicted = index.put(hash(1), 40_000, 1_000L);
        assertTrue(evicted.isEmpty());
        assertEquals(1, index.size());
        assertEquals(40_000, index.totalBytes());
        assertTrue(index.contains(hash(1)));
        PhotoIndex.Entry entry = index.get(hash(1));
        assertEquals(1_000L, entry.storedAtMillis());
        assertEquals(1_000L, entry.lastUsedMillis());
    }

    private static void theSameDigestIsNeverStoredTwice() {
        PhotoIndex index = new PhotoIndex();
        index.put(hash(2), 10_000, 1_000L);
        index.put(hash(2), 10_000, 5_000L);
        assertEquals(1, index.size());
        assertEquals(10_000, index.totalBytes());
        assertEquals(1_000L, index.get(hash(2)).storedAtMillis());
        assertEquals(5_000L, index.get(hash(2)).lastUsedMillis());
    }

    private static void theThirtyThirdPhotoEvictsTheLeastRecentlyUsedOne() {
        PhotoIndex index = new PhotoIndex();
        for (int i = 0; i < PhotoIndex.MAX_PHOTOS; i++) {
            assertTrue(index.put(hash(100 + i), 10_000, 1_000L + i).isEmpty());
        }
        List<String> evicted = index.put(hash(999), 10_000, 9_000L);
        assertEquals(1, evicted.size());
        assertEquals(hash(100), evicted.get(0));
        assertFalse(index.contains(hash(100)));
        assertTrue(index.contains(hash(999)));
        assertEquals(PhotoIndex.MAX_PHOTOS, index.size());
    }

    private static void touchingAPhotoKeepsItOutOfTheEviction() {
        PhotoIndex index = new PhotoIndex();
        for (int i = 0; i < PhotoIndex.MAX_PHOTOS; i++) {
            index.put(hash(200 + i), 10_000, 1_000L + i);
        }
        assertTrue(index.touch(hash(200), 8_000L));
        List<String> evicted = index.put(hash(777), 10_000, 9_000L);
        assertEquals(1, evicted.size());
        assertEquals(hash(201), evicted.get(0));
        assertTrue(index.contains(hash(200)));
        assertFalse(index.touch(hash(12345), 1L));
    }

    private static void theByteBudgetEvictsUntilTheCacheFits() {
        PhotoIndex index = new PhotoIndex();
        int size = 200_000;
        int count = PhotoIndex.MAX_TOTAL_BYTES / size + 1;
        boolean sawEviction = false;
        for (int i = 0; i < count; i++) {
            List<String> evicted = index.put(hash(300 + i), size, 1_000L + i);
            sawEviction = sawEviction || !evicted.isEmpty();
        }
        assertTrue(sawEviction, "the byte budget pushed something out");
        assertTrue(index.totalBytes() <= PhotoIndex.MAX_TOTAL_BYTES);
        assertFalse(index.contains(hash(300)));
    }

    private static void aPhotoLargerThanTheWholeBudgetIsRefused() {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                new PhotoIndex().put(hash(400), PhotoMeta.MAX_BYTES + 1, 1_000L);
            }
        });
    }

    private static void removingAPhotoNamesItAndAnUnknownOneIsNull() {
        PhotoIndex index = new PhotoIndex();
        index.put(hash(500), 1_000, 1_000L);
        assertEquals(hash(500), index.remove(hash(500)));
        assertFalse(index.contains(hash(500)));
        assertNull(index.remove(hash(500)));
        assertEquals(0, index.totalBytes());
    }

    private static void restoreBringsRowsBackWithoutRerunningTheRules() {
        PhotoIndex index = new PhotoIndex();
        for (int i = 0; i < PhotoIndex.MAX_PHOTOS + 4; i++) {
            index.restore(hash(600 + i), 1_000, 1_000L, 2_000L + i);
        }
        assertEquals(PhotoIndex.MAX_PHOTOS + 4, index.size());
        assertEquals(1_000L, index.get(hash(600)).storedAtMillis());
        assertEquals(2_000L, index.get(hash(600)).lastUsedMillis());
        index.restore(hash(601), 0, 1_000L, 1_000L);
        assertTrue(index.contains(hash(601)), "a row with no bytes is ignored rather than zero-sized");
    }

    private static String hash(int value) {
        return String.format("%064x", Integer.valueOf(value));
    }
}
