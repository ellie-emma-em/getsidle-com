package com.sidle.protocol.sim;

import com.sidle.protocol.core.Identity;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * A cluster of simulated phones on one thread, advanced only by {@link #tick()}.
 *
 * <p>The loop is the whole contract: nobody sends, receives or times out between ticks, so a run
 * is a pure function of the seed, the fault calls and the number of ticks. Two runs of the same
 * script produce identical delivery logs, which is what makes a failure reproducible from a seed
 * instead of from a lucky re-run.
 */
public final class Simulation {
    private final VirtualClock clock;
    private final SimulatedNetwork network;
    private final Map<String, SimulatedPhone> phones = new LinkedHashMap<String, SimulatedPhone>();
    private final List<String> faultLog = new ArrayList<String>();
    private final int fragmentChars;
    private int tickCount;

    public Simulation(long seed) {
        this(seed, 0);
    }

    public Simulation(long seed, int fragmentChars) {
        this.clock = new VirtualClock();
        this.network = new SimulatedNetwork(seed);
        this.fragmentChars = fragmentChars;
    }

    public SimulatedPhone addPhone(String label) {
        if (phones.containsKey(label)) {
            throw new IllegalArgumentException("Duplicate phone label: " + label);
        }
        SimulatedPhone phone = new SimulatedPhone(label, this, fragmentChars);
        phones.put(label, phone);
        network.register(label, phone.radio());
        return phone;
    }

    public Identity identityOf(String label) {
        SimulatedPhone phone = phones.get(label);
        return phone == null ? null : phone.identity();
    }

    public SimulatedPhone phone(String label) {
        SimulatedPhone phone = phones.get(label);
        if (phone == null) {
            throw new IllegalArgumentException("Unknown phone: " + label);
        }
        return phone;
    }

    public List<SimulatedPhone> phones() {
        return Collections.unmodifiableList(new ArrayList<SimulatedPhone>(phones.values()));
    }

    /** Advances virtual time, delivers whatever is due, then lets every phone send its relays. */
    public int tick() {
        clock.tick();
        tickCount++;
        network.tick();
        for (SimulatedPhone phone : phones.values()) {
            phone.flush();
            phone.tick();
        }
        return tickCount;
    }

    /** Ticks until {@code condition} holds; returns false if it never did within {@code maxTicks}. */
    public boolean tickUntil(BooleanSupplier condition, int maxTicks) {
        if (condition.getAsBoolean()) {
            return true;
        }
        for (int i = 0; i < maxTicks; i++) {
            tick();
            if (condition.getAsBoolean()) {
                return true;
            }
        }
        return false;
    }

    public int tickCount() {
        return tickCount;
    }

    public VirtualClock clock() {
        return clock;
    }

    public SimulatedNetwork network() {
        return network;
    }

    /** Removes one phone from the mesh without touching the others. */
    public void isolate(String label) {
        network.isolate(label);
        noteFault("t=" + tickCount + " isolate " + label);
    }

    public void healAll() {
        network.healAll();
        noteFault("t=" + tickCount + " heal-all");
    }

    public void setInRange(String a, String b, boolean inRange) {
        network.setInRange(a, b, inRange);
        noteFault("t=" + tickCount + (inRange ? " link-up " : " link-down ") + a + "/" + b);
    }

    public void delay(String from, String to, int delayTicks) {
        network.setDelayTicks(from, to, delayTicks);
        noteFault("t=" + tickCount + " delay " + from + "->" + to + " by " + delayTicks);
    }

    public void dropRate(String from, String to, double rate) {
        network.setDropRate(from, to, rate);
        noteFault("t=" + tickCount + " loss " + from + "->" + to + " at " + rate);
    }

    public void radioDown(String label) {
        phone(label).radio().setAvailable(false);
        network.setSilent(label, true);
        noteFault("t=" + tickCount + " radio-down " + label);
    }

    public void radioUp(String label) {
        network.setSilent(label, false);
        phone(label).radio().setAvailable(true);
        noteFault("t=" + tickCount + " radio-up " + label);
    }

    /** Tick-stamped record of every fault the test (or the seeded injector) applied. */
    public List<String> faultLog() {
        return Collections.unmodifiableList(new ArrayList<String>(faultLog));
    }

    public void noteFault(String description) {
        faultLog.add(description);
    }
}
