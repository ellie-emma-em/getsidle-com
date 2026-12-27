package com.sidle.protocol.test;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FreshnessCalculator;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNotSame;
import static com.sidle.protocol.test.Harness.assertSame;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.fixture;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class MotionGossipTests {
    private MotionGossipTests() {
    }

    static void register() {
        test("SpeedDetector classifies null idle moving and driving", () -> {
            SpeedDetector detector = new SpeedDetector(15.0d);
            assertEquals(SelfGating.State.IDLE, detector.classify(null));
            assertEquals(SelfGating.State.IDLE, detector.classify(Double.valueOf(0.0d)));
            assertEquals(SelfGating.State.MOVING, detector.classify(Double.valueOf(2.0d)));
            assertEquals(SelfGating.State.DRIVING, detector.classify(Double.valueOf(15.0d)));
            assertEquals(SelfGating.State.MOVING,
                    new SpeedDetector(20.0d).classify(Double.valueOf(15.0d)));
            assertThrows(IllegalArgumentException.class,
                    () -> detector.classify(Double.valueOf(Double.NaN)));
            assertThrows(IllegalArgumentException.class,
                    () -> detector.classify(Double.valueOf(-1.0d)));
        });

        test("SelfGating computes driving from speed not device hint", () -> {
            SelfGating initial = new SelfGating(new SpeedDetector(15.0d));
            SelfGating stillIdle = initial.apply(new FakeMotion(Double.valueOf(0.0d), true));
            assertEquals(SelfGating.State.IDLE, stillIdle.state());
            SelfGating driving = initial.apply(new FakeMotion(Double.valueOf(20.0d), false));
            assertEquals(SelfGating.State.DRIVING, driving.state());
            assertTrue(driving.state().isDriving());
            assertFalse(driving.allowsMessaging());
            assertFalse(driving.allowsRelaying());
            assertFalse(driving.allowsInterestUpdates());
            assertEquals(SelfGating.State.IDLE, initial.state());
            assertNotSame(initial, driving);
        });

        test("Unknown Cell is discovered and relayed without calling radio send", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol initial = f.engine();
            Identity peer = id("discovery");
            InterestSet interests = InterestSet.of(new Interest("mesh", 1L));
            MeshGossipProtocol next = initial.receive(origin(peer, 99_900L), interests);

            assertTrue(initial.nodes().isEmpty());
            assertEquals(interests, next.node(peer).interests());
            assertEquals(Integer.valueOf(1), Integer.valueOf(next.outgoingFrames().size()));
            Cell relay = next.outgoingFrames().get(0);
            assertEquals(peer, relay.identity());
            assertEquals(f.local, relay.relaySender());
            assertEquals(Long.valueOf(1L), Long.valueOf(relay.relayNonce()));
            assertTrue(f.radio.sentFrames().isEmpty());
        });

        test("Known peer updates freshness but is not relayed again", () -> {
            TestSupport.Fixture f = fixture();
            Identity peer = id("known");
            MeshGossipProtocol first = f.engine().receive(origin(peer, 99_000L));
            MeshGossipProtocol cleared = first.clearOutgoingFrames();
            MeshGossipProtocol second = cleared.receive(origin(peer, 99_900L));
            assertEquals(Long.valueOf(100L),
                    Long.valueOf(second.node(peer).freshness().ageMillis()));
            assertTrue(second.outgoingFrames().isEmpty());
            assertEquals(Long.valueOf(1_000L),
                    Long.valueOf(first.node(peer).freshness().ageMillis()));
        });

        test("Same relay sender and nonce is dropped", () -> {
            TestSupport.Fixture f = fixture();
            Cell relayed = origin(id("looped-peer"), 99_900L).relayedBy(id("upstream"), 7L);
            MeshGossipProtocol first = f.engine().receive(relayed);
            MeshGossipProtocol cleared = first.clearOutgoingFrames();
            MeshGossipProtocol duplicate = cleared.receive(relayed);
            assertSame(cleared, duplicate);
            assertTrue(duplicate.outgoingFrames().isEmpty());
        });

        test("Own relay tag closes a gossip loop", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol discovered = f.engine().receive(origin(id("loop"), 99_900L));
            Cell ownRelay = discovered.outgoingFrames().get(0);
            MeshGossipProtocol cleared = discovered.clearOutgoingFrames();
            assertSame(cleared, cleared.receive(ownRelay));
        });

        test("Driving disables relay messaging and interest updates", () -> {
            TestSupport.Fixture f = fixture();
            f.gate = f.gate.apply(new FakeMotion(Double.valueOf(30.0d), false));
            MeshGossipProtocol driving = f.engine();
            Identity peer = id("driving-peer");
            InterestSet interests = InterestSet.of(new Interest("unsafe-update", 1L));
            MeshGossipProtocol next = driving.receive(origin(peer, 99_900L), interests);
            assertFalse(next.allowsMessaging());
            assertTrue(next.outgoingFrames().isEmpty());
            assertEquals(InterestSet.empty(), next.node(peer).interests());
            assertSame(next, next.updateInterests(peer, interests));
        });

        test("Unavailable radio permits discovery but no relay", () -> {
            TestSupport.Fixture f = fixture();
            f.radio.setAvailable(false);
            Identity peer = id("offline");
            MeshGossipProtocol next = f.engine().receive(origin(peer, 99_900L));
            assertTrue(next.nodes().containsKey(peer));
            assertTrue(next.outgoingFrames().isEmpty());
        });

        test("Stale discovery is retained locally but not relayed", () -> {
            TestSupport.Fixture f = fixture();
            Identity peer = id("stale");
            MeshGossipProtocol next = f.engine().receive(origin(peer, 70_000L));
            assertTrue(next.node(peer).freshness().isStale());
            assertTrue(next.outgoingFrames().isEmpty());
        });

        test("Non-NEAR or unknown local bucket fails closed", () -> {
            TestSupport.Fixture f = fixture();
            Cell cell = origin(id("out-of-range"), 99_900L);
            MeshGossipProtocol medium = new MeshGossipProtocol(f.local, f.radio,
                    () -> Integer.valueOf(1), new FreshnessCalculator(f.time), f.gate);
            assertSame(medium, medium.receive(cell));
            MeshGossipProtocol unknown = new MeshGossipProtocol(f.local, f.radio,
                    () -> null, new FreshnessCalculator(f.time), f.gate);
            assertSame(unknown, unknown.receive(cell));
            assertTrue(medium.nodes().isEmpty());
        });

        test("Relay nonce increases across immutable transitions", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol first = f.engine().receive(origin(id("one"), 99_900L));
            MeshGossipProtocol second = first.receive(origin(id("two"), 99_800L));
            assertEquals(Long.valueOf(1L), Long.valueOf(
                    first.outgoingFrames().get(0).relayNonce()));
            assertEquals(Long.valueOf(2L), Long.valueOf(
                    second.outgoingFrames().get(1).relayNonce()));
            assertEquals(Integer.valueOf(1), Integer.valueOf(first.outgoingFrames().size()));
            assertEquals(Integer.valueOf(2), Integer.valueOf(second.outgoingFrames().size()));
            assertEquals(Long.valueOf(3L), Long.valueOf(second.nextRelayNonce()));
        });

        test("Engine collections cannot be mutated by callers", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol next = f.engine().receive(origin(id("immutable"), 99_900L));
            assertThrows(UnsupportedOperationException.class, () -> next.nodes().clear());
            assertThrows(UnsupportedOperationException.class, () -> next.outgoingFrames().clear());
        });

        test("Discovery is bounded and recent contact protects an active node from eviction", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol engine = f.engine();
            for (int i = 0; i < MeshGossipProtocol.MAX_NODES; i++) {
                engine = engine.receive(origin(id("bounded-" + i), 99_900L));
            }
            Identity active = id("bounded-0");
            Identity oldest = id("bounded-1");
            engine = engine.receive(origin(active, 99_950L)).clearOutgoingFrames();
            engine = engine.receive(origin(id("bounded-extra"), 99_990L));
            assertEquals(Integer.valueOf(MeshGossipProtocol.MAX_NODES),
                    Integer.valueOf(engine.nodes().size()));
            assertTrue(engine.nodes().containsKey(active));
            assertFalse(engine.nodes().containsKey(oldest));
            assertTrue(engine.outgoingFrames().size() <= MeshGossipProtocol.MAX_OUTGOING_FRAMES);
        });

        test("A full relay history fails closed and expired tags cannot restart a stale loop", () -> {
            TestSupport.Fixture f = fixture();
            MeshGossipProtocol engine = f.engine();
            Cell firstRelay = null;
            for (int i = 0; i < MeshGossipProtocol.MAX_SEEN_FRAMES; i++) {
                engine = engine.receive(origin(id("seen-" + i), 99_900L));
                if (i == 0) {
                    firstRelay = engine.outgoingFrames().get(0);
                }
            }
            assertEquals(Integer.valueOf(MeshGossipProtocol.MAX_SEEN_FRAMES),
                    Integer.valueOf(engine.seenFrameCount()));
            engine = engine.clearOutgoingFrames();
            MeshGossipProtocol full = engine.receive(origin(id("seen-overflow"), 99_900L));
            assertTrue(full.outgoingFrames().isEmpty());
            assertEquals(Integer.valueOf(MeshGossipProtocol.MAX_SEEN_FRAMES),
                    Integer.valueOf(full.seenFrameCount()));
            assertSame(full, full.receive(firstRelay));

            f.time.advance(MeshGossipProtocol.SEEN_FRAME_RETENTION_MILLIS + 1_000L);
            MeshGossipProtocol expired = full.receive(firstRelay);
            assertTrue(expired.outgoingFrames().isEmpty());
            assertTrue(expired.node(firstRelay.identity()).freshness().isStale());
        });

        test("Future discovery beyond the uniform skew is never relayed", () -> {
            TestSupport.Fixture f = fixture();
            long accepted = 100_000L + com.sidle.protocol.core.FloodPolicy.MAX_FUTURE_SKEW_MILLIS;
            MeshGossipProtocol atBoundary = f.engine().receive(origin(id("future-edge"), accepted));
            assertEquals(Integer.valueOf(1), Integer.valueOf(atBoundary.outgoingFrames().size()));
            MeshGossipProtocol beyond = f.engine().receive(origin(id("future-beyond"), accepted + 1L));
            assertTrue(beyond.nodes().containsKey(id("future-beyond")));
            assertTrue(beyond.outgoingFrames().isEmpty());
        });
    }
}
