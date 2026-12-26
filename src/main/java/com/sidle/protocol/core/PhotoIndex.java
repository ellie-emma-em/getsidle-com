package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/**
 * The rules for what this phone keeps on disk, kept apart from the disk.
 *
 * <p>Portraits are the largest thing the app stores, so the cache is bounded twice: by count, because a
 * directory listing should not grow forever, and by bytes, because a phone that runs out of space stops
 * being a messenger. When a new photo pushes either bound, the least recently looked at goes -- not the
 * oldest, because the person somebody keeps opening the sheet for should not disappear while a photo
 * seen once last month stays.
 *
 * <p>The index stores sizes and times only. The bytes live in a file named by the digest, and this class
 * tells the caller exactly which files to delete: an eviction that is not deleted is the leak the bound
 * was supposed to prevent.
 */
public final class PhotoIndex {

    /** Portraits kept at once. */
    public static final int MAX_PHOTOS = 32;

    /** Bytes on disk. Six megabytes is roughly thirty full-size portraits. */
    public static final int MAX_TOTAL_BYTES = 6_000_000;

    /** One stored portrait, as the index remembers it. */
    public static final class Entry {
        private final String digest;
        private final int byteLength;
        private final long storedAtMillis;
        private final long lastUsedMillis;

        Entry(String digest, int byteLength, long storedAtMillis, long lastUsedMillis) {
            this.digest = digest;
            this.byteLength = byteLength;
            this.storedAtMillis = storedAtMillis;
            this.lastUsedMillis = lastUsedMillis;
        }

        public String digest() {
            return digest;
        }

        public int byteLength() {
            return byteLength;
        }

        public long storedAtMillis() {
            return storedAtMillis;
        }

        public long lastUsedMillis() {
            return lastUsedMillis;
        }
    }

    private final LinkedHashMap<String, Entry> entries = new LinkedHashMap<String, Entry>();

    /**
     * Records a stored photo and answers with the digests whose files must be deleted. A photo larger
     * than the whole budget is refused rather than stored and instantly evicted.
     */
    public synchronized List<String> put(String digest, int byteLength, long nowMillis) {
        PhotoMeta.requireDigest(digest);
        if (byteLength <= 0 || byteLength > PhotoMeta.MAX_BYTES) {
            throw new IllegalArgumentException("A stored photo is between 1 and "
                    + PhotoMeta.MAX_BYTES + " bytes");
        }
        if (byteLength > MAX_TOTAL_BYTES) {
            throw new IllegalArgumentException("A photo larger than the whole photo budget");
        }
        Entry existing = entries.get(digest);
        long storedAt = existing == null ? nowMillis : existing.storedAtMillis();
        entries.remove(digest);
        entries.put(digest, new Entry(digest, byteLength, storedAt, nowMillis));
        ArrayList<String> evicted = new ArrayList<String>();
        while (entries.size() > MAX_PHOTOS || totalBytes() > MAX_TOTAL_BYTES) {
            String oldest = leastRecentlyUsed(digest);
            if (oldest == null) {
                break;
            }
            entries.remove(oldest);
            evicted.add(oldest);
        }
        return evicted;
    }

    /** Marks a photo as looked at, which is what keeps it out of the next eviction. */
    public synchronized boolean touch(String digest, long nowMillis) {
        Entry existing = entries.get(digest);
        if (existing == null) {
            return false;
        }
        entries.remove(digest);
        entries.put(digest, new Entry(digest, existing.byteLength(), existing.storedAtMillis(),
                nowMillis));
        return true;
    }

    public synchronized boolean contains(String digest) {
        return entries.containsKey(digest);
    }

    public synchronized Entry get(String digest) {
        return entries.get(digest);
    }

    public synchronized String remove(String digest) {
        return entries.remove(digest) == null ? null : digest;
    }

    public synchronized Collection<Entry> entries() {
        return new ArrayList<Entry>(entries.values());
    }

    public synchronized Set<String> digests() {
        return new HashSet<String>(entries.keySet());
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized int totalBytes() {
        int total = 0;
        for (Entry entry : entries.values()) {
            total += entry.byteLength();
        }
        return total;
    }

    public synchronized void clear() {
        entries.clear();
    }

    /** Restores one row read from storage without running the eviction rules again. */
    public synchronized void restore(String digest, int byteLength, long storedAtMillis,
            long lastUsedMillis) {
        PhotoMeta.requireDigest(digest);
        if (byteLength <= 0 || byteLength > PhotoMeta.MAX_BYTES) {
            return;
        }
        entries.put(digest, new Entry(digest, byteLength, storedAtMillis,
                Math.max(lastUsedMillis, storedAtMillis)));
    }

    private String leastRecentlyUsed(String keep) {
        String oldest = null;
        long oldestAt = Long.MAX_VALUE;
        for (Entry entry : entries.values()) {
            if (entry.digest().equals(keep)) {
                continue;
            }
            if (entry.lastUsedMillis() < oldestAt) {
                oldestAt = entry.lastUsedMillis();
                oldest = entry.digest();
            }
        }
        return oldest;
    }
}
