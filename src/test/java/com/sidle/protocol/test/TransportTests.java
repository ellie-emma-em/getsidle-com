package com.sidle.protocol.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FrameCodec;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InMemoryRadio;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.RadioTransport;
import com.sidle.protocol.extension.Radio;
import java.util.Map;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.fixture;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class TransportTests {
    private TransportTests() {
    }

    static void register() {
        test("FrameCodec map and canonical Cell string round-trip", () -> {
            FrameCodec codec = new FrameCodec();
            Cell cell = origin(id("codec"), 12_345L);
            Map<String, Object> encoded = codec.encode(cell);
            assertEquals(Integer.valueOf(5), Integer.valueOf(encoded.size()));
            assertEquals(cell.identity().identityHash(), encoded.get("identity"));
            assertEquals(Long.valueOf(12_345L), encoded.get("observedAtMillis"));
            assertEquals("NEAR", encoded.get("distance"));
            assertEquals(Long.valueOf(0L), encoded.get("relayNonce"));
            assertEquals(cell, codec.decode(encoded));
            assertEquals(cell, codec.decode(cell.toString()));
            assertEquals(cell.toString(), codec.encodeToString(cell));
            assertEquals(cell.toString(), codec.toWire(encoded));
            assertEquals(encoded, codec.decodeToMap(cell.toString()));
        });

        test("FrameCodec preserves relay sender and nonce", () -> {
            FrameCodec codec = new FrameCodec();
            Cell relayed = new Cell(id("origin"), 50L, BucketedDistance.FAR)
                    .relayedBy(id("relay"), 99L);
            Cell decoded = codec.decode(codec.encodeToString(relayed));
            assertEquals(relayed, decoded);
            assertEquals(Long.valueOf(99L), Long.valueOf(decoded.relayNonce()));
            assertEquals(relayed.relaySender(), decoded.relaySender());
            assertEquals(BucketedDistance.FAR, decoded.distance());
        });

        test("FrameCodec rejects malformed wire input", () -> {
            FrameCodec codec = new FrameCodec();
            Cell cell = origin(id("strict-codec"), 1L);
            Map<String, Object> extra = codec.encode(cell);
            extra.put("exactMeters", Integer.valueOf(12));
            assertThrows(IllegalArgumentException.class, () -> codec.decode(extra));
            assertThrows(IllegalArgumentException.class, () -> codec.decode("Cell(no)"));
            assertThrows(IllegalArgumentException.class,
                    () -> codec.decode(cell.toString() + "junk"));
        });

        test("Radio contract pins void callbacks and availability", () -> {
            assertEquals(void.class, Radio.class.getMethod("onReceive", Object.class).getReturnType());
            assertEquals(void.class, Radio.class.getMethod("onSend", Object.class).getReturnType());
            assertEquals(boolean.class, Radio.class.getMethod("isAvailable").getReturnType());
            assertThrows(ClassNotFoundException.class,
                    () -> Class.forName("com.sidle.protocol.core.Frame"));
        });

        test("RadioTransport receives by void callback and flushes relays", () -> {
            TestSupport.Fixture f = fixture();
            RadioTransport transport = new RadioTransport(f.radio, f.engine()) { };
            Cell incoming = origin(id("transport"), 99_900L);
            transport.onReceive(incoming);
            assertTrue(transport.protocol().nodes().containsKey(incoming.identity()));
            assertEquals(Integer.valueOf(1),
                    Integer.valueOf(transport.protocol().outgoingFrames().size()));
            assertTrue(f.radio.sentFrames().isEmpty());
            assertEquals(Integer.valueOf(1), Integer.valueOf(transport.flushOutgoingFrames()));
            assertEquals(Integer.valueOf(1), Integer.valueOf(f.radio.sentFrames().size()));
            assertEquals(transport.protocol().nodes().keySet().iterator().next(),
                    ((Cell) f.radio.sentFrames().get(0)).identity());
            assertTrue(transport.protocol().outgoingFrames().isEmpty());
            assertEquals(Integer.valueOf(0), Integer.valueOf(transport.flushOutgoingFrames()));
        });

        test("RadioTransport leaves pending frames when radio becomes unavailable", () -> {
            TestSupport.Fixture f = fixture();
            RadioTransport transport = new RadioTransport(f.radio, f.engine()) { };
            transport.onReceive(origin(id("pending"), 99_900L));
            f.radio.setAvailable(false);
            assertEquals(Integer.valueOf(0), Integer.valueOf(transport.flushOutgoingFrames()));
            assertEquals(Integer.valueOf(1),
                    Integer.valueOf(transport.protocol().outgoingFrames().size()));
            assertTrue(f.radio.sentFrames().isEmpty());
        });

        test("RadioTransport overload carries interests without changing Radio shape", () -> {
            TestSupport.Fixture f = fixture();
            RadioTransport transport = new RadioTransport(f.radio, f.engine()) { };
            Identity peer = id("transport-interests");
            InterestSet interests = InterestSet.of(new Interest("one", 1L));
            transport.onReceive(origin(peer, 99_900L), interests);
            assertEquals(interests, transport.protocol().node(peer).interests());
        });

        test("InMemoryRadio exposes hardware-free snapshots", () -> {
            InMemoryRadio radio = new InMemoryRadio();
            Identity peer = id("memory-radio");
            Cell cell = origin(peer, 10L);
            radio.onReceive(cell);
            radio.onSend(cell);
            assertEquals(Integer.valueOf(1), Integer.valueOf(radio.cellsFor(peer).size()));
            assertEquals(cell, radio.receivedCells().get(peer).get(0));
            assertEquals(Integer.valueOf(1), Integer.valueOf(radio.sentFrames().size()));
            assertThrows(UnsupportedOperationException.class, () -> radio.cellsFor(peer).clear());
            assertThrows(UnsupportedOperationException.class, () -> radio.sentFrames().clear());
        });
    }
}
