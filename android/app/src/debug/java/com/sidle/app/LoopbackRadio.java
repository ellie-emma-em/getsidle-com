package com.sidle.app;

import com.sidle.protocol.core.Cell;
import java.util.ArrayList;
import java.util.List;

/**
 * A radio that never touches Bluetooth.
 *
 * <p>It exists so the two-phone rules can be exercised on one phone: two controllers, two
 * identities, two stores, and frames handed from one to the other. Everything the controller asks
 * of a radio is answered honestly here — it starts, it is available, and relays it is given are
 * held until the next cycle takes them, exactly as {@link BleMesh} holds them. What is missing is
 * the only part that needs hardware: the distance between two radios.
 */
final class LoopbackRadio implements MeshRadio {

    private final List<Cell> relays = new ArrayList<Cell>();
    private boolean running;

    @Override
    public boolean start(byte[] identityHash) {
        running = true;
        return true;
    }

    @Override
    public void stop() {
        running = false;
    }

    @Override
    public void requestSync() {
        // Nothing to wake: the self-test pumps both phones by hand.
    }

    @Override
    public int relayQueueSize() {
        synchronized (relays) {
            return relays.size();
        }
    }

    @Override
    public List<Cell> takeRelays(int maximum) {
        synchronized (relays) {
            int count = Math.min(Math.max(maximum, 0), relays.size());
            List<Cell> taken = new ArrayList<Cell>(relays.subList(0, count));
            relays.subList(0, count).clear();
            return taken;
        }
    }

    @Override
    public void requeueRelays(List<Cell> cells) {
        if (cells == null || cells.isEmpty()) {
            return;
        }
        synchronized (relays) {
            relays.addAll(cells);
        }
    }

    @Override
    public void onReceive(Object frame) {
        // Inbound frames reach the controller directly in this harness.
    }

    @Override
    public void onSend(Object frame) {
        if (frame instanceof Cell) {
            synchronized (relays) {
                relays.add((Cell) frame);
            }
        }
    }

    @Override
    public Object onTransmit(Object frame) {
        return Integer.valueOf(1);
    }

    @Override
    public Object onReceiveDelayMs(Object frame) {
        return null;
    }

    @Override
    public boolean isAvailable() {
        return running;
    }
}
