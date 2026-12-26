package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Per-message delivery evidence: who a message was addressed to, and who has confirmed it.
 *
 * <p>The transport cannot promise delivery — a phone may be out of range, a link may drop — so the
 * only honest statement is evidence: "these identities returned a receipt for this message id".
 * A receipt is produced when the recipient decrypts the message, and is repeated for a while so a
 * single lost exchange is not read as non-delivery. Because the receipt names the message id rather
 * than the message body, a relaying phone learns nothing from it.
 *
 * <p>The same ledger serves three different surfaces, which is why it lives here rather than in the
 * UI: the broadcast counter ("3 of 4"), the per-recipient sheet behind that counter, and the private
 * group transcript markers that every member sees, sender or not. In every case the question is
 * identical — who, of the people who were addressed, has confirmed — so there is one answer.
 *
 * <p>Immutable, like everything else in the core: each call returns a new ledger.
 */
public final class DeliveryLedger {
    private static final int MAX_MESSAGE_ID_LENGTH = 64;

    private final Map<String, Entry> entries;

    private DeliveryLedger(Map<String, Entry> entries) {
        this.entries = entries;
    }

    public static DeliveryLedger empty() {
        return new DeliveryLedger(Collections.<String, Entry>emptyMap());
    }

    /**
     * Rebuilds a ledger from what a store already knows: the audience a message was addressed to and
     * the identities whose receipt was recorded. Used when a screen opens, so receipts survive a
     * restart without the store having to remember how they were counted.
     */
    public static DeliveryLedger restored(String messageId, Collection<Identity> audience,
            Collection<Identity> receivers) {
        DeliveryLedger ledger = empty().track(messageId, audience);
        if (receivers != null) {
            for (Identity receiver : receivers) {
                ledger = ledger.withReceipt(messageId, receiver, 0L);
            }
        }
        return ledger;
    }

    /**
     * Registers a message as addressed to the given audience, which is the room's joined members at
     * send time (minus the sender and anyone they blocked), or the single peer of a direct chat.
     */
    public DeliveryLedger track(String messageId, Collection<Identity> audience) {
        Entry existing = entries.get(requireId(messageId));
        if (existing != null) {
            return withExpected(messageId, audience);
        }
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        updated.put(messageId, Entry.of(audience));
        return new DeliveryLedger(Collections.unmodifiableMap(updated));
    }

    /**
     * Widens or narrows the audience of a message already tracked, for the case where somebody joins
     * the room after it was sent. Receipts already collected are kept.
     */
    public DeliveryLedger withExpected(String messageId, Collection<Identity> audience) {
        Entry existing = entries.get(requireId(messageId));
        if (existing == null) {
            return track(messageId, audience);
        }
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        updated.put(messageId, existing.withExpected(audience));
        return new DeliveryLedger(Collections.unmodifiableMap(updated));
    }

    /**
     * Records a receipt. Repeated receipts for the same pair are idempotent: the first instant wins,
     * so "when did they get it" never drifts later. A receipt from an identity that was never in the
     * audience is ignored rather than invented into the count.
     */
    public DeliveryLedger withReceipt(String messageId, Identity member, long nowMillis) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        Entry existing = entries.get(requireId(messageId));
        if (existing == null || !existing.expected.contains(member)) {
            return this;
        }
        if (existing.delivered.containsKey(member)) {
            return this;
        }
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        updated.put(messageId, existing.withReceipt(member, nowMillis));
        return new DeliveryLedger(Collections.unmodifiableMap(updated));
    }

    public boolean isTracked(String messageId) {
        return entries.containsKey(messageId);
    }

    public int expectedCount(String messageId) {
        Entry entry = entries.get(messageId);
        return entry == null ? 0 : entry.expected.size();
    }

    public int receivedCount(String messageId) {
        Entry entry = entries.get(messageId);
        return entry == null ? 0 : entry.delivered.size();
    }

    /** The people who confirmed, in the order their receipts arrived. */
    public List<Identity> receivers(String messageId) {
        Entry entry = entries.get(messageId);
        if (entry == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<Identity>(entry.delivered.keySet()));
    }

    /** The people addressed who have not confirmed yet; the honest form of "still in flight". */
    public List<Identity> awaiting(String messageId) {
        Entry entry = entries.get(messageId);
        if (entry == null) {
            return Collections.emptyList();
        }
        List<Identity> missing = new ArrayList<Identity>();
        for (Identity member : entry.expected) {
            if (!entry.delivered.containsKey(member)) {
                missing.add(member);
            }
        }
        return Collections.unmodifiableList(missing);
    }

    public boolean isFullyReceived(String messageId) {
        Entry entry = entries.get(messageId);
        return entry != null && entry.delivered.size() >= entry.expected.size();
    }

    /** Short counter for the bubble: {@code "3 of 4"}. */
    public String counter(String messageId) {
        return receivedCount(messageId) + " of " + expectedCount(messageId);
    }

    public DeliveryLedger forget(String messageId) {
        if (!entries.containsKey(messageId)) {
            return this;
        }
        Map<String, Entry> updated = new LinkedHashMap<String, Entry>(entries);
        updated.remove(messageId);
        return new DeliveryLedger(Collections.unmodifiableMap(updated));
    }

    private static String requireId(String messageId) {
        if (messageId == null) {
            throw new NullPointerException("Message id must not be null");
        }
        String trimmed = messageId.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("Message id must not be blank");
        }
        if (trimmed.length() > MAX_MESSAGE_ID_LENGTH) {
            throw new IllegalArgumentException(
                    "Message id must be at most " + MAX_MESSAGE_ID_LENGTH + " characters");
        }
        return trimmed;
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof DeliveryLedger && entries.equals(((DeliveryLedger) other).entries);
    }

    @Override
    public int hashCode() {
        return entries.hashCode();
    }

    @Override
    public String toString() {
        return "DeliveryLedger(messages=" + entries.size() + ")";
    }

    /** Addresses plus confirmations for one message. */
    private static final class Entry {
        private final Set<Identity> expected;
        private final Map<Identity, Long> delivered;

        private Entry(Set<Identity> expected, Map<Identity, Long> delivered) {
            this.expected = expected;
            this.delivered = delivered;
        }

        static Entry of(Collection<Identity> audience) {
            Set<Identity> expected = new LinkedHashSet<Identity>();
            if (audience != null) {
                for (Identity member : audience) {
                    if (member == null) {
                        throw new NullPointerException("Audience must not contain null");
                    }
                    expected.add(member);
                }
            }
            return new Entry(Collections.unmodifiableSet(expected),
                    Collections.<Identity, Long>emptyMap());
        }

        Entry withExpected(Collection<Identity> audience) {
            if (audience == null) {
                throw new NullPointerException("Audience must not be null");
            }
            Set<Identity> widened = new LinkedHashSet<Identity>(expected);
            widened.addAll(audience);
            return new Entry(Collections.unmodifiableSet(widened), delivered);
        }

        Entry withReceipt(Identity member, long nowMillis) {
            Map<Identity, Long> updated = new LinkedHashMap<Identity, Long>(delivered);
            updated.put(member, Long.valueOf(nowMillis));
            return new Entry(expected, Collections.unmodifiableMap(updated));
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof Entry)) {
                return false;
            }
            Entry that = (Entry) other;
            return expected.equals(that.expected) && delivered.equals(that.delivered);
        }

        @Override
        public int hashCode() {
            return 31 * expected.hashCode() + delivered.hashCode();
        }
    }
}
