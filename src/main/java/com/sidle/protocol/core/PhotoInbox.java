package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Where the pieces of somebody's portrait wait until there are enough of them.
 *
 * <p>A transfer is identified by the phone that sent it and the digest it claims, so two people can send
 * at once and two photos from one person cannot be mixed. Pieces arrive in whatever order the radio
 * managed; the inbox sorts them, counts them, and when the count is right it assembles the bytes and
 * proves them: the digest has to match the one every piece carried, and the first three bytes have to be
 * a JPEG. A transfer that fails either check is dropped whole rather than half-kept.
 *
 * <p>Everything here is bounded, because everything here is attacker-controlled. A stranger can send
 * pieces that never complete, pieces with contradictory counts, or the same piece twice; each of those
 * costs one refusal and nothing else. A transfer that stops arriving is forgotten after fifteen minutes,
 * and only a handful are remembered at once.
 */
public final class PhotoInbox {

    /** How long a half-arrived photo is worth keeping. A sync that takes longer has failed anyway. */
    public static final long TTL_MILLIS = 15L * 60L * 1000L;

    /** Transfers in flight at once. A crowd sending portraits is not a queue this phone has to serve. */
    public static final int MAX_TRANSFERS = 6;

    /** Digests remembered as "already have this one", so a retry is answered with silence. */
    public static final int MAX_REMEMBERED = 64;

    /** What accepting one piece did. */
    public enum Outcome {
        /** Stored, still missing pieces. */
        PARTIAL,
        /** Stored, and this was the last one: the photo is assembled and verified. */
        COMPLETE,
        /** Already had this exact piece, or already had the whole photo. Cost: nothing. */
        DUPLICATE,
        /** Contradicts what is already held, or the assembled bytes failed their own digest. */
        REFUSED
    }

    private static final class Transfer {
        final int total;
        final long startedAt;
        final TreeMap<Integer, byte[]> parts = new TreeMap<Integer, byte[]>();
        int bytes;
        long lastAt;

        Transfer(int total, long startedAt) {
            this.total = total;
            this.startedAt = startedAt;
            this.lastAt = startedAt;
        }
    }

    private final LinkedHashMap<String, Transfer> transfers = new LinkedHashMap<String, Transfer>();
    private final LinkedHashMap<String, Long> delivered = new LinkedHashMap<String, Long>();
    private byte[] completedBytes;
    private PhotoMeta completedMeta;

    /**
     * Takes one piece. The caller has already established who sent it; nothing here trusts the piece
     * beyond the arithmetic that has to add up.
     */
    public synchronized Outcome accept(String peerHash, PhotoChunk chunk, long nowMillis) {
        requirePeer(peerHash);
        if (chunk == null) {
            throw new NullPointerException("A photo piece is required");
        }
        expire(nowMillis);
        String key = peerHash + "|" + chunk.digest();
        if (delivered.containsKey(key)) {
            return Outcome.DUPLICATE;
        }
        Transfer transfer = transfers.get(key);
        if (transfer == null) {
            forgetOldestIfFull();
            transfer = new Transfer(chunk.total(), nowMillis);
            transfers.put(key, transfer);
        } else if (transfer.total != chunk.total()) {
            transfers.remove(key);
            return Outcome.REFUSED;
        }
        byte[] existing = transfer.parts.get(Integer.valueOf(chunk.index()));
        if (existing != null) {
            return Arrays.equals(existing, chunk.data()) ? Outcome.DUPLICATE : Outcome.REFUSED;
        }
        byte[] piece = chunk.data();
        transfer.parts.put(Integer.valueOf(chunk.index()), piece);
        transfer.bytes += piece.length;
        transfer.lastAt = nowMillis;
        if (transfer.parts.size() < transfer.total) {
            return Outcome.PARTIAL;
        }
        byte[] assembled = assemble(transfer);
        transfers.remove(key);
        if (assembled == null || !PhotoMeta.matches(chunk.digest(), assembled)) {
            return Outcome.REFUSED;
        }
        try {
            PhotoMeta.inspect(assembled);
        } catch (IllegalArgumentException notAPhoto) {
            return Outcome.REFUSED;
        }
        completedBytes = assembled;
        completedMeta = PhotoMeta.inspect(assembled);
        remember(key, nowMillis);
        return Outcome.COMPLETE;
    }

    /** The photo that just completed, or null. Never the buffer of a transfer still in flight. */
    public synchronized byte[] completedBytes() {
        return completedBytes == null ? null : completedBytes.clone();
    }

    public synchronized PhotoMeta completedMeta() {
        return completedMeta;
    }

    /** Received pieces for a transfer in flight, or -1 when this peer is not sending that photo. */
    public synchronized int receivedPieces(String peerHash, String digest) {
        Transfer transfer = transfers.get(peerHash + "|" + digest);
        if (transfer == null) {
            return -1;
        }
        return transfer.parts.size();
    }

    /**
     * How many pieces the transfer in flight is made of, or 0 when nothing is arriving.
     *
     * <p>The count travels in every piece, so the first piece to arrive teaches a waiting screen how long
     * the wait is. A transfer that was refused, has expired or has already completed answers 0, because a
     * number that no longer describes a wait is worse than no number.
     */
    public synchronized int total(String peerHash, String digest) {
        Transfer transfer = transfers.get(peerHash + "|" + digest);
        return transfer == null ? 0 : transfer.total;
    }

    public synchronized int pendingCount() {
        return transfers.size();
    }

    public synchronized boolean has(String peerHash, String digest) {
        return delivered.containsKey(peerHash + "|" + digest);
    }

    public synchronized boolean isPending(String peerHash, String digest) {
        return transfers.containsKey(peerHash + "|" + digest);
    }

    /** Drops a transfer, for the case where the owner withdrew the offer or the screen gave up. */
    public synchronized void forget(String peerHash, String digest) {
        transfers.remove(peerHash + "|" + digest);
    }

    /** Drops every in-flight and remembered transfer from one peer, for example when it is blocked. */
    public synchronized void forgetPeer(String peerHash) {
        requirePeer(peerHash);
        String prefix = peerHash + "|";
        Iterator<String> incoming = transfers.keySet().iterator();
        while (incoming.hasNext()) {
            if (incoming.next().startsWith(prefix)) {
                incoming.remove();
            }
        }
        Iterator<String> sent = delivered.keySet().iterator();
        while (sent.hasNext()) {
            if (sent.next().startsWith(prefix)) {
                sent.remove();
            }
        }
    }

    private void expire(long nowMillis) {
        Iterator<Map.Entry<String, Transfer>> iterator = transfers.entrySet().iterator();
        while (iterator.hasNext()) {
            Transfer transfer = iterator.next().getValue();
            if (nowMillis - transfer.lastAt >= TTL_MILLIS) {
                iterator.remove();
            }
        }
    }

    private void forgetOldestIfFull() {
        while (transfers.size() >= MAX_TRANSFERS) {
            Iterator<String> iterator = transfers.keySet().iterator();
            if (!iterator.hasNext()) {
                return;
            }
            iterator.next();
            iterator.remove();
        }
    }

    private void remember(String key, long nowMillis) {
        delivered.put(key, Long.valueOf(nowMillis));
        while (delivered.size() > MAX_REMEMBERED) {
            Iterator<String> iterator = delivered.keySet().iterator();
            iterator.next();
            iterator.remove();
        }
    }

    private static byte[] assemble(Transfer transfer) {
        ArrayList<Integer> keys = new ArrayList<Integer>(transfer.parts.keySet());
        if (keys.size() != transfer.total) {
            return null;
        }
        int total = 0;
        for (int i = 0; i < transfer.total; i++) {
            if (!Integer.valueOf(i).equals(keys.get(i))) {
                return null;
            }
            total += transfer.parts.get(keys.get(i)).length;
        }
        byte[] out = new byte[total];
        int at = 0;
        for (int i = 0; i < transfer.total; i++) {
            byte[] piece = transfer.parts.get(Integer.valueOf(i));
            System.arraycopy(piece, 0, out, at, piece.length);
            at += piece.length;
        }
        return out;
    }

    private static void requirePeer(String peerHash) {
        if (peerHash == null || peerHash.length() != 64) {
            throw new IllegalArgumentException("A sending phone is a 64 character identity hash");
        }
        for (int i = 0; i < peerHash.length(); i++) {
            char c = peerHash.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException("A sending phone is lowercase hex");
            }
        }
    }
}
