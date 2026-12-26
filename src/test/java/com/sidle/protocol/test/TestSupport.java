package com.sidle.protocol.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FreshnessCalculator;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InMemoryRadio;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;

final class TestSupport {
    private TestSupport() {
    }

    static Identity id(String label) {
        return new Identity(label + "-own", label + "-peer");
    }

    static Cell origin(Identity identity, long observedAtMillis) {
        return new Cell(identity, observedAtMillis, BucketedDistance.NEAR);
    }

    static Fixture fixture() {
        return new Fixture();
    }

    static final class Fixture {
        final FakeTime time = new FakeTime(100_000L);
        final InMemoryRadio radio = new InMemoryRadio();
        final Identity local = id("local");
        SelfGating gate = new SelfGating(new SpeedDetector(15.0d));

        MeshGossipProtocol engine() {
            return new MeshGossipProtocol(local, radio, () -> Integer.valueOf(0),
                    new FreshnessCalculator(time), gate);
        }
    }
}
