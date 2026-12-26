package com.sidle.protocol.test;

import com.sidle.protocol.core.Beacon;
import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.Freshness;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.Message;
import com.sidle.protocol.core.Node;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNotSame;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class DataModelTests {
    private DataModelTests() {
    }

    static void register() {
        test("Identity hashes raw inputs and exposes only identityHash", () -> {
            Identity identity = new Identity("raw-own", "raw-peer");
            assertEquals(Integer.valueOf(64), Integer.valueOf(identity.identityHash().length()));
            assertTrue(identity.identityHash().matches("[0-9a-f]{64}"));
            assertFalse(identity.toString().contains("raw-own"));
            assertFalse(identity.toString().contains("raw-peer"));
            assertEquals(identity, new Identity("raw-own", "raw-peer"));
            assertEquals(identity, Identity.fromIdentityHash(identity.identityHash()));
            assertFalse(identity.equals(id("different")));
        });

        test("Interest and InterestSet are deterministic immutable values", () -> {
            Interest older = new Interest("alpha", 10L);
            Interest newer = new Interest("alpha", 20L);
            InterestSet set = new InterestSet(Arrays.asList(
                    new Interest("zeta", 1L), older, newer));
            assertEquals(Integer.valueOf(2), Integer.valueOf(set.size()));
            assertEquals(setOf("alpha", "zeta"), set.keys());
            assertTrue(set.contains("alpha"));
            assertFalse(set.contains("missing"));
            assertEquals(set, new InterestSet(newer, new Interest("zeta", 1L)));
            assertThrows(UnsupportedOperationException.class, () -> set.keys().add("nope"));
        });

        test("InterestSet store snapshot uses one supplied timestamp", () -> {
            FakeStore store = new FakeStore("b", "a");
            InterestSet set = InterestSet.fromStore(store, 42L);
            assertEquals(setOf("a", "b"), set.keys());
            assertEquals(InterestSet.fromKeys(setOf("b", "a"), 42L), set);
        });

        test("Beacon Message and Cell remain distinct wire-shaped objects", () -> {
            Identity sender = id("sender");
            InterestSet interests = InterestSet.of(new Interest("java", 5L));
            Beacon beacon = new Beacon(sender, 50L, BucketedDistance.NEAR, interests);
            Message message = new Message(sender, 60L, "hello");
            Cell cell = origin(sender, 70L);
            assertEquals(sender, beacon.sender());
            assertEquals(interests, beacon.interests());
            assertEquals("hello", message.body());
            assertEquals(Long.valueOf(60L), Long.valueOf(message.observedAtMillis()));
            assertEquals(sender, cell.identity());
            assertTrue(beacon.toString().startsWith("Beacon(identity="));
            assertTrue(message.toString().startsWith("Message(identity="));
            assertTrue(cell.toString().startsWith("Cell(identity="));
            assertFalse(cell.toString().contains("sender-own"));
        });

        test("Cell relay tagging is immutable and preserves gossip content", () -> {
            Identity peer = id("peer");
            Identity relay = id("relay");
            Cell original = origin(peer, 1_000L);
            Cell tagged = original.relayedBy(relay, 9L);
            assertNotSame(original, tagged);
            assertEquals(Long.valueOf(0L), Long.valueOf(original.relayNonce()));
            assertEquals(peer, original.relaySender());
            assertEquals(Long.valueOf(9L), Long.valueOf(tagged.relayNonce()));
            assertEquals(relay, tagged.relaySender());
            assertEquals(peer, tagged.identity());
            assertEquals(original.distance(), tagged.distance());
            assertTrue(tagged.isRelayed());
        });

        test("Node snapshots update by replacement", () -> {
            FakeTime time = new FakeTime(10_000L);
            Identity peer = id("node");
            Freshness freshness = new Freshness(9_000L, time);
            Node node = new Node(peer, InterestSet.empty(), freshness);
            InterestSet interests = InterestSet.of(new Interest("mesh", 1L));
            Node changed = node.withInterests(interests);
            assertNotSame(node, changed);
            assertEquals(InterestSet.empty(), node.interests());
            assertEquals(interests, changed.interestSet());
            assertEquals(freshness, changed.freshness());
        });

        test("Value constructors reject invalid inputs", () -> {
            assertThrows(IllegalArgumentException.class, () -> new Interest(" ", 0L));
            assertThrows(IllegalArgumentException.class, () -> new Interest("x", -1L));
            assertThrows(IllegalArgumentException.class,
                    () -> Identity.fromIdentityHash("not-a-hash"));
            assertThrows(IllegalArgumentException.class,
                    () -> origin(id("bad-time"), -1L));
            assertThrows(IllegalArgumentException.class,
                    () -> origin(id("bad-tag"), 1L).relayedBy(id("relay"), 0L));
        });
    }

    private static Set<String> setOf(String... values) {
        return new java.util.LinkedHashSet<String>(new ArrayList<String>(valuesList(values)));
    }

    private static List<String> valuesList(String[] values) {
        return Arrays.asList(values);
    }

    private static final class FakeStore implements com.sidle.protocol.extension.InterestStore {
        private final Set<String> keys;

        private FakeStore(String... keys) {
            this.keys = setOf(keys);
        }

        @Override
        public void set(String key) {
            throw new UnsupportedOperationException("Read-only fake");
        }

        @Override
        public void remove(String key) {
            throw new UnsupportedOperationException("Read-only fake");
        }

        @Override
        public Set<String> all() {
            return keys;
        }

        @Override
        public boolean contains(String key) {
            return keys.contains(key);
        }
    }
}
