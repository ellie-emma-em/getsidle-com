package com.sidle.protocol.extension;

/** Motion sensor seam. Speed thresholds are owned by core SpeedDetector. */
public interface Motion {
    /** Returns speed in metres per second, or null when unavailable. */
    Double speedMps();

    /** Device hint only; core self-gating deliberately computes its own decision. */
    boolean isDriving();
}
