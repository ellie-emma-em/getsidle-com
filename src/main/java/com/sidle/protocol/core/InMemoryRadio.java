package com.sidle.protocol.core;

import com.sidle.protocol.extension.Radio;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Hardware-free, explicitly stateful Radio stub for tests and development. */
public final class InMemoryRadio implements Radio {
    private final Map<Identity, List<Cell>> receivedCells =
            new LinkedHashMap<Identity, List<Cell>>();
    private final List<Object> sentFrames = new ArrayList<Object>();
    private boolean available = true;
    private Object transmitCost;
    private Object receiveDelayMs;

    @Override
    public synchronized void onReceive(Object frame) {
        if (!(frame instanceof Cell)) {
            throw new IllegalArgumentException("InMemoryRadio receive payload must be a Cell");
        }
        Cell cell = (Cell) frame;
        List<Cell> cells = receivedCells.get(cell.identity());
        if (cells == null) {
            cells = new ArrayList<Cell>();
            receivedCells.put(cell.identity(), cells);
        }
        cells.add(cell);
    }

    @Override
    public synchronized void onSend(Object frame) {
        if (!(frame instanceof Cell) && !(frame instanceof Beacon) && !(frame instanceof Message)) {
            throw new IllegalArgumentException("Radio payload must be a Cell, Beacon, or Message");
        }
        sentFrames.add(frame);
    }

    @Override
    public synchronized Object onTransmit(Object frame) {
        return transmitCost;
    }

    @Override
    public synchronized Object onReceiveDelayMs(Object frame) {
        return receiveDelayMs;
    }

    @Override
    public synchronized boolean isAvailable() {
        return available;
    }

    public synchronized void setAvailable(boolean available) {
        this.available = available;
    }

    public synchronized void setTransmitCost(Object transmitCost) {
        this.transmitCost = transmitCost;
    }

    public synchronized void setReceiveDelayMs(Object receiveDelayMs) {
        this.receiveDelayMs = receiveDelayMs;
    }

    public synchronized List<Cell> cellsFor(Identity identity) {
        List<Cell> cells = receivedCells.get(identity);
        if (cells == null) {
            return Collections.emptyList();
        }
        return Collections.unmodifiableList(new ArrayList<Cell>(cells));
    }

    public synchronized Map<Identity, List<Cell>> receivedCells() {
        LinkedHashMap<Identity, List<Cell>> snapshot =
                new LinkedHashMap<Identity, List<Cell>>();
        for (Map.Entry<Identity, List<Cell>> entry : receivedCells.entrySet()) {
            snapshot.put(entry.getKey(), Collections.unmodifiableList(
                    new ArrayList<Cell>(entry.getValue())));
        }
        return Collections.unmodifiableMap(snapshot);
    }

    public synchronized List<Object> sentFrames() {
        return Collections.unmodifiableList(new ArrayList<Object>(sentFrames));
    }

    public synchronized void clear() {
        receivedCells.clear();
        sentFrames.clear();
    }
}
