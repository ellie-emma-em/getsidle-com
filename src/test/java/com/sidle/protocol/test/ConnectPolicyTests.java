package com.sidle.protocol.test;

import com.sidle.protocol.core.ConnectPolicy;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

/** Connection-attempt scheduling: the policy that decides whether a peer can be tried now. */
final class ConnectPolicyTests {
    private static final long WINDOW = 60_000L;
    private static final long URGENT = 5_000L;
    private static final long T0 = 1_700_000_000_000L;

    private ConnectPolicyTests() {
    }

    static void register() {
        test("connect policy: an unseen peer may be attempted", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            assertTrue(policy.mayAttempt("AA:01", T0));
            assertEquals(0, policy.trackedPeers());
        });

        test("connect policy: a recorded attempt blocks the peer for the window", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            assertFalse(policy.mayAttempt("AA:01", T0));
            assertFalse(policy.mayAttempt("AA:01", T0 + WINDOW - 1L));
        });

        test("connect policy: the peer is eligible again when the window elapses", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            assertTrue(policy.mayAttempt("AA:01", T0 + WINDOW));
            assertTrue(policy.mayAttempt("AA:01", T0 + WINDOW + 5_000L));
        });

        test("connect policy: other peers are unaffected by one record", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            assertTrue(policy.mayAttempt("AA:02", T0));
        });

        test("connect policy: nextCandidate skips throttled peers in order", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            List<String> candidates = Arrays.asList("AA:01", "AA:02", "AA:03");
            policy.recordAttempt("AA:01", T0);
            assertEquals("AA:02", policy.nextCandidate(candidates, T0));
        });

        test("connect policy: nextCandidate reports nothing when every peer is throttled", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            List<String> candidates = Arrays.asList("AA:01", "AA:02");
            policy.recordAttempt("AA:01", T0);
            policy.recordAttempt("AA:02", T0);
            assertNull(policy.nextCandidate(candidates, T0));
        });

        // Regression: recording the attempt at discovery time and then re-checking the same
        // peer inside connectNext made every device ineligible, so no connection was ever made.
        test("connect policy: beginNext never returns the same peer twice inside the window", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            List<String> candidates = Collections.singletonList("AA:01");
            assertEquals("AA:01", policy.beginNext(candidates, T0));
            assertNull(policy.beginNext(candidates, T0));
            assertNull(policy.beginNext(candidates, T0 + WINDOW - 1L));
            assertEquals("AA:01", policy.beginNext(candidates, T0 + WINDOW));
        });

        test("connect policy: a scan burst of three peers yields three distinct attempts", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            List<String> candidates = Arrays.asList("AA:01", "AA:02", "AA:03");
            assertEquals("AA:01", policy.beginNext(candidates, T0));
            assertEquals("AA:02", policy.beginNext(candidates, T0));
            assertEquals("AA:03", policy.beginNext(candidates, T0));
            assertNull(policy.beginNext(candidates, T0));
            assertEquals(3, policy.trackedPeers());
        });

        test("connect policy: a clock that jumps backwards does not lock a peer out", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            assertTrue(policy.mayAttempt("AA:01", T0 - 30_000L));
        });

        test("connect policy: a zero window disables throttling", () -> {
            ConnectPolicy policy = new ConnectPolicy(0L);
            policy.recordAttempt("AA:01", T0);
            assertTrue(policy.mayAttempt("AA:01", T0));
        });

        test("connect policy: blank keys are never attempted and never recorded", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            assertFalse(policy.mayAttempt(null, T0));
            assertFalse(policy.mayAttempt("", T0));
            policy.recordAttempt(null, T0);
            policy.recordAttempt("", T0);
            assertEquals(0, policy.trackedPeers());
            assertNull(policy.nextCandidate(null, T0));
            assertNull(policy.nextCandidate(Collections.<String>emptyList(), T0));
        });

        test("connect policy: forget and clear release peers immediately", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            policy.recordAttempt("AA:02", T0);
            policy.forget("AA:01");
            assertTrue(policy.mayAttempt("AA:01", T0));
            assertFalse(policy.mayAttempt("AA:02", T0));
            policy.clear();
            assertTrue(policy.mayAttempt("AA:02", T0));
            assertEquals(0, policy.trackedPeers());
        });

        test("connect policy: retryAfterMillis is reported back", () -> {
            assertEquals(WINDOW, new ConnectPolicy(WINDOW).retryAfterMillis());
        });

        test("connect policy: the one-argument form has no shorter urgent window", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW);
            policy.recordAttempt("AA:01", T0);
            assertFalse(policy.mayAttempt("AA:01", T0 + 1L, true));
            assertEquals(WINDOW, policy.urgentRetryAfterMillis());
        });

        test("connect policy: an urgent attempt waits only the short window", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW, URGENT);
            policy.recordAttempt("AA:01", T0);
            assertFalse(policy.mayAttempt("AA:01", T0, true));
            assertFalse(policy.mayAttempt("AA:01", T0 + URGENT - 1L, true));
            assertTrue(policy.mayAttempt("AA:01", T0 + URGENT, true));
        });

        test("connect policy: urgency does not shorten the discovery window", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW, URGENT);
            policy.recordAttempt("AA:01", T0);
            // A discovery-driven attempt still waits the full window, so ordinary scanning does
            // not turn into a retry storm just because one peer is holding data for another.
            assertFalse(policy.mayAttempt("AA:01", T0 + URGENT, false));
            assertTrue(policy.mayAttempt("AA:01", T0 + WINDOW, false));
        });

        test("connect policy: an urgent window longer than the ordinary one is clamped", () -> {
            ConnectPolicy policy = new ConnectPolicy(WINDOW, WINDOW * 4L);
            assertEquals(WINDOW, policy.urgentRetryAfterMillis());
            policy.recordAttempt("AA:01", T0);
            assertFalse(policy.mayAttempt("AA:01", T0 + WINDOW - 1L, true));
            assertTrue(policy.mayAttempt("AA:01", T0 + WINDOW, true));
        });
    }
}
