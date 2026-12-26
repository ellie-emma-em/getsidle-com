package com.sidle.protocol.sim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Random;
import java.util.Set;
import java.util.LinkedHashSet;

/**
 * In-memory broadcast network with per-link range, delay and loss, driven by explicit ticks.
 *
 * <p>Nothing is delivered between ticks, so a run is decided entirely by the test: the same seed,
 * the same fault calls and the same tick order always produce the same delivery log. Links are
 * directed — the real radio hears better than it speaks — and {@link #setInRange} sets both
 * directions because a two-way conversation needs both.
 *
 * <p>Loss draws come from one seeded {@link Random} in registration order, which keeps them
 * reproducible; when a link has no loss configured no draw is made at all.
 */
public final class SimulatedNetwork {
    private static final int DEFAULT_DELAY_TICKS = 1;

    private final Map<String, FrameSink> sinks = new LinkedHashMap<String, FrameSink>();
    private final Map<String, Link> links = new LinkedHashMap<String, Link>();
    private final PriorityQueue<Delivery> queue =
            new PriorityQueue<Delivery>(new Comparator<Delivery>() {
                @Override
                public int compare(Delivery left, Delivery right) {
                    if (left.deliverAtTick != right.deliverAtTick) {
                        return left.deliverAtTick < right.deliverAtTick ? -1 : 1;
                    }
                    return left.sequence < right.sequence ? -1 : (left.sequence == right.sequence ? 0 : 1);
                }
            });
    private final List<String> log = new ArrayList<String>();
    private final Map<String, Integer> deliveriesTo = new LinkedHashMap<String, Integer>();
    private final Random dropRandom;
    private final Set<String> silent = new LinkedHashSet<String>();

    private long tick;
    private long sequence;

    public SimulatedNetwork(long seed) {
        this.dropRandom = new Random(seed);
    }

    public void register(String node, FrameSink sink) {
        if (node == null || sink == null) {
            throw new NullPointerException("Node and sink must not be null");
        }
        sinks.put(node, sink);
    }

    public List<String> nodes() {
        return Collections.unmodifiableList(new ArrayList<String>(sinks.keySet()));
    }

    /** Sends a payload from {@code from} to every other registered node whose link admits it. */
    public void send(String from, Object payload) {
        if (from == null || payload == null) {
            throw new NullPointerException("Sender and payload must not be null");
        }
        if (!sinks.containsKey(from)) {
            throw new IllegalArgumentException("Unknown sender: " + from);
        }
        for (String to : sinks.keySet()) {
            if (to.equals(from)) {
                continue;
            }
            schedule(from, to, payload);
        }
    }

    public void tick() {
        tick++;
        while (!queue.isEmpty() && queue.peek().deliverAtTick <= tick) {
            Delivery delivery = queue.poll();
            log.add("t=" + delivery.deliverAtTick + " " + delivery.from + "->" + delivery.to
                    + " " + delivery.payload);
            String key = delivery.to + "|" + delivery.payload;
            Integer seen = deliveriesTo.get(key);
            deliveriesTo.put(key, Integer.valueOf(seen == null ? 1 : seen.intValue() + 1));
            FrameSink sink = sinks.get(delivery.to);
            if (sink != null) {
                sink.deliver(delivery.from, delivery.payload);
            }
        }
    }

    public long ticks() {
        return tick;
    }

    public int pending() {
        return queue.size();
    }

    public List<String> log() {
        return Collections.unmodifiableList(new ArrayList<String>(log));
    }

    /** Frames that reached the same node twice with an identical payload; must stay empty. */
    public List<String> duplicateDeliveries() {
        List<String> duplicates = new ArrayList<String>();
        for (Map.Entry<String, Integer> entry : deliveriesTo.entrySet()) {
            if (entry.getValue().intValue() > 1) {
                duplicates.add(entry.getKey() + " x" + entry.getValue());
            }
        }
        return Collections.unmodifiableList(duplicates);
    }

    public int deliveredTo(String node) {
        int total = 0;
        for (Map.Entry<String, Integer> entry : deliveriesTo.entrySet()) {
            if (entry.getKey().startsWith(node + "|")) {
                total += entry.getValue().intValue();
            }
        }
        return total;
    }

    public void setInRange(String a, String b, boolean inRange) {
        requireNode(a);
        requireNode(b);
        link(a, b).inRange = inRange;
        link(b, a).inRange = inRange;
    }

    public void setDelayTicks(String from, String to, int delayTicks) {
        if (delayTicks < 0) {
            throw new IllegalArgumentException("Delay must be non-negative");
        }
        link(from, to).delayTicks = delayTicks;
    }

    public void setDropRate(String from, String to, double dropRate) {
        if (dropRate < 0.0d || dropRate > 1.0d) {
            throw new IllegalArgumentException("Drop rate must be within 0..1");
        }
        link(from, to).dropRate = dropRate;
    }

    public boolean isInRange(String a, String b) {
        return link(a, b).inRange;
    }

    /** Cuts every link touching {@code node}, in both directions. */
    public void isolate(String node) {
        requireNode(node);
        for (String other : sinks.keySet()) {
            if (other.equals(node)) {
                continue;
            }
            setInRange(node, other, false);
        }
    }

    /** Restores range, default delay and no loss on every link. */
    public void healAll() {
        for (Link link : links.values()) {
            link.inRange = true;
            link.delayTicks = DEFAULT_DELAY_TICKS;
            link.dropRate = 0.0d;
        }
    }

    public int defaultDelayMillis() {
        return DEFAULT_DELAY_TICKS * (int) VirtualClock.TICK_MILLIS;
    }

    /** A phone with its radio off neither transmits nor receives, exactly like the hardware. */
    public void setSilent(String node, boolean silentNow) {
        requireNode(node);
        if (silentNow) {
            silent.add(node);
        } else {
            silent.remove(node);
        }
    }

    public boolean isSilent(String node) {
        return silent.contains(node);
    }

    private void schedule(String from, String to, Object payload) {
        Link link = link(from, to);
        if (silent.contains(to)) {
            log.add("t=" + (tick + 1) + " " + from + "->" + to + " DROPPED(radio-off)");
            return;
        }
        if (!link.inRange) {
            log.add("t=" + (tick + 1) + " " + from + "->" + to + " DROPPED(out-of-range)");
            return;
        }
        if (link.dropRate > 0.0d && dropRandom.nextDouble() < link.dropRate) {
            log.add("t=" + (tick + 1) + " " + from + "->" + to + " DROPPED(loss)");
            return;
        }
        long deliverAt = tick + 1L + link.delayTicks;
        queue.add(new Delivery(deliverAt, sequence++, from, to, payload));
    }

    private Link link(String a, String b) {
        String key = a + '\u0000' + b;
        Link link = links.get(key);
        if (link == null) {
            link = new Link();
            links.put(key, link);
        }
        return link;
    }

    private void requireNode(String node) {
        if (!sinks.containsKey(node)) {
            throw new IllegalArgumentException("Unknown node: " + node);
        }
    }

    private static final class Link {
        private boolean inRange = true;
        private int delayTicks = DEFAULT_DELAY_TICKS;
        private double dropRate;
    }

    private static final class Delivery {
        private final long deliverAtTick;
        private final long sequence;
        private final String from;
        private final String to;
        private final Object payload;

        private Delivery(long deliverAtTick, long sequence, String from, String to, Object payload) {
            this.deliverAtTick = deliverAtTick;
            this.sequence = sequence;
            this.from = from;
            this.to = to;
            this.payload = payload;
        }
    }
}
