package com.sidle.protocol.sim;

import java.util.List;
import java.util.Random;

/**
 * Seeded fault schedule.
 *
 * <p>Every decision comes from one {@link Random}, drawn in a fixed order, so a run is replayable
 * from its seed alone: hand back the seed and the same isolates, radio outages and heals happen on
 * the same ticks. Heals happen on a fixed interval so a run cannot end in a permanently partitioned
 * mesh — liveness has to be observable, not hoped for.
 */
public final class SeededFaults {
    public static final double DEFAULT_FAULT_PROBABILITY = 0.08d;
    public static final int DEFAULT_HEAL_INTERVAL_TICKS = 40;
    public static final int FAULT_KINDS = 4;

    private final Random random;
    private final double faultProbability;
    private final int healIntervalTicks;

    public SeededFaults(long seed) {
        this(seed, DEFAULT_FAULT_PROBABILITY, DEFAULT_HEAL_INTERVAL_TICKS);
    }

    public SeededFaults(long seed, double faultProbability, int healIntervalTicks) {
        if (faultProbability < 0.0d || faultProbability > 1.0d) {
            throw new IllegalArgumentException("Fault probability must be within 0..1");
        }
        if (healIntervalTicks < 0) {
            throw new IllegalArgumentException("Heal interval must be non-negative");
        }
        this.random = new Random(seed);
        this.faultProbability = faultProbability;
        this.healIntervalTicks = healIntervalTicks;
    }

    /**
     * Applies at most one fault for this tick and returns a one-line description, or null when the
     * tick stays quiet. Call once per tick, before {@link Simulation#tick()}.
     */
    public String applyTo(int tick, Simulation simulation) {
        List<SimulatedPhone> phones = simulation.phones();
        if (phones.isEmpty()) {
            return null;
        }
        if (healIntervalTicks > 0 && tick > 0 && tick % healIntervalTicks == 0) {
            simulation.healAll();
            return "heal-all";
        }
        if (random.nextDouble() > faultProbability) {
            return null;
        }
        SimulatedPhone target = phones.get(random.nextInt(phones.size()));
        int kind = random.nextInt(FAULT_KINDS);
        switch (kind) {
            case 0:
                simulation.isolate(target.label());
                return "isolate " + target.label();
            case 1:
                simulation.radioDown(target.label());
                return "radio-down " + target.label();
            case 2:
                simulation.radioUp(target.label());
                return "radio-up " + target.label();
            default:
                simulation.healAll();
                return "heal-all";
        }
    }
}
