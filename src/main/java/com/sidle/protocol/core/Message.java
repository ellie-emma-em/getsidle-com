package com.sidle.protocol.core;

/** Immutable outbound application payload; not a gossip Cell. */
public final class Message {
    private final Identity sender;
    private final long observedAtMillis;
    private final String body;

    public Message(Identity sender, long observedAtMillis, String body) {
        if (sender == null || body == null) {
            throw new NullPointerException("Message fields must not be null");
        }
        if (observedAtMillis < 0L) {
            throw new IllegalArgumentException("Message timestamp must be non-negative");
        }
        this.sender = sender;
        this.observedAtMillis = observedAtMillis;
        this.body = body;
    }

    public Identity sender() {
        return sender;
    }

    public Identity identity() {
        return sender;
    }

    public long observedAtMillis() {
        return observedAtMillis;
    }

    public String body() {
        return body;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Message)) {
            return false;
        }
        Message that = (Message) other;
        return observedAtMillis == that.observedAtMillis
                && sender.equals(that.sender)
                && body.equals(that.body);
    }

    @Override
    public int hashCode() {
        int result = sender.hashCode();
        result = 31 * result + Long.valueOf(observedAtMillis).hashCode();
        return 31 * result + body.hashCode();
    }

    @Override
    public String toString() {
        return "Message(identity=" + sender.identityHash()
                + ",observedAtMillis=" + observedAtMillis
                + ",body=" + body + ")";
    }
}
