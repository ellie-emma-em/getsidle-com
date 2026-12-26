package com.sidle.protocol.test;

import com.sidle.protocol.core.BatteryMetrics;
import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FrameCodec;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InMemoryRadio;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.Message;
import com.sidle.protocol.core.MessageBuffer;
import com.sidle.protocol.core.RadioTransport;
import com.sidle.protocol.extension.Radio;
import java.util.Map;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNotSame;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.fixture;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class TransportEncryptionBatteryTests {
    private TransportEncryptionBatteryTests() {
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

        test("Radio contract pins void callbacks and Object telemetry", () -> {
            assertEquals(void.class, Radio.class.getMethod("onReceive", Object.class).getReturnType());
            assertEquals(void.class, Radio.class.getMethod("onSend", Object.class).getReturnType());
            assertEquals(Object.class, Radio.class.getMethod("onTransmit", Object.class).getReturnType());
            assertEquals(Object.class,
                    Radio.class.getMethod("onReceiveDelayMs", Object.class).getReturnType());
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
            radio.onSend(new Message(peer, 11L, "application"));
            assertEquals(Integer.valueOf(1), Integer.valueOf(radio.cellsFor(peer).size()));
            assertEquals(cell, radio.receivedCells().get(peer).get(0));
            assertEquals(Integer.valueOf(1), Integer.valueOf(radio.sentFrames().size()));
            assertThrows(UnsupportedOperationException.class, () -> radio.cellsFor(peer).clear());
            assertThrows(UnsupportedOperationException.class, () -> radio.sentFrames().clear());
        });

        test("MessageBuffer FIFO transitions are immutable", () -> {
            Identity sender = id("buffer");
            MessageBuffer empty = new MessageBuffer(new ReverseEncryption());
            MessageBuffer one = empty.enqueue(new Message(sender, 1L, "first"));
            MessageBuffer two = one.enqueue(new Message(sender, 2L, "second"));
            assertTrue(empty.isEmpty());
            assertEquals(Integer.valueOf(1), Integer.valueOf(one.size()));
            assertEquals("first", two.peek().body());
            assertEquals("second", two.dequeue().peek().body());
            assertEquals("first", two.peek().body());
            assertThrows(UnsupportedOperationException.class, () -> two.messages().clear());
        });

        test("MessageBuffer encryption round-trips Unicode and delimiters", () -> {
            Message original = new Message(id("crypto"), 123L,
                    "hello 👋, Cell(identity=not-really) \n done");
            MessageBuffer buffer = new MessageBuffer(new ReverseEncryption()).enqueue(original);
            byte[] ciphertext = buffer.encryptNext(new byte[] {1, 2, 3});
            Message decrypted = buffer.decrypt(ciphertext);
            assertEquals(original, decrypted);
            MessageBuffer decryptedBuffer = buffer.decryptAndEnqueue(ciphertext);
            assertNotSame(buffer, decryptedBuffer);
            assertEquals(Integer.valueOf(2), Integer.valueOf(decryptedBuffer.size()));
            assertEquals(original, decryptedBuffer.messages().get(1));
        });

        test("MessageBuffer rejects invalid encrypted payloads and empty keys", () -> {
            MessageBuffer buffer = new MessageBuffer(new ReverseEncryption())
                    .enqueue(new Message(id("bad-crypto"), 1L, "body"));
            assertThrows(IllegalArgumentException.class,
                    () -> buffer.encryptNext(new byte[0]));
            assertThrows(IllegalArgumentException.class,
                    () -> buffer.decrypt(new byte[] {1, 2, 3}));
        });

        test("BatteryMetrics reads nullable telemetry and models zero idle cost", () -> {
            BatteryMetrics metrics = BatteryMetrics.read(new FakeBattery(Double.valueOf(0.25d),
                    Integer.valueOf(120)));
            assertEquals(Double.valueOf(0.25d), metrics.levelFraction());
            assertEquals(Integer.valueOf(120), metrics.timeToEmptyMinutes());
            assertEquals(Double.valueOf(0.0d), Double.valueOf(metrics.idleCostFraction()));
            assertFalse(metrics.isBatteryLow(0.20d));
            assertTrue(metrics.isBatteryLow(0.25d));
            BatteryMetrics unknown = BatteryMetrics.read(new FakeBattery(null, null));
            assertEquals(null, unknown.levelFraction());
            assertEquals(null, unknown.timeToEmptyMinutes());
            assertFalse(unknown.isBatteryLow(0.5d));
        });

        test("BatteryMetrics reads optional transmission cost", () -> {
            InMemoryRadio radio = new InMemoryRadio();
            radio.setTransmitCost(Double.valueOf(0.01d));
            BatteryMetrics metrics = BatteryMetrics.read(
                    new FakeBattery(Double.valueOf(0.8d), null), radio, null);
            assertEquals(Double.valueOf(0.01d), metrics.transmissionCost());
            assertEquals(Double.valueOf(0.0d), Double.valueOf(metrics.idleCostFraction()));
            assertThrows(IllegalArgumentException.class,
                    () -> BatteryMetrics.read(new FakeBattery(Double.valueOf(1.2d), null)));
            assertThrows(IllegalArgumentException.class,
                    () -> BatteryMetrics.read(new FakeBattery(Double.valueOf(0.5d),
                            Integer.valueOf(-1))));
        });
    }
}
