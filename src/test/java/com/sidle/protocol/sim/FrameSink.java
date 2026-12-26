package com.sidle.protocol.sim;

/** Inbound hook the simulated network calls when a frame has arrived. */
public interface FrameSink {
    /** Delivers a payload that came from {@code fromNode}. */
    void deliver(String fromNode, Object payload);
}
