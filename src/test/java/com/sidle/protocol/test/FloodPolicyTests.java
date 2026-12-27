package com.sidle.protocol.test;

import com.sidle.protocol.core.FloodPolicy;

/**
 * The forwarding rule: dedupe by id, three forwards, an age bound, and a delay that keeps a
 * crowd from transmitting in the same instant.
 */
public final class FloodPolicyTests {
    private static final long T0 = 1_700_000_000_000L;

    private FloodPolicyTests() {
    }

    public static void register() {
        threeForwards();
        nothingIsForwardedTwice();
        oldLinesAreDropped();
        jitterIsTheSameEveryTime();
        extremeClockValuesCannotOverflowIntoValidity();
        terminalTrafficIsReadableButNeverForwarded();
    }

    private static void threeForwards() {
        Harness.test("a message travels three forwards and then stops", new Harness.CheckedRunnable() {
            public void run() {
                int ttl = FloodPolicy.MAX_HOPS;
                int forwards = 0;
                while (FloodPolicy.shouldForward(false, ttl, T0, T0 + 1000L)) {
                    forwards++;
                    ttl = FloodPolicy.nextTtl(ttl);
                }
                Harness.assertEquals(FloodPolicy.MAX_HOPS, forwards);
                Harness.assertEquals(0, ttl);
                Harness.assertEquals(0, FloodPolicy.nextTtl(0));
            }
        });
    }

    private static void nothingIsForwardedTwice() {
        Harness.test("a message already seen is not passed on again", new Harness.CheckedRunnable() {
            public void run() {
                Harness.assertFalse(FloodPolicy.shouldForward(true, FloodPolicy.MAX_HOPS, T0, T0));
                Harness.assertTrue(FloodPolicy.shouldForward(false, FloodPolicy.MAX_HOPS, T0, T0));
            }
        });
    }

    private static void oldLinesAreDropped() {
        Harness.test("a message past its lifetime is dropped even with forwards left",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertTrue(FloodPolicy.withinLifetime(T0,
                                T0 + FloodPolicy.MAX_AGE_MILLIS));
                        Harness.assertFalse(FloodPolicy.withinLifetime(T0,
                                T0 + FloodPolicy.MAX_AGE_MILLIS + 1L));
                        Harness.assertFalse(FloodPolicy.shouldForward(false, FloodPolicy.MAX_HOPS, T0,
                                T0 + FloodPolicy.MAX_AGE_MILLIS + 1L));
                        Harness.assertFalse(FloodPolicy.withinLifetime(0L, T0));
                    }
                });
    }

    private static void extremeClockValuesCannotOverflowIntoValidity() {
        Harness.test("extreme timestamps and future clocks fail without subtraction overflow",
                () -> {
                    Harness.assertFalse(FloodPolicy.withinLifetime(Long.MAX_VALUE - 10L,
                            Long.MAX_VALUE, 0L));
                    Harness.assertFalse(FloodPolicy.withinLifetime(0L, Long.MAX_VALUE,
                            Long.MAX_VALUE));
                    Harness.assertTrue(FloodPolicy.withinLifetime(1L,
                            1L + FloodPolicy.MAX_AGE_MILLIS, 1L));
                    Harness.assertTrue(FloodPolicy.withinLifetime(
                            FloodPolicy.MAX_FUTURE_SKEW_MILLIS,
                            FloodPolicy.MAX_FUTURE_SKEW_MILLIS + FloodPolicy.MAX_AGE_MILLIS, 0L));
                    Harness.assertFalse(FloodPolicy.withinLifetime(
                            FloodPolicy.MAX_FUTURE_SKEW_MILLIS + 1L,
                            FloodPolicy.MAX_FUTURE_SKEW_MILLIS + 1L + FloodPolicy.MAX_AGE_MILLIS,
                            0L));
                    Harness.assertFalse(FloodPolicy.withinLifetime(-1L, 10L, 0L));
                    Harness.assertFalse(FloodPolicy.withinLifetime(0L, -1L, 0L));
                });
    }

    private static void terminalTrafficIsReadableButNeverForwarded() {
        Harness.test("TTL zero remains locally readable but has no forwarding path", () -> {
            Harness.assertTrue(FloodPolicy.withinLifetime(T0,
                    T0 + FloodPolicy.MAX_AGE_MILLIS, T0));
            Harness.assertFalse(FloodPolicy.shouldForward(false, 0, T0, T0));
            Harness.assertFalse(FloodPolicy.shouldForward(false, -1, T0, T0));
        });
    }

    private static void jitterIsTheSameEveryTime() {
        Harness.test("the rebroadcast delay comes from the message id, so every phone agrees",
                new Harness.CheckedRunnable() {
                    public void run() {
                        String id = "0123456789abcdef0123456789abcdef";
                        long first = FloodPolicy.jitterMillis(id);
                        Harness.assertEquals(first, FloodPolicy.jitterMillis(id));
                        Harness.assertTrue(first >= 0L);
                        Harness.assertTrue(first < FloodPolicy.MAX_JITTER_MILLIS);
                        Harness.assertEquals(0L, FloodPolicy.jitterMillis(null));
                    }
                });
    }
}
