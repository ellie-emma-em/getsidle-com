package com.sidle.protocol.core;

import com.sidle.protocol.extension.Geolocation;
import com.sidle.protocol.extension.Radio;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Immutable mesh-gossip state and deterministic transition function. Radio is used only for
 * availability; actual transmission belongs to RadioTransport. Each receive returns a new state.
 */
public final class MeshGossipProtocol {
    private final Identity relayIdentity;
    private final Radio radio;
    private final Geolocation geolocation;
    private final FreshnessCalculator freshnessCalculator;
    private final SelfGating selfGating;
    private final Map<Identity, Node> nodes;
    private final Set<SeenFrame> seenFrames;
    private final long nextRelayNonce;
    private final List<Cell> outgoingFrames;

    public MeshGossipProtocol(Identity relayIdentity, Radio radio, Geolocation geolocation,
                              FreshnessCalculator freshnessCalculator, SelfGating selfGating) {
        this(relayIdentity, radio, geolocation, freshnessCalculator, selfGating,
                Collections.<Identity, Node>emptyMap(), Collections.<SeenFrame>emptySet(),
                1L, Collections.<Cell>emptyList());
    }

    private MeshGossipProtocol(Identity relayIdentity, Radio radio, Geolocation geolocation,
                               FreshnessCalculator freshnessCalculator, SelfGating selfGating,
                               Map<Identity, Node> nodes, Set<SeenFrame> seenFrames,
                               long nextRelayNonce, List<Cell> outgoingFrames) {
        if (relayIdentity == null || radio == null || geolocation == null
                || freshnessCalculator == null || selfGating == null) {
            throw new NullPointerException("Engine dependencies must not be null");
        }
        if (nextRelayNonce <= 0L) {
            throw new IllegalArgumentException("Next relay nonce must be positive");
        }
        this.relayIdentity = relayIdentity;
        this.radio = radio;
        this.geolocation = geolocation;
        this.freshnessCalculator = freshnessCalculator;
        this.selfGating = selfGating;
        this.nodes = immutableNodes(nodes);
        this.seenFrames = Collections.unmodifiableSet(new LinkedHashSet<SeenFrame>(seenFrames));
        this.nextRelayNonce = nextRelayNonce;
        this.outgoingFrames = Collections.unmodifiableList(new ArrayList<Cell>(outgoingFrames));
    }

    /** Processes a direct observation without changing any known interest snapshot. */
    public MeshGossipProtocol receive(Cell cell) {
        return receive(cell, null);
    }

    /**
     * Processes a Cell and optional observed interests. A driving node may still update local
     * discovery/freshness, but it never relays or changes interests.
     */
    public MeshGossipProtocol receive(Cell cell, InterestSet observedInterests) {
        if (cell == null) {
            throw new NullPointerException("cell");
        }
        if (!isWithinLocalRange()) {
            return this;
        }

        SeenFrame incomingTag = null;
        if (cell.isRelayed()) {
            incomingTag = new SeenFrame(cell.relaySender(), cell.relayNonce());
            if (seenFrames.contains(incomingTag)) {
                return this;
            }
        }

        boolean known = nodes.containsKey(cell.identity());
        Node previous = known ? nodes.get(cell.identity()) : null;
        InterestSet interests;
        if (!selfGating.allowsInterestUpdates()) {
            interests = previous == null ? InterestSet.empty() : previous.interests();
        } else if (observedInterests != null) {
            interests = observedInterests;
        } else {
            interests = previous == null ? InterestSet.empty() : previous.interests();
        }

        Freshness freshness = freshnessCalculator.calculate(cell.observedAtMillis());
        LinkedHashMap<Identity, Node> nextNodes = new LinkedHashMap<Identity, Node>(nodes);
        nextNodes.put(cell.identity(), new Node(cell.identity(), interests, freshness));

        LinkedHashSet<SeenFrame> nextSeen = new LinkedHashSet<SeenFrame>(seenFrames);
        if (incomingTag != null) {
            nextSeen.add(incomingTag);
        }

        ArrayList<Cell> nextOutgoing = new ArrayList<Cell>(outgoingFrames);
        long nextNonce = nextRelayNonce;
        boolean shouldRelay = !known
                && !freshness.isStale()
                && selfGating.allowsRelaying()
                && radio.isAvailable();

        if (shouldRelay) {
            if (nextNonce == Long.MAX_VALUE) {
                throw new IllegalStateException("Relay nonce space exhausted");
            }
            Cell relay = cell.relayedBy(relayIdentity, nextNonce);
            nextOutgoing.add(relay);
            nextSeen.add(new SeenFrame(relay.relaySender(), relay.relayNonce()));
            nextNonce++;
        }

        return new MeshGossipProtocol(relayIdentity, radio, geolocation, freshnessCalculator,
                selfGating, nextNodes, nextSeen, nextNonce, nextOutgoing);
    }

    /** Returns a new engine with a fresh motion-gate snapshot. */
    public MeshGossipProtocol withSelfGating(SelfGating newSelfGating) {
        if (newSelfGating == null) {
            throw new NullPointerException("newSelfGating");
        }
        return new MeshGossipProtocol(relayIdentity, radio, geolocation, freshnessCalculator,
                newSelfGating, nodes, seenFrames, nextRelayNonce, outgoingFrames);
    }

    /** Changes interests only for an already discovered peer and only while not driving. */
    public MeshGossipProtocol updateInterests(Identity identity, InterestSet interests) {
        if (identity == null || interests == null) {
            throw new NullPointerException("Identity and interests must not be null");
        }
        if (!selfGating.allowsInterestUpdates()) {
            return this;
        }
        Node node = nodes.get(identity);
        if (node == null) {
            throw new IllegalArgumentException("Cannot update interests for an unknown peer");
        }
        LinkedHashMap<Identity, Node> nextNodes = new LinkedHashMap<Identity, Node>(nodes);
        nextNodes.put(identity, node.withInterests(interests));
        return new MeshGossipProtocol(relayIdentity, radio, geolocation, freshnessCalculator,
                selfGating, nextNodes, seenFrames, nextRelayNonce, outgoingFrames);
    }

    /** Pending relay output for Task 08. The returned list is immutable. */
    public List<Cell> outgoingFrames() {
        return outgoingFrames;
    }

    /** Acknowledges dispatched frames without mutating this state. */
    public MeshGossipProtocol clearOutgoingFrames() {
        if (outgoingFrames.isEmpty()) {
            return this;
        }
        return new MeshGossipProtocol(relayIdentity, radio, geolocation, freshnessCalculator,
                selfGating, nodes, seenFrames, nextRelayNonce, Collections.<Cell>emptyList());
    }

    public Map<Identity, Node> nodes() {
        return nodes;
    }

    public Node node(Identity identity) {
        return nodes.get(identity);
    }

    public long nextRelayNonce() {
        return nextRelayNonce;
    }

    public boolean allowsMessaging() {
        return selfGating.allowsMessaging();
    }

    private boolean isWithinLocalRange() {
        Integer bucket = geolocation.bucketedDistanceMeters();
        return bucket != null && Distance.fromBucketIndex(bucket.intValue()).isNear();
    }

    private static Map<Identity, Node> immutableNodes(Map<Identity, Node> source) {
        LinkedHashMap<Identity, Node> copy = new LinkedHashMap<Identity, Node>();
        for (Map.Entry<Identity, Node> entry : source.entrySet()) {
            Identity key = entry.getKey();
            Node value = entry.getValue();
            if (key == null || value == null || !key.equals(value.identity())) {
                throw new IllegalArgumentException("Node map keys must match non-null node identities");
            }
            copy.put(key, value);
        }
        return Collections.unmodifiableMap(copy);
    }

    /** Sender + nonce is the relay-loop identity; origin beacons are not relay tags. */
    private static final class SeenFrame {
        private final Identity sender;
        private final long nonce;

        private SeenFrame(Identity sender, long nonce) {
            this.sender = sender;
            this.nonce = nonce;
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof SeenFrame)) {
                return false;
            }
            SeenFrame that = (SeenFrame) other;
            return nonce == that.nonce && sender.equals(that.sender);
        }

        @Override
        public int hashCode() {
            return 31 * sender.hashCode() + Long.valueOf(nonce).hashCode();
        }
    }
}
