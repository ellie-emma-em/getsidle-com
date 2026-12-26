package com.sidle.app;

import com.sidle.protocol.core.Cell;
import com.sidle.protocol.extension.Radio;
import java.util.List;

/**
 * What {@link MeshController} needs from a radio, and nothing else.
 *
 * <p>The mesh controller used to build a {@link BleMesh} itself, which made the app layer
 * untestable without a phone: every rule it enforces — a name published only once per peer, a body
 * held until a key arrives, a photo that leaves only after a yes — sat behind a constructor that
 * opened Bluetooth. This interface is the seam: production injects {@code BleMesh}, a test injects
 * a loopback that hands frames from one controller to another in the same process.
 *
 * <p>It extends the core {@code Radio} contract rather than replacing it: the gossip engine and the
 * transport adapter are wired against {@code Radio}, and a radio that could not carry a decoded
 * frame would not be one. What it adds is the phone's side of the same object — being started with
 * an identity, being told there is something worth sending, and reporting how much relay traffic it
 * is holding — which is the whole of what the controller actually calls.
 */
public interface MeshRadio extends Radio {

    /** Starts advertising and scanning for this identity's hash. False means the reason is on record. */
    boolean start(byte[] identityHash);

    void stop();

    /** Pushes an already-subscribed peer, so a send does not wait for the next scan cycle. */
    void requestSync();

    /** Frames queued for relaying on somebody else's behalf, which the status line reports. */
    int relayQueueSize();

    /** Takes up to {@code maximum} relays to carry, in order, leaving the rest queued. */
    List<Cell> takeRelays(int maximum);

    /** Puts relays back after a radio cycle that could not send them. */
    void requeueRelays(List<Cell> cells);
}
