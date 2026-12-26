package com.sidle.protocol.sim;

import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.Node;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The properties a mesh run has to keep, whoever is faulting it.
 *
 * <p>These are safety invariants, not a script: they hold for every seed, every fault schedule and
 * every tick count. A test that only asserted "the happy path delivered a frame" would pass while
 * the mesh quietly duplicated relays, walked a delivery log backwards in time, or left a dead
 * phone holding frames it cannot send.
 */
public final class MeshInvariants {
    private MeshInvariants() {
    }

    /** Returns human-readable violations; an empty list means the run was clean. */
    public static List<String> violations(Simulation simulation) {
        List<String> problems = new ArrayList<String>();
        for (String duplicate : simulation.network().duplicateDeliveries()) {
            problems.add("frame delivered twice: " + duplicate);
        }
        problems.addAll(timeTravel(simulation));
        for (SimulatedPhone phone : simulation.phones()) {
            problems.addAll(phoneProblems(phone));
        }
        return problems;
    }

    private static List<String> timeTravel(Simulation simulation) {
        List<String> problems = new ArrayList<String>();
        long previous = 0L;
        for (String entry : simulation.network().log()) {
            int space = entry.indexOf(' ');
            if (!entry.startsWith("t=") || space < 0) {
                continue;
            }
            long at = Long.parseLong(entry.substring(2, space));
            if (at < previous) {
                problems.add("delivery log went backwards: " + previous + " then " + at);
            }
            previous = at;
        }
        return problems;
    }

    private static List<String> phoneProblems(SimulatedPhone phone) {
        List<String> problems = new ArrayList<String>();
        MeshGossipProtocol protocol = phone.protocol();
        if (protocol.nextRelayNonce() <= 0L) {
            problems.add(phone.label() + " has a non-positive relay nonce");
        }
        for (Map.Entry<Identity, Node> entry : protocol.nodes().entrySet()) {
            if (!entry.getKey().equals(entry.getValue().identity())) {
                problems.add(phone.label() + " stored a peer under the wrong identity");
            }
        }
        if (!phone.radio().isAvailable() && !protocol.outgoingFrames().isEmpty()) {
            problems.add(phone.label() + " queued relays with its radio off");
        }
        return problems;
    }
}
