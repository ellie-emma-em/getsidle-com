package com.sidle.protocol.test;

import com.sidle.protocol.core.Beacon;
import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Distance;
import com.sidle.protocol.core.Freshness;
import com.sidle.protocol.core.FreshnessCalculator;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InMemoryRadio;
import com.sidle.protocol.core.Interest;
import com.sidle.protocol.core.InterestMatcher;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.Message;
import com.sidle.protocol.core.StalenessThreshold;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;
import static com.sidle.protocol.test.TestSupport.id;
import static com.sidle.protocol.test.TestSupport.origin;

final class FreshnessDistanceInterestTests {
    private FreshnessDistanceInterestTests() {
    }

    static void register() {
        test("Freshness uses inclusive 30 second staleness boundary", () -> {
            FakeTime time = new FakeTime(100_000L);
            FreshnessCalculator calculator = new FreshnessCalculator(time);
            assertFalse(calculator.calculate(70_001L).isStale());
            assertEquals(Long.valueOf(29_999L),
                    Long.valueOf(calculator.calculate(70_001L).ageMillis()));
            assertTrue(calculator.calculate(70_000L).isStale());
            assertEquals(Long.valueOf(30_000L),
                    Long.valueOf(calculator.calculate(70_000L).ageMillis()));
            assertTrue(calculator.calculate(1L).isStale());
        });

        test("Freshness clamps future observations and supports injected thresholds", () -> {
            FakeTime time = new FakeTime(10_000L);
            Freshness future = new Freshness(12_000L, time);
            assertEquals(Long.valueOf(0L), Long.valueOf(future.ageMillis()));
            assertFalse(future.isStale());
            FreshnessCalculator custom = new FreshnessCalculator(time,
                    new StalenessThreshold(1_000L));
            assertFalse(custom.calculate(9_001L).isStale());
            assertTrue(custom.calculate(9_000L).isStale());
        });

        test("FreshnessCalculator accepts every Task 02 timestamp shape", () -> {
            FakeTime time = new FakeTime(5_000L);
            FreshnessCalculator calculator = new FreshnessCalculator(time);
            Identity identity = id("timestamps");
            assertEquals(Long.valueOf(1_000L), Long.valueOf(
                    calculator.from(origin(identity, 4_000L)).ageMillis()));
            assertEquals(Long.valueOf(1_000L), Long.valueOf(calculator.from(
                    new Beacon(identity, 4_000L, BucketedDistance.NEAR)).ageMillis()));
            assertEquals(Long.valueOf(1_000L), Long.valueOf(calculator.from(
                    new Message(identity, 4_000L, "body")).ageMillis()));
        });

        test("Receive delay telemetry is optional and has no idle polling", () -> {
            FakeTime time = new FakeTime(1_000L);
            FreshnessCalculator calculator = new FreshnessCalculator(time);
            InMemoryRadio radio = new InMemoryRadio();
            assertEquals(null, calculator.receiveDelayMillis(radio, null));
            radio.setReceiveDelayMs(Integer.valueOf(25));
            assertEquals(Long.valueOf(25L), calculator.receiveDelayMillis(radio, null));
            radio.setReceiveDelayMs("unsupported");
            assertThrows(IllegalArgumentException.class,
                    () -> calculator.receiveDelayMillis(radio, null));
        });

        test("Distance boundaries are NEAR MEDIUM FAR BOTHERSOME", () -> {
            assertEquals(Distance.NEAR, Distance.bucketOf(0));
            assertEquals(Distance.NEAR, Distance.bucketOf(49));
            assertEquals(Distance.MEDIUM, Distance.bucketOf(50));
            assertEquals(Distance.MEDIUM, Distance.bucketOf(99));
            assertEquals(Distance.FAR, Distance.bucketOf(100));
            assertEquals(Distance.FAR, Distance.bucketOf(499));
            assertEquals(Distance.BOTHERSOME, Distance.bucketOf(500));
            assertEquals(Distance.BOTHERSOME, Distance.bucketOf(Integer.MAX_VALUE));
            assertThrows(IllegalArgumentException.class, () -> Distance.bucketOf(-1));
        });

        test("BucketedDistance delegates indices and proximity predicates", () -> {
            assertEquals(Integer.valueOf(0), Integer.valueOf(
                    BucketedDistance.bucketOf(49).bucketIndex()));
            assertEquals(Integer.valueOf(1), Integer.valueOf(
                    BucketedDistance.bucketOf(50).bucketIndex()));
            assertEquals(Integer.valueOf(2), Integer.valueOf(
                    BucketedDistance.bucketOf(100).bucketIndex()));
            assertEquals(Integer.valueOf(3), Integer.valueOf(
                    BucketedDistance.bucketOf(500).bucketIndex()));
            assertTrue(BucketedDistance.NEAR.isNear());
            assertFalse(BucketedDistance.MEDIUM.isFar());
            assertTrue(BucketedDistance.FAR.isFar());
            assertTrue(BucketedDistance.BOTHERSOME.isFar());
            assertEquals(BucketedDistance.FAR, BucketedDistance.fromBucketIndex(2));
        });

        test("InterestMatcher returns a sorted immutable intersection", () -> {
            InterestSet local = InterestSet.of(new Interest("zeta", 1L),
                    new Interest("alpha", 2L), new Interest("local", 3L));
            InterestSet observed = InterestSet.of(new Interest("alpha", 9L),
                    new Interest("zeta", 8L), new Interest("remote", 7L));
            Set<String> matches = new InterestMatcher().match(local, observed);
            assertEquals(new LinkedHashSet<String>(new ArrayList<String>(
                    Arrays.asList("alpha", "zeta"))), matches);
            assertEquals(Arrays.asList("alpha", "zeta"), new ArrayList<String>(matches));
            assertThrows(UnsupportedOperationException.class, () -> matches.add("no"));
            Beacon beacon = new Beacon(id("matcher"), 1L, BucketedDistance.NEAR, observed);
            assertEquals(matches, new InterestMatcher().match(local, beacon));
        });

        test("InterestMatcher empty cases are deterministic", () -> {
            InterestMatcher matcher = new InterestMatcher();
            InterestSet values = InterestSet.of(new Interest("one", 1L));
            assertTrue(matcher.match(InterestSet.empty(), values).isEmpty());
            assertTrue(matcher.match(values, InterestSet.empty()).isEmpty());
            assertTrue(matcher.match(values,
                    InterestSet.of(new Interest("two", 2L))).isEmpty());
        });
    }
}
