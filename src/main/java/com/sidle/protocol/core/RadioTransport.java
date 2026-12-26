package com.sidle.protocol.core;

import com.sidle.protocol.extension.Radio;
import java.util.List;

/**
 * Stateful adapter around the immutable engine and an injected Radio contract. This is the
 * only core class allowed to call the radio's send method, and only while flushing relays.
 */
public abstract class RadioTransport implements Radio {
    private final Radio radio;
    private MeshGossipProtocol protocol;

    protected RadioTransport(Radio radio, MeshGossipProtocol initialProtocol) {
        if (radio == null || initialProtocol == null) {
            throw new NullPointerException("RadioTransport dependencies must not be null");
        }
        this.radio = radio;
        this.protocol = initialProtocol;
    }

    /** Receives a decoded Cell and atomically replaces the immutable protocol snapshot. */
    @Override
    public final void onReceive(Object frame) {
        if (!(frame instanceof Cell)) {
            throw new IllegalArgumentException("Gossip input must be a decoded Cell");
        }
        protocol = protocol.receive((Cell) frame);
    }

    /** Receives interests alongside a Cell without changing the void Radio callback shape. */
    public final void onReceive(Cell cell, InterestSet interests) {
        protocol = protocol.receive(cell, interests);
    }

    @Override
    public final void onSend(Object frame) {
        requireDecodedPayload(frame);
        radio.onSend(frame);
    }

    /** Sends each pending Cell through the injected radio and acknowledges the queue. */
    public final int flushOutgoingFrames() {
        List<Cell> frames = protocol.outgoingFrames();
        if (frames.isEmpty() || !radio.isAvailable()) {
            return 0;
        }
        for (Cell frame : frames) {
            radio.onSend(frame);
        }
        protocol = protocol.clearOutgoingFrames();
        return frames.size();
    }

    @Override
    public final Object onTransmit(Object frame) {
        return radio.onTransmit(frame);
    }

    @Override
    public final Object onReceiveDelayMs(Object frame) {
        return radio.onReceiveDelayMs(frame);
    }

    @Override
    public final boolean isAvailable() {
        return radio.isAvailable();
    }

    public final MeshGossipProtocol protocol() {
        return protocol;
    }

    private static void requireDecodedPayload(Object frame) {
        if (!(frame instanceof Cell) && !(frame instanceof Beacon) && !(frame instanceof Message)) {
            throw new IllegalArgumentException("Radio payload must be a Cell, Beacon, or Message");
        }
    }
}
