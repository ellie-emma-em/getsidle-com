package com.sidle.protocol.core;

import com.sidle.protocol.extension.Motion;

/** Immutable motion-gating state machine. Every apply returns a new value. */
public final class SelfGating {
    public enum State {
        IDLE(false),
        MOVING(false),
        DRIVING(true);

        private final boolean driving;

        State(boolean driving) {
            this.driving = driving;
        }

        public boolean isDriving() {
            return driving;
        }
    }

    private final State state;
    private final SpeedDetector speedDetector;

    public SelfGating(SpeedDetector speedDetector) {
        this(SelfGating.State.IDLE, speedDetector);
    }

    private SelfGating(State state, SpeedDetector speedDetector) {
        if (state == null || speedDetector == null) {
            throw new NullPointerException("SelfGating fields must not be null");
        }
        this.state = state;
        this.speedDetector = speedDetector;
    }

    public static SelfGating initial(SpeedDetector speedDetector) {
        return new SelfGating(speedDetector);
    }

    public SelfGating apply(Motion motion) {
        return new SelfGating(speedDetector.detect(motion), speedDetector);
    }

    public SelfGating apply(Motion motion, double drivingThresholdMps) {
        SpeedDetector detector = new SpeedDetector(drivingThresholdMps);
        return new SelfGating(detector.detect(motion), detector);
    }

    public State state() {
        return state;
    }

    public boolean allowsMessaging() {
        return !state.isDriving();
    }

    public boolean allowsRelaying() {
        return !state.isDriving();
    }

    public boolean allowsInterestUpdates() {
        return !state.isDriving();
    }
}
