package com.sidle.protocol.sim;

import com.sidle.protocol.core.Time;

/**
 * Deterministic clock for the simulation harness.
 *
 * <p>Time advances only through {@link #tick()}, which is the whole point: a rule that says "180 s
 * of silence means out of range" can be exercised in 180 loop iterations instead of three real
 * minutes, and a failing run can be replayed exactly.
 */
public final class VirtualClock implements Time {
    /** Virtual milliseconds per tick. One tick is one second of simulated time. */
    public static final long TICK_MILLIS = 1_000L;

    private long ticks;

    public VirtualClock() {
        this(0L);
    }

    /** Starts at {@code startMillis}, which must sit on a tick boundary. */
    public VirtualClock(long startMillis) {
        if (startMillis < 0L) {
            throw new IllegalArgumentException("Start time must be non-negative");
        }
        if (startMillis % TICK_MILLIS != 0L) {
            throw new IllegalArgumentException("Start time must be a whole number of ticks");
        }
        this.ticks = startMillis / TICK_MILLIS;
    }

    @Override
    public long nowMillis() {
        return ticks * TICK_MILLIS;
    }

    public long ticks() {
        return ticks;
    }

    /** Advances exactly one tick and returns the new virtual time. */
    public long tick() {
        ticks++;
        return nowMillis();
    }

    public void advanceTicks(long count) {
        if (count < 0L) {
            throw new IllegalArgumentException("Ticks must be non-negative");
        }
        ticks += count;
    }
}
