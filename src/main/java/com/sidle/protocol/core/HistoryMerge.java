package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * How a backup is folded into what a phone already has.
 *
 * <p>Restoring is a union, never a replacement, and every rule here exists because the naive version of it
 * loses something a person cannot get back:
 *
 * <ul>
 *   <li>a line already stored keeps its receipts — the phone that received it is evidence, and a backup
 *       file cannot be allowed to un-deliver a message;</li>
 *   <li>a generation of a room key is only ever added, never replaced, because replacing one with an older
 *       or corrupt copy makes history unreadable;</li>
 *   <li>the order of a transcript is decided by the instant, then by the id, so restoring the same file
 *       twice cannot shuffle two lines that share a millisecond;</li>
 *   <li>the cap drops the oldest lines, because a store that grows without bound is a store that eventually
 *       fails to save at all;</li>
 *   <li>a profile is forgotten last when it belongs to a conversation still on the phone, since dropping it
 *       takes with it the public key needed to write to that peer again.</li>
 * </ul>
 *
 * <p>This lives in the core because it is policy, and policy that is only reviewed is policy that drifts.
 * The caller owns the file, the JSON and the encryption; this class owns the decisions.
 */
public final class HistoryMerge {

    /** How many lines one phone keeps. Beyond this the oldest go first. */
    public static final int MAX_MESSAGES = 2000;

    /** How many peer profiles one phone keeps. */
    public static final int MAX_PROFILES = 200;

    private static final Comparator<MessageRecord> TRANSCRIPT_ORDER =
            new Comparator<MessageRecord>() {
                @Override
                public int compare(MessageRecord left, MessageRecord right) {
                    int byInstant = Long.compare(left.createdAtMillis(), right.createdAtMillis());
                    return byInstant != 0 ? byInstant : left.id().compareTo(right.id());
                }
            };

    private HistoryMerge() {
    }

    /**
     * The union of two transcripts, keyed by line id.
     *
     * <p>A line the phone already has wins, because its state is the phone's own observation. The one
     * exception is delivery: if the arriving copy knows the line was delivered and this phone only knows it
     * was queued, the better evidence is taken. Receipts for individual members are never merged in from
     * another phone, since they describe envelopes that phone sent, not this one.
     */
    public static List<MessageRecord> merge(List<MessageRecord> existing,
            List<MessageRecord> incoming) {
        if (existing == null || incoming == null) {
            throw new NullPointerException("Both transcripts are required");
        }
        ArrayList<MessageRecord> merged = new ArrayList<MessageRecord>(existing.size()
                + incoming.size());
        Set<String> known = new HashSet<String>();
        for (MessageRecord line : existing) {
            merged.add(line);
            known.add(line.id());
        }
        for (MessageRecord line : incoming) {
            if (known.contains(line.id())) {
                for (int i = 0; i < merged.size(); i++) {
                    MessageRecord held = merged.get(i);
                    if (held.id().equals(line.id())) {
                        merged.set(i, withBetterEvidence(held, line));
                        break;
                    }
                }
            } else {
                merged.add(line);
                known.add(line.id());
            }
        }
        return ordered(merged);
    }

    /**
     * Keeps this phone's line, unless the arriving copy is the only one that knows it was delivered. The
     * parts stay this phone's own: they name envelopes it sealed, and another phone's do not.
     */
    private static MessageRecord withBetterEvidence(MessageRecord held, MessageRecord arriving) {
        if (MessageRecord.STATE_DELIVERED.equals(held.state())
                || !MessageRecord.STATE_DELIVERED.equals(arriving.state())) {
            return held;
        }
        return held.withState(MessageRecord.STATE_DELIVERED);
    }

    /** A transcript in the order it happened: by instant, then by id so a millisecond cannot flip. */
    public static List<MessageRecord> ordered(List<MessageRecord> lines) {
        ArrayList<MessageRecord> copy = new ArrayList<MessageRecord>(lines);
        Collections.sort(copy, TRANSCRIPT_ORDER);
        return copy;
    }

    /** The newest {@code maximum} lines of an ordered transcript; the oldest are dropped. */
    public static List<MessageRecord> trimmed(List<MessageRecord> ordered, int maximum) {
        if (maximum < 0) {
            throw new IllegalArgumentException("A cap is never negative");
        }
        if (ordered.size() <= maximum) {
            return ordered;
        }
        return new ArrayList<MessageRecord>(ordered.subList(ordered.size() - maximum,
                ordered.size()));
    }

    /**
     * The union of two sets of room-key generations. A generation this phone already holds is kept as it
     * is: the key that opened yesterday's messages is the right one, and a copy arriving from a file is not
     * evidence strong enough to replace it.
     */
    public static RoomKeyRing mergeKeys(RoomKeyRing existing, List<RoomKey> incoming) {
        if (existing == null || incoming == null) {
            throw new NullPointerException("Both key sets are required");
        }
        RoomKeyRing ring = existing;
        for (RoomKey key : incoming) {
            if (ring.keyFor(key.epoch()) == null) {
                ring = ring.accept(key);
            }
        }
        return ring;
    }

    /** How many generations {@link #mergeKeys} actually added, for the sentence the UI shows. */
    public static int addedKeys(RoomKeyRing before, RoomKeyRing after) {
        return after.size() - before.size();
    }

    /**
     * Which profiles to forget when there are more than {@code maximum}.
     *
     * <p>Oldest sighting first, and a profile whose conversation is still on the phone is skipped in the
     * first pass: forgetting that one would take away the public key needed to write to the peer again, for
     * no gain at all while their messages are still on screen. Only if the first pass cannot get under the
     * cap does the second pass drop those too.
     */
    public static List<String> profilesToForget(Map<String, PeerProfile> profiles, int maximum,
            Set<String> withConversation) {
        if (profiles == null || withConversation == null) {
            throw new NullPointerException("Profiles and conversations are required");
        }
        if (maximum < 0) {
            throw new IllegalArgumentException("A cap is never negative");
        }
        ArrayList<PeerProfile> oldestFirst = new ArrayList<PeerProfile>(profiles.values());
        Collections.sort(oldestFirst, new Comparator<PeerProfile>() {
            @Override
            public int compare(PeerProfile left, PeerProfile right) {
                return Long.compare(left.lastSeenMillis(), right.lastSeenMillis());
            }
        });
        ArrayList<String> forgotten = new ArrayList<String>();
        HashSet<String> dropped = new HashSet<String>();
        int remaining = profiles.size();
        for (PeerProfile peer : oldestFirst) {
            if (remaining <= maximum) {
                break;
            }
            if (!withConversation.contains(peer.identityHash())) {
                forgotten.add(peer.identityHash());
                dropped.add(peer.identityHash());
                remaining--;
            }
        }
        for (PeerProfile peer : oldestFirst) {
            if (remaining <= maximum) {
                break;
            }
            if (!dropped.contains(peer.identityHash())) {
                forgotten.add(peer.identityHash());
                remaining--;
            }
        }
        return forgotten;
    }
}
