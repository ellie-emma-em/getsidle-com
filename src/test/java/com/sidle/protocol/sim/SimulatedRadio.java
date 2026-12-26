package com.sidle.protocol.sim;

import com.sidle.protocol.core.Beacon;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.FrameCodec;
import com.sidle.protocol.core.Message;
import com.sidle.protocol.extension.Radio;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;

/**
 * Stand-in for a Bluetooth adapter: frames leave only through the simulated network and arrive
 * only when the network is ticked.
 *
 * <p>With {@code fragmentChars} above zero the radio behaves like a link with a small MTU: it
 * encodes the Cell to its canonical wire string, cuts it into fixed-size pieces and releases the
 * reassembled frame only once every piece has arrived. A lost piece therefore loses the whole
 * frame — never a half-parsed Cell, which is the failure a byte-level simulator exists to catch.
 */
public final class SimulatedRadio implements Radio, FrameSink {
    private static final FrameCodec CODEC = new FrameCodec();

    private final String nodeId;
    private final SimulatedNetwork network;
    private final int fragmentChars;
    private final Map<String, TreeMap<Integer, String>> partial =
            new LinkedHashMap<String, TreeMap<Integer, String>>();
    private final ArrayDeque<Object> outbox = new ArrayDeque<Object>();

    private FrameSink inbound;
    private boolean available = true;
    private int abandonedPartials;
    private long lastDelayMillis;

    public SimulatedRadio(String nodeId, SimulatedNetwork network) {
        this(nodeId, network, 0);
    }

    public SimulatedRadio(String nodeId, SimulatedNetwork network, int fragmentChars) {
        if (nodeId == null || network == null) {
            throw new NullPointerException("Radio node and network must not be null");
        }
        if (fragmentChars < 0) {
            throw new IllegalArgumentException("Fragment size must be non-negative");
        }
        this.nodeId = nodeId;
        this.network = network;
        this.fragmentChars = fragmentChars;
        this.lastDelayMillis = network.defaultDelayMillis();
    }

    /** Wires the inbound half of the seam, normally the transport's receive hook. */
    public void attach(FrameSink inbound) {
        if (inbound == null) {
            throw new NullPointerException("Inbound sink must not be null");
        }
        this.inbound = inbound;
    }

    /**
     * Inbound half of the Radio contract, for a frame appearing from the air. The network path
     * uses {@link #deliver} instead, because it also carries the sender.
     */
    @Override
    public void onReceive(Object frame) {
        requirePayload(frame);
        deliverInbound(nodeId, frame);
    }

    @Override
    public void onSend(Object frame) {
        requirePayload(frame);
        if (!available) {
            return;
        }
        if (fragmentChars > 0 && frame instanceof Cell) {
            String wire = CODEC.encodeToString((Cell) frame);
            int total = (wire.length() + fragmentChars - 1) / fragmentChars;
            for (int index = 0; index < total; index++) {
                int from = index * fragmentChars;
                int to = Math.min(wire.length(), from + fragmentChars);
                outbox.add(new Chunk(index, total, wire.substring(from, to)));
            }
            return;
        }
        network.send(nodeId, frame);
    }

    /**
     * Releases at most one queued fragment per tick, the way a link sends one packet per
     * connection event. Whole frames bypass the queue; only fragmentation is paced.
     */
    public void tick() {
        Object next = outbox.poll();
        if (next != null) {
            network.send(nodeId, next);
        }
    }

    /** Fragments still waiting for their turn on the link. */
    public int queuedFragments() {
        return outbox.size();
    }

    @Override
    public Object onTransmit(Object frame) {
        requirePayload(frame);
        return null;
    }

    @Override
    public Object onReceiveDelayMs(Object frame) {
        requirePayload(frame);
        return Long.valueOf(lastDelayMillis);
    }

    @Override
    public boolean isAvailable() {
        return available;
    }

    public void setAvailable(boolean available) {
        this.available = available;
    }

    /** Network callback: reassembles fragmented frames before handing them to the transport. */
    @Override
    public void deliver(String fromNode, Object payload) {
        lastDelayMillis = network.defaultDelayMillis();
        if (!(payload instanceof Chunk)) {
            deliverInbound(fromNode, payload);
            return;
        }
        Chunk chunk = (Chunk) payload;
        TreeMap<Integer, String> pieces = partial.get(fromNode);
        if (chunk.index == 0 || pieces == null) {
            if (pieces != null) {
                abandonedPartials++;
            }
            pieces = new TreeMap<Integer, String>();
            partial.put(fromNode, pieces);
        }
        pieces.put(Integer.valueOf(chunk.index), chunk.text);
        if (pieces.size() != chunk.total) {
            return;
        }
        StringBuilder wire = new StringBuilder();
        for (String piece : pieces.values()) {
            wire.append(piece);
        }
        partial.remove(fromNode);
        deliverInbound(fromNode, CODEC.decode(wire.toString()));
    }

    public int abandonedPartials() {
        return abandonedPartials;
    }

    private void deliverInbound(String fromNode, Object frame) {
        if (inbound != null) {
            inbound.deliver(fromNode, frame);
        }
    }

    private static void requirePayload(Object frame) {
        if (!(frame instanceof Cell) && !(frame instanceof Beacon) && !(frame instanceof Message)) {
            throw new IllegalArgumentException("Radio payload must be a Cell, Beacon, or Message");
        }
    }

    /** One MTU-sized piece of an encoded Cell. */
    private static final class Chunk {
        private final int index;
        private final int total;
        private final String text;

        private Chunk(int index, int total, String text) {
            this.index = index;
            this.total = total;
            this.text = text;
        }
    }
}
