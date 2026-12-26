package com.sidle.protocol.core;

/** Immutable interest key and registration timestamp. */
public final class Interest {
    private final String key;
    private final long tsMillis;

    public Interest(String key, long tsMillis) {
        if (key == null) {
            throw new NullPointerException("Interest key must not be null");
        }
        String normalized = key.trim();
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Interest key must not be blank");
        }
        if (tsMillis < 0L) {
            throw new IllegalArgumentException("Interest timestamp must be non-negative");
        }
        this.key = normalized;
        this.tsMillis = tsMillis;
    }

    public String key() {
        return key;
    }

    public long tsMillis() {
        return tsMillis;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Interest)) {
            return false;
        }
        Interest that = (Interest) other;
        return tsMillis == that.tsMillis && key.equals(that.key);
    }

    @Override
    public int hashCode() {
        return 31 * key.hashCode() + Long.valueOf(tsMillis).hashCode();
    }

    @Override
    public String toString() {
        return "Interest(key=" + key + ",tsMillis=" + tsMillis + ")";
    }
}
