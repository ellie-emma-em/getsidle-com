package com.sidle.protocol.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FrameCodec;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.sim.MeshInvariants;
import com.sidle.protocol.sim.SeededFaults;
import com.sidle.protocol.sim.SimulatedPhone;
import com.sidle.protocol.sim.Simulation;
import java.util.ArrayList;
import java.util.List;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

/**
 * Deterministic simulation tests for the mesh: real engine, real transport, faked radio.
 *
 * <p>Every test here runs in virtual time. Nothing sleeps, nothing waits on a device, and every
 * run is decided by its seed, so a failure reproduces from the seed alone rather than from a lucky
 * re-run. What the phone does with a frame is production code; only the hardware is simulated.
 */
final class SimulationMeshTests {
    private SimulationMeshTests() {
    }

    static void register() {
        test("A sighting reaches a second phone within a few ticks", () -> {
            Simulation sim = new Simulation(11L);
            sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");

            sim.phone("a").observe(ghost);
            runTicks(sim, 4);

            assertTrue(b.knows(ghost), "the relay reached the second phone");
            assertEquals(Integer.valueOf(1), Integer.valueOf(b.peerCount()),
                    "only the sighting was admitted, nothing invented");
            assertFalse(b.freshnessOf(ghost).isStale(), "the relayed sighting is fresh");
            assertClean(sim, "two-phone relay");
        });

        test("A relay carries a sighting to a phone that cannot hear the origin", () -> {
            Simulation sim = new Simulation(12L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            SimulatedPhone c = sim.addPhone("c");
            sim.setInRange("a", "c", false);
            Identity ghost = subject("ghost");

            a.observe(ghost);
            runTicks(sim, 8);

            assertTrue(b.knows(ghost), "the middle phone heard the sighting");
            assertTrue(c.knows(ghost), "the second hop carried it past the gap");
            assertFalse(sim.network().isInRange("a", "c"), "the gap never existed for the sim");
            assertClean(sim, "two-hop relay");
        });

        test("Relaying stops once every phone has heard the sighting", () -> {
            Simulation sim = new Simulation(13L);
            sim.addPhone("a");
            sim.addPhone("b");
            sim.addPhone("c");
            sim.addPhone("d");
            sim.phone("a").observe(subject("ghost"));
            runTicks(sim, 25);

            int settled = sim.network().log().size();
            runTicks(sim, 25);
            assertEquals(Integer.valueOf(settled), Integer.valueOf(sim.network().log().size()),
                    "no frames flow once the mesh has converged: no relay storm");
            assertClean(sim, "quiet mesh");
        });

        test("A relayed frame delivered twice is admitted once", () -> {
            Simulation sim = new Simulation(14L);
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");
            Identity sender = subject("sender");
            Cell relayed = new Cell(ghost, 0L, BucketedDistance.NEAR).relayedBy(sender, 7L);

            b.receive(relayed);
            int outgoing = b.protocol().outgoingFrames().size();
            long nonce = b.protocol().nextRelayNonce();
            b.receive(relayed);

            assertEquals(Integer.valueOf(outgoing), Integer.valueOf(b.protocol().outgoingFrames().size()),
                    "a duplicate adds no second relay");
            assertEquals(Long.valueOf(nonce), Long.valueOf(b.protocol().nextRelayNonce()),
                    "a duplicate burns no relay nonce");
        });

        test("A stale sighting is stored but never relayed", () -> {
            Simulation sim = new Simulation(15L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");

            runTicks(sim, 31);
            a.observe(ghost, 0L);
            runTicks(sim, 6);

            assertTrue(a.knows(ghost), "the sighting is still recorded locally");
            assertFalse(b.knows(ghost), "a 31 s old sighting is stale and is not relayed");
            assertClean(sim, "stale sighting");
        });

        test("A phone at medium distance admits nothing from that peer", () -> {
            Simulation sim = new Simulation(16L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");

            a.setDistanceBucket(Integer.valueOf(1));
            a.observe(ghost);
            runTicks(sim, 6);

            assertEquals(Integer.valueOf(0), Integer.valueOf(a.peerCount()),
                    "the geolocation gate admits near peers only");
            assertFalse(b.knows(ghost), "nothing was relayed either");
        });

        test("A partition hides the mesh and healing restores it", () -> {
            Simulation sim = new Simulation(17L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity hidden = subject("hidden");
            Identity afterHeal = subject("after-heal");

            sim.setInRange("a", "b", false);
            a.observe(hidden);
            runTicks(sim, 6);
            assertFalse(b.knows(hidden), "a partition hides the sighting");

            sim.healAll();
            a.observe(afterHeal);
            runTicks(sim, 8);
            assertTrue(b.knows(afterHeal), "healing restores the mesh");
            assertClean(sim, "partition and heal");
        });

        test("A phone with its radio off neither sends nor receives", () -> {
            Simulation sim = new Simulation(18L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity hidden = subject("hidden");
            Identity afterPowerOn = subject("after-power-on");

            sim.radioDown("a");
            a.observe(hidden);
            runTicks(sim, 6);
            assertEquals(Integer.valueOf(0), Integer.valueOf(sim.network().deliveredTo("b")),
                    "a silent radio puts nothing on the air");
            assertFalse(b.knows(hidden), "and the far phone learns nothing");

            sim.radioUp("a");
            assertEquals(Integer.valueOf(0), Integer.valueOf(a.protocol().outgoingFrames().size()),
                    "the engine never queued relays it could not send");

            a.observe(afterPowerOn);
            runTicks(sim, 8);
            assertTrue(b.knows(afterPowerOn), "the mesh resumes when the radio comes back");
            assertClean(sim, "radio outage");
        });

        test("Link delay is measured in whole ticks, not wall clock", () -> {
            Simulation sim = new Simulation(19L);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");

            sim.delay("a", "b", 5);
            a.observe(ghost);
            runTicks(sim, 3);
            assertFalse(b.knows(ghost), "still in flight after three ticks");

            runTicks(sim, 9);
            assertTrue(b.knows(ghost), "arrives once the five-tick delay has passed");
        });

        test("The same seed replays the same trace, a different seed does not", () -> {
            assertEquals(replayTrace(7L, 150), replayTrace(7L, 150),
                    "same seed, same faults, same frames: the run is reproducible");
            assertFalse(replayTrace(7L, 150).equals(replayTrace(8L, 150)),
                    "a different seed explores a different fault schedule");
        });

        test("Six hundred ticks of seeded faults keep every invariant", () -> {
            Simulation sim = new Simulation(23L);
            for (String label : new String[]{"a", "b", "c", "d", "e"}) {
                sim.addPhone(label);
            }
            SeededFaults faults = new SeededFaults(23L);
            for (int tick = 1; tick <= 600; tick++) {
                if (tick % 6 == 0) {
                    everybodyObservesEverybody(sim);
                }
                faults.applyTo(tick, sim);
                sim.tick();
            }
            assertFalse(sim.faultLog().isEmpty(), "the run really was faulted");
            assertClean(sim, "600 faulted ticks");

            List<SimulatedPhone> phones = sim.phones();
            for (SimulatedPhone phone : phones) {
                sim.radioUp(phone.label());
            }
            sim.healAll();
            for (int round = 0; round < 3; round++) {
                everybodyObservesEverybody(sim);
                runTicks(sim, 6);
            }
            for (SimulatedPhone phone : phones) {
                for (SimulatedPhone other : phones) {
                    if (phone != other) {
                        assertTrue(phone.knows(other.identity()),
                                phone.label() + " recovered knowledge of " + other.label());
                    }
                }
            }
        });

        test("A cell split into MTU-sized fragments reassembles intact", () -> {
            Simulation sim = new Simulation(24L, 40);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");
            String wire = new FrameCodec().encodeToString(new Cell(ghost, 0L, BucketedDistance.NEAR));
            assertTrue(wire.length() > 120, "the wire value needs several fragments: " + wire.length());

            a.observe(ghost);
            runTicks(sim, 20);

            assertTrue(b.knows(ghost), "the reassembled frame reached the far phone");
            assertEquals(Integer.valueOf(0), Integer.valueOf(sim.network().duplicateDeliveries().size()),
                    "each fragment was delivered once");
            assertClean(sim, "fragmented run");
        });

        test("A frame missing one fragment is dropped whole, never half-parsed", () -> {
            Simulation sim = new Simulation(25L, 40);
            SimulatedPhone a = sim.addPhone("a");
            SimulatedPhone b = sim.addPhone("b");
            Identity ghost = subject("ghost");

            a.observe(ghost);
            sim.tick();
            assertTrue(a.radio().queuedFragments() > 0, "the frame is still going out in pieces");

            sim.dropRate("a", "b", 1.0d);
            runTicks(sim, 20);

            assertFalse(b.knows(ghost), "a frame missing any fragment is dropped whole");
            assertEquals(Integer.valueOf(0), Integer.valueOf(b.peerCount()),
                    "no half-parsed cell ever reached the engine");
            assertClean(sim, "lossy fragmented run");
        });

        test("180 ticks is exactly three minutes, and range flips at that boundary", () -> {
            Simulation sim = new Simulation(26L);
            SimulatedPhone a = sim.addPhone("a");
            Identity ghost = subject("ghost");

            a.observe(ghost);
            runTicks(sim, 179);
            assertEquals(Long.valueOf(179_000L), Long.valueOf(sim.clock().nowMillis()),
                    "179 ticks is 179 simulated seconds");
            assertTrue(a.isReachable(ghost), "179 s of silence is still in range");

            sim.tick();
            assertEquals(Long.valueOf(180_000L), Long.valueOf(sim.clock().nowMillis()),
                    "180 ticks is three minutes exactly");
            assertFalse(a.isReachable(ghost), "180 s of silence is out of range");
            assertTrue(a.rangeWatch().members().contains(ghost),
                    "the member stays known; only reachability changes");
        });

        test("Eight phones and three thousand ticks run in seconds", () -> {
            Simulation sim = new Simulation(27L);
            for (String label : new String[]{"a", "b", "c", "d", "e", "f", "g", "h"}) {
                sim.addPhone(label);
            }
            SeededFaults faults = new SeededFaults(27L);

            long startedNanos = System.nanoTime();
            for (int tick = 1; tick <= 3000; tick++) {
                if (tick % 5 == 0) {
                    everybodyObservesEverybody(sim);
                }
                faults.applyTo(tick, sim);
                sim.tick();
            }
            long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L;

            assertEquals(Long.valueOf(3_000_000L), Long.valueOf(sim.clock().nowMillis()),
                    "three thousand ticks is fifty simulated minutes");
            assertTrue(elapsedMillis < 20_000L,
                    "fifty simulated minutes took " + elapsedMillis + " ms of real time");
            assertClean(sim, "fast-forward run");
        });
    }

    private static void runTicks(Simulation sim, int ticks) {
        for (int i = 0; i < ticks; i++) {
            sim.tick();
        }
    }

    private static void everybodyObservesEverybody(Simulation sim) {
        List<SimulatedPhone> phones = sim.phones();
        for (SimulatedPhone phone : phones) {
            for (SimulatedPhone other : phones) {
                if (phone != other) {
                    phone.observe(other.identity());
                }
            }
        }
    }

    /**
     * Runs one seeded scenario: four phones, a newcomer every six ticks so the mesh keeps having
     * something to relay, and fault injection on every tick. Returns everything observable about
     * the run, so two runs can be compared as a whole rather than by their last line only.
     */
    private static List<String> replayTrace(long seed, int ticks) {
        Simulation sim = new Simulation(seed);
        for (String label : new String[]{"a", "b", "c", "d"}) {
            sim.addPhone(label);
        }
        SeededFaults faults = new SeededFaults(seed);
        for (int tick = 1; tick <= ticks; tick++) {
            if (tick % 6 == 0) {
                Identity newcomer = subject("newcomer-" + tick);
                for (SimulatedPhone phone : sim.phones()) {
                    phone.observe(newcomer);
                }
            }
            faults.applyTo(tick, sim);
            sim.tick();
        }
        List<String> trace = new ArrayList<String>(sim.network().log());
        trace.addAll(sim.faultLog());
        for (SimulatedPhone phone : sim.phones()) {
            trace.add(phone.label() + " knows " + phone.peerCount());
        }
        return trace;
    }

    private static void assertClean(Simulation sim, String context) {
        List<String> violations = MeshInvariants.violations(sim);
        assertEquals(Integer.valueOf(0), Integer.valueOf(violations.size()), context + ": " + violations);
    }

    private static Identity subject(String label) {
        return Identity.of(label + "-own", label + "-peer");
    }
}
