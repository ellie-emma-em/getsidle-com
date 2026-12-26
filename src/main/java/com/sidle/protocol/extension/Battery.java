package com.sidle.protocol.extension;

/** Battery telemetry seam. */
public interface Battery {
    /** Returns charge in the inclusive range 0.0–1.0, or null when unknown. */
    Double levelFraction();

    /** Returns estimated minutes to empty, or null when unknown. */
    Integer timeToEmptyMinutes();
}
