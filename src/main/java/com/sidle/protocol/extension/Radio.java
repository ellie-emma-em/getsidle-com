package com.sidle.protocol.extension;

/**
 * Transport seam. Payloads are decoded core objects, never device-specific frames.
 * Implementations may be stateful adapters; protocol rules remain independent of them.
 */
public interface Radio {
    /** Receives a decoded Cell, Beacon, or Message. */
    void onReceive(Object frame);

    /** Sends a decoded core object. Called by the transport, never by the gossip engine. */
    void onSend(Object frame);

    /** Returns a transport-defined transmission cost, or null when not measured. */
    Object onTransmit(Object frame);

    /** Returns a receive delay in milliseconds, or null when unsupported. */
    Object onReceiveDelayMs(Object frame);

    /** Returns whether the radio can currently transmit. */
    boolean isAvailable();
}
