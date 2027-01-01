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
 *   <li>the order of a transcript is decided by the instant, then by the id, so restoring the same file
 *       twice cannot shuffle two lines that share a millisecond;</li>
 *   <li>the cap drops the oldest lines, because a store that grows without bound is a store that eventually
 *       fails to save at all;</li>
 *   <li>a profile is forgotten last when it belongs to a conversation still on the phone, since dropping it
 *       takes with it the public key needed to write to that peer again.</li>
 * </ul>
 *
 * <p>There are no delivery or read receipts to fold: §4 says there are none, so a line from a backup is only
 * the text and the instant, never a claim that a phone already on screen disagrees with.
 *
 * <p>This lives in the core because it is policy, and policy that is only reviewed is policy that drifts.
 * The caller owns the file and JSON; this class owns the merge decisions.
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
     * <p>A line the phone already has wins, because its text is the phone's own observation of what was said.
     * The two transcripts can still disagree about a later line, so a new id joins the union; an existing id
     * is left as it was on this phone.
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
                continue;
            }
            merged.add(line);
            known.add(line.id());
        }
        return ordered(merged);
    }

    /** A transcript in the order it happened: by instant, then by id so a millisecond cannot flip. */
    public static List<MessageRecord> ordered(List<MessageRecord> lines) {
        ArrayList<MessageRecord> copy = new ArrayList<MessageRecord>(lines);
        Collections.sort(copy, TRANSCRIPT_ORDER);
        return copy;
    }

    /**
     * The newest {@code maximum} lines of an ordered transcript; the oldest are dropped.
     */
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
