package com.sidle.protocol.core;

/**
 * Immutable answer to "is this member reachable right now, and since when has that been the case".
 *
 * <p>The {@code sinceMillis} field is what the chat transcript needs to print a persistent inline
 * marker: "fell out of range at 14:22" uses the instant the member stopped being reachable,
 * "back in range at 14:31" uses the instant contact resumed. Both are derived, never stored twice.
 */
public final class Presence {
    /** {@code sinceMillis} for a member this phone has never heard from. */
    public static final long NEVER_SEEN = -1L;

    private final Identity member;
    private final boolean reachable;
    private final long sinceMillis;
    private final long silentMillis;

    private Presence(Identity member, boolean reachable, long sinceMillis, long silentMillis) {
        this.member = member;
        this.reachable = reachable;
        this.sinceMillis = sinceMillis;
        this.silentMillis = silentMillis;
    }

    static Presence reachable(Identity member, long sinceMillis, long silentMillis) {
        return new Presence(member, true, sinceMillis, silentMillis);
    }

    static Presence unreachable(Identity member, long sinceMillis, long silentMillis) {
        return new Presence(member, false, sinceMillis, silentMillis);
    }

    public Identity member() {
        return member;
    }

    public boolean isReachable() {
        return reachable;
    }

    /** Instant the current state began, or {@link #NEVER_SEEN} when the member was never heard from. */
    public long sinceMillis() {
        return sinceMillis;
    }

    /** How long this phone has been silent towards that member; the input to the out-of-range rule. */
    public long silentMillis() {
        return silentMillis;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Presence)) {
            return false;
        }
        Presence that = (Presence) other;
        return reachable == that.reachable
                && sinceMillis == that.sinceMillis
                && silentMillis == that.silentMillis
                && member.equals(that.member);
    }

    @Override
    public int hashCode() {
        int result = member.hashCode();
        result = 31 * result + (reachable ? 1 : 0);
        result = 31 * result + (int) (sinceMillis ^ (sinceMillis >>> 32));
        result = 31 * result + (int) (silentMillis ^ (silentMillis >>> 32));
        return result;
    }

    @Override
    public String toString() {
        return "Presence(member=" + member.identityHash().substring(0, 8)
                + ", reachable=" + reachable
                + ", since=" + sinceMillis
                + ", silent=" + silentMillis + ")";
    }
}
