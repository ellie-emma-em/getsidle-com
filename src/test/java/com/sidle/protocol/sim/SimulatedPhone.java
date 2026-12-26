package com.sidle.protocol.sim;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.Freshness;
import com.sidle.protocol.core.FreshnessCalculator;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.RadioTransport;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;
import com.sidle.protocol.extension.Geolocation;
import com.sidle.protocol.extension.Motion;

/**
 * One phone in the simulation: a real {@link MeshGossipProtocol} behind a real
 * {@link RadioTransport}, with only the hardware faked.
 *
 * <p>The engine, the transport and the codec are the shipped classes. Nothing here reimplements
 * a protocol rule, so a test that passes here is a statement about production code — the same
 * property that makes deterministic simulation worth building.
 */
public final class SimulatedPhone {
    private static final double DRIVING_SPEED_MPS = 40.0d;

    private final String label;
    private final Identity identity;
    private final VirtualClock clock;
    private final Simulation simulation;
    private final SimulatedRadio radio;
    private final MutableGeolocation geolocation = new MutableGeolocation();
    private final FreshnessCalculator freshness;
    private final SpeedDetector speedDetector = new SpeedDetector(15.0d);

    private RadioTransport transport;
    private RangeWatch watch = RangeWatch.empty();

    SimulatedPhone(String label, Simulation simulation, int fragmentChars) {
        if (label == null || simulation == null) {
            throw new NullPointerException("Phone label and simulation must not be null");
        }
        this.label = label;
        this.simulation = simulation;
        this.clock = simulation.clock();
        this.identity = Identity.of(label + "-own", label + "-peer");
        this.radio = new SimulatedRadio(label, simulation.network(), fragmentChars);
        this.freshness = new FreshnessCalculator(clock);
        this.transport = new SimTransport(radio, new MeshGossipProtocol(identity, radio,
                geolocation, freshness, SelfGating.initial(speedDetector)));
        radio.attach(new FrameSink() {
            @Override
            public void deliver(String fromNode, Object payload) {
                if (!label.equals(fromNode)) {
                    Identity sender = SimulatedPhone.this.simulation.identityOf(fromNode);
                    if (sender != null) {
                        watch = watch.withContact(sender, clock.nowMillis());
                    }
                }
                if (payload instanceof Cell) {
                    watch = watch.withContact(((Cell) payload).identity(), clock.nowMillis());
                }
                transport.onReceive(payload);
            }
        });
    }

    /** Records a direct sighting of {@code peer} at the current virtual time. */
    public void observe(Identity peer) {
        observe(peer, clock.nowMillis());
    }

    public void observe(Identity peer, long observedAtMillis) {
        watch = watch.withContact(peer, clock.nowMillis());
        transport.onReceive(new Cell(peer, observedAtMillis, BucketedDistance.NEAR));
    }

    /** Feeds an already-built cell, relay metadata and all, exactly as the air would. */
    public void receive(Cell cell) {
        transport.onReceive(cell);
    }

    /** Sends every pending relay. Returns how many frames left the phone. */
    public int flush() {
        return transport.flushOutgoingFrames();
    }

    /** Lets the radio release one queued fragment, if any. */
    void tick() {
        radio.tick();
    }

    public MeshGossipProtocol protocol() {
        return transport.protocol();
    }

    public boolean knows(Identity peer) {
        return protocol().nodes().containsKey(peer);
    }

    public int peerCount() {
        return protocol().nodes().size();
    }

    public Freshness freshnessOf(Identity peer) {
        if (!knows(peer)) {
            return null;
        }
        return freshness.calculate(protocol().node(peer).freshness().observedAtMillis());
    }

    public boolean isReachable(Identity peer) {
        return watch.isReachable(peer, clock.nowMillis());
    }

    public RangeWatch rangeWatch() {
        return watch;
    }

    /** Applies a motion state; the engine is rebuilt because both it and the transport are immutable. */
    public void setDriving(boolean driving) {
        SelfGating gate = SelfGating.initial(speedDetector)
                .apply(new FixedMotion(driving ? DRIVING_SPEED_MPS : 0.0d));
        transport = new SimTransport(radio, protocol().withSelfGating(gate));
    }

    /** Sets the distance bucket reported by the geolocation seam, or null for unavailable. */
    public void setDistanceBucket(Integer bucketIndex) {
        geolocation.set(bucketIndex);
    }

    public String label() {
        return label;
    }

    public Identity identity() {
        return identity;
    }

    public SimulatedRadio radio() {
        return radio;
    }

    private static final class SimTransport extends RadioTransport {
        private SimTransport(SimulatedRadio radio, MeshGossipProtocol protocol) {
            super(radio, protocol);
        }
    }

    private static final class MutableGeolocation implements Geolocation {
        private Integer bucket = Integer.valueOf(0);

        private void set(Integer bucketIndex) {
            this.bucket = bucketIndex;
        }

        @Override
        public Integer bucketedDistanceMeters() {
            return bucket;
        }
    }

    private static final class FixedMotion implements Motion {
        private final Double speedMps;

        private FixedMotion(double speedMps) {
            this.speedMps = Double.valueOf(speedMps);
        }

        @Override
        public Double speedMps() {
            return speedMps;
        }

        @Override
        public boolean isDriving() {
            return false;
        }
    }
}
