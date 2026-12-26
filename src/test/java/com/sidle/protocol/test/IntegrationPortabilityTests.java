package com.sidle.protocol.test;

import com.sidle.protocol.core.Beacon;
import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.Distance;
import com.sidle.protocol.core.FrameCodec;
import com.sidle.protocol.core.Freshness;
import com.sidle.protocol.core.FreshnessCalculator;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestMatcher;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.Message;
import com.sidle.protocol.core.MessageBuffer;
import com.sidle.protocol.core.Node;
import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;
import com.sidle.protocol.core.StalenessThreshold;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.fixture;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class IntegrationPortabilityTests {
    private IntegrationPortabilityTests() {
    }

    static void register() {
        test("Cell survives a multi-hop engine and codec integration path", () -> {
            TestSupport.Fixture b = fixture();
            TestSupport.Fixture c = fixture();
            Identity origin = id("origin-node");
            MeshGossipProtocol bEngine = new MeshGossipProtocol(id("node-b"), b.radio,
                    () -> Integer.valueOf(0), new FreshnessCalculator(b.time), b.gate);
            MeshGossipProtocol cEngine = new MeshGossipProtocol(id("node-c"), c.radio,
                    () -> Integer.valueOf(0), new FreshnessCalculator(c.time), c.gate);

            MeshGossipProtocol bAfter = bEngine.receive(origin(origin, 99_900L));
            Cell relayByB = bAfter.outgoingFrames().get(0);
            FrameCodec codec = new FrameCodec();
            Cell overWire = codec.decode(codec.encodeToString(relayByB));
            MeshGossipProtocol cAfter = cEngine.receive(overWire);

            assertTrue(cAfter.nodes().containsKey(origin));
            assertEquals(InterestSet.empty(), cAfter.node(origin).interests());
            assertEquals(Integer.valueOf(1), Integer.valueOf(cAfter.outgoingFrames().size()));
            assertEquals(id("node-c"), cAfter.outgoingFrames().get(0).relaySender());

            MeshGossipProtocol bCleared = bAfter.clearOutgoingFrames();
            MeshGossipProtocol bSeesC = bCleared.receive(cAfter.outgoingFrames().get(0));
            assertTrue(bSeesC.outgoingFrames().isEmpty());
            assertTrue(b.radio.sentFrames().isEmpty());
            assertTrue(c.radio.sentFrames().isEmpty());
        });

        test("Asymmetric relay-only knowledge retains peer with empty interests", () -> {
            TestSupport.Fixture f = fixture();
            Identity remote = id("remote-only");
            Cell relayed = origin(remote, 99_900L).relayedBy(id("other-hop"), 4L);
            MeshGossipProtocol after = f.engine().receive(relayed);
            assertTrue(after.nodes().containsKey(remote));
            assertEquals(Integer.valueOf(0), Integer.valueOf(after.node(remote).interests().size()));
            assertEquals(Integer.valueOf(1), Integer.valueOf(after.outgoingFrames().size()));
        });

        test("Pure core classes have no mutable instance fields", () -> {
            Class<?>[] pureTypes = new Class<?>[] {
                    Identity.class, Interest.class, InterestSet.class, Beacon.class, Message.class,
                    Node.class, Cell.class, Freshness.class, StalenessThreshold.class,
                    FreshnessCalculator.class, Distance.class, BucketedDistance.class,
                    InterestMatcher.class, SpeedDetector.class, SelfGating.class,
                    MeshGossipProtocol.class, FrameCodec.class, MessageBuffer.class
            };
            for (Class<?> type : pureTypes) {
                for (Field field : type.getDeclaredFields()) {
                    if (!Modifier.isStatic(field.getModifiers())) {
                        assertTrue(Modifier.isFinal(field.getModifiers()));
                    }
                }
            }
        });

        test("Freshness remains deterministic when injected clock advances", () -> {
            FakeTime time = new FakeTime(50_000L);
            FreshnessCalculator calculator = new FreshnessCalculator(time);
            Freshness first = calculator.calculate(49_000L);
            time.advance(29_000L);
            Freshness second = calculator.calculate(49_000L);
            assertEquals(Long.valueOf(1_000L), Long.valueOf(first.ageMillis()));
            assertEquals(Long.valueOf(30_000L), Long.valueOf(second.ageMillis()));
            assertTrue(second.isStale());
            assertEquals(Long.valueOf(1_000L), Long.valueOf(first.ageMillis()));
        });
    }
}
