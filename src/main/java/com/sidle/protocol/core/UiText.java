package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * The words the two screens put around the facts, decided here rather than inline in a view.
 *
 * <p>This is not localisation plumbing. It is the small set of sentences that carry a promise and were
 * previously built by string concatenation inside an activity, where nothing could test them: the line
 * under a Nearby row, the "delivered 2 of 5" tally, the battery line, and the one sentence a screen reader
 * reads for a whole row. Two of those had already drifted -- the interest count said "1 interests", and the
 * row a screen reader read out was the label plus no context at all.
 *
 * <p>Everything here is pure: no Android, no resources, no locale lookup beyond {@link String#valueOf}. A
 * caller that wants different words passes different nouns, which is why {@link #plural} takes both forms
 * instead of guessing an "s".
 */
public final class UiText {

    /** What this phone calls an identity it cannot name. Same prefix the core has always used. */
    public static final String PEER_PREFIX = "peer ";

    /** How many shared interests a row spells out before it stops and counts the rest. */
    private static final int SHARED_SHOWN = 3;

    private UiText() {
    }

    /** "1 interest" and "3 interests", for a caller that already has the two noun forms. */
    public static String plural(long count, String singular, String pluralForm) {
        if (singular == null) {
            throw new NullPointerException("A singular form is required");
        }
        long safe = Math.max(0L, count);
        String noun = safe == 1L ? singular : (pluralForm == null ? singular : pluralForm);
        return safe + " " + noun;
    }

    /** The interest count on a Nearby row. Zero is spelled "no interests", not "0 interests". */
    public static String interests(int count) {
        if (count <= 0) {
            return "no interests";
        }
        return plural(count, "interest", "interests");
    }

    /**
     * The second line of a Nearby row: how the phone was heard, how far away it seems, how long ago, and
     * what it says it likes.
     *
     * <p>Distance is the phone's own estimate, not a measurement of yours, and the label says "relayed only"
     * when the last thing this phone heard was somebody else's copy of a cell -- that is the difference
     * between "I heard you" and "somebody told me about you", and it changes what can be sent.
     */
    public static String meta(boolean direct, boolean relayedOnly, String distanceLabel,
            String freshnessLabel, int interestCount) {
        List<String> parts = new ArrayList<String>();
        if (direct) {
            parts.add("direct");
        } else if (relayedOnly) {
            parts.add("relayed only");
        }
        if (distanceLabel != null && !distanceLabel.isEmpty()) {
            parts.add(distanceLabel);
        }
        if (freshnessLabel != null && !freshnessLabel.isEmpty()) {
            parts.add(freshnessLabel);
        }
        parts.add(interests(interestCount));
        StringBuilder line = new StringBuilder();
        for (String part : parts) {
            if (line.length() > 0) {
                line.append(" \u00b7 ");
            }
            line.append(part);
        }
        return line.toString();
    }

    /** "shared: tea, running", or "" when nothing is shared. Caps the list so a row stays one line. */
    public static String shared(Collection<String> likes) {
        if (likes == null || likes.isEmpty()) {
            return "";
        }
        List<String> words = new ArrayList<String>();
        for (String like : likes) {
            if (like != null && !like.isEmpty()) {
                words.add(like);
            }
        }
        if (words.isEmpty()) {
            return "";
        }
        StringBuilder line = new StringBuilder("shared: ");
        int shown = Math.min(words.size(), SHARED_SHOWN);
        for (int index = 0; index < shown; index++) {
            if (index > 0) {
                line.append(", ");
            }
            line.append(words.get(index));
        }
        int hidden = words.size() - shown;
        if (hidden > 0) {
            line.append(" +").append(hidden).append(" more");
        }
        return line.toString();
    }

    /**
     * The battery line under the status dot. A missing reading says so in words: on a phone that denies
     * battery access, "0%" would be a lie about a working device.
     */
    public static String battery(Double levelFraction, Integer minutesLeft) {
        if (levelFraction == null) {
            return "unknown";
        }
        double clamped = Math.max(0.0d, Math.min(1.0d, levelFraction.doubleValue()));
        int percent = (int) Math.round(clamped * 100.0d);
        if (minutesLeft == null || minutesLeft.intValue() < 0) {
            return percent + "%";
        }
        int minutes = minutesLeft.intValue();
        return percent + "% (" + (minutes / 60) + "h " + (minutes % 60) + "m)";
    }

    /** What an empty Nearby list says. The difference is whether the radio is even running. */
    public static String emptyNearby(boolean scanning) {
        return scanning
                ? "No peers yet. Keep Sidle open on both phones and nearby."
                : "Turn on Nearby mode to start discovering.";
    }

    /** The word in front of a message's own state, before any tally. */
    public static String deliveryWord(String state) {
        if (MessageRecord.STATE_QUEUED.equals(state)) {
            return "queued";
        }
        if (MessageRecord.STATE_DELIVERED.equals(state)) {
            return "delivered";
        }
        return "sent";
    }

    /** "delivered 2 of 5" -- somebody confirmed, so the message is not merely queued. */
    public static String confirmed(String counter) {
        String tally = counter == null || counter.isEmpty() ? "" : " " + counter;
        return "delivered" + tally;
    }

    /** "sent 0 of 5" -- the message left this phone and nobody has said so yet. */
    public static String unconfirmed(String counter) {
        String tally = counter == null || counter.isEmpty() ? "" : " " + counter;
        return "sent" + tally;
    }

    /**
     * The one sentence behind a room tally. Being unconfirmed is not an accusation: a phone that is out of
     * range, or one that has hidden this room, cannot answer, and the sheet says which case it might be.
     */
    public static String receiptsSummary(int received, int expected) {
        int expectedCount = Math.max(0, expected);
        int receivedCount = Math.max(0, Math.min(received, expectedCount));
        if (expectedCount == 0) {
            return "This message has no recipients on this phone yet.";
        }
        if (expectedCount == 1) {
            return receivedCount + " of 1 phone has confirmed this message.";
        }
        return receivedCount + " of " + expectedCount + " phones have confirmed this message.";
    }

    /**
     * The sentence a screen reader says for a whole row, so that a person using TalkBack hears the same
     * facts a sighted person reads instead of a bare name.
     *
     * <p>The middot separators become commas because a screen reader reads "·" as either nothing or
     * "middle dot", and a hash is spelled out one character at a time only when it is the only thing left.
     */
    public static String rowDescription(String title, String meta, String shared, boolean selected) {
        List<String> sentences = new ArrayList<String>();
        addSentence(sentences, title);
        addSentence(sentences, spoken(meta));
        addSentence(sentences, spoken(shared));
        if (selected) {
            sentences.add("Selected.");
        }
        StringBuilder line = new StringBuilder();
        for (String sentence : sentences) {
            if (line.length() > 0) {
                line.append(' ');
            }
            line.append(sentence);
        }
        return line.toString();
    }

    private static void addSentence(List<String> sentences, String value) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        char last = trimmed.charAt(trimmed.length() - 1);
        sentences.add(last == '.' || last == '!' || last == '?' ? trimmed : trimmed + ".");
    }

    private static String spoken(String value) {
        if (value == null) {
            return null;
        }
        return value.replace(" \u00b7 ", ", ");
    }
}
