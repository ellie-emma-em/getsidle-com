package com.sidle.protocol.extension;

/**
 * Transport seam. Payloads are decoded core objects, never device-specific frames.
 * Implementations may be stateful adapters; protocol rules remain independent of them.
 */
public interface Radio {
    /** Receives a decoded Cell. */
    void onReceive(Object frame);

    /** Sends a decoded Cell. Called by the transport, never by the gossip engine. */
    void onSend(Object frame);

    /** Returns whether the radio can currently transmit. */
    boolean isAvailable();
}
