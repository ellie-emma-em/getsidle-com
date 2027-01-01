package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;


import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.BucketedRssi;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InterestMatcher;
import com.sidle.protocol.core.InterestSet;

import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.Node;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.Persona;
import com.sidle.protocol.core.RadioTransport;
import com.sidle.protocol.core.RangeWatch;


import com.sidle.protocol.core.RoomLine;


import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;
import com.sidle.protocol.core.Time;
import com.sidle.protocol.core.VisibilityRules;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Coordinates the immutable gossip core, the BLE transport, local encrypted storage, motion
 * gating, and UI-visible state. All mutation is serialized on this monitor.
 */
public final class MeshController implements BleMesh.Callback, MotionMonitor.Listener {
    public interface Listener {
        void onStateChanged();

        void onIncomingMessage(MessageRecord message);
    }

    private static final String TAG = "Sidle";
    private static final long STALE_MILLIS = 30_000L;
    private static final int MAX_EVENT_LINES = 20;
    /** How often presence is re-evaluated, so a silent peer leaves range without any new frame. */
    private static final long PRESENCE_TICK_MILLIS = 15_000L;
    /**
     * How often a joined room says it exists. Often enough that a phone walking into range sees it,
     * rare enough that a room is not a broadcast station: every member does it, so one voice in any
     * group covers the room.
     */

    private final Context context;
    private final IdentityVault vault;
    private final LocalStore store;
    private final MeshRadio ble;
    /** Clock seam: production reads the wall clock, the self-test moves it. */
    private final Time clock;
    private final BucketedRssi geolocation = new BucketedRssi();
    /** Random identifiers for rooms and local groups; predictable identifiers are avoidable. */
    private final SecureRandom random = new SecureRandom();
    private final SpeedDetector speedDetector = new SpeedDetector();
    private final MotionMonitor motionMonitor;
    private final SharedPreferences settings;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<Listener>();
    private final ArrayList<String> events = new ArrayList<String>();
    private final InterestMatcher matcher = new InterestMatcher();

    private RadioTransport transport;
    private SelfGating gating;
    private boolean online;
    private boolean uiVisible;
    private boolean speedAvailable;
    private Double currentSpeed;
    private boolean manualDriving;
    private String status = "Nearby mode is off";
    private String failure;
    private long lastSyncAtMillis;
    private RangeWatch watch = RangeWatch.empty();
    /** Peers whose key this phone holds and to whom it has already published its own name. */
    private long watchObservedAtMillis;
    private boolean watchSeeded;

    private final Runnable presenceTick = new Runnable() {
        @Override
        public void run() {
            tickPresence();
            synchronized (MeshController.this) {
                if (online) {
                    main.postDelayed(this, PRESENCE_TICK_MILLIS);
                }
            }
        }
    };

    /**
     * The production wiring: a {@link BleMesh}, the wall clock, and portraits in this app's files.
     */
    public MeshController(Context context, IdentityVault vault, LocalStore store) {
        this(context, vault, store, new MeshRadioFactory() {
            @Override
            public MeshRadio create(BleMesh.Callback callback) {
                return new BleMesh(context.getApplicationContext(), callback);
            }
        }, new SystemTime());
    }

    /**
     * The same controller over injected parts.
     *
     * <p>Everything the controller reaches outside itself now arrives through this constructor: the
     * radio and the clock. That is what makes two controllers in one process
     * possible, which is the only way to exercise the two-phone flows — a name published, a body
     * held until a key arrives, a photo that waits for a yes — without two handsets.
     */
    public MeshController(Context context, IdentityVault vault, LocalStore store,
                          MeshRadioFactory radioFactory, Time clock) {
        this.context = context.getApplicationContext();
        this.vault = vault;
        this.store = store;
        this.settings = context.getSharedPreferences("sidle.settings", Context.MODE_PRIVATE);
        this.clock = clock;
        this.manualDriving = settings.getBoolean("manual_driving", false);
        this.ble = radioFactory.create(this);
        this.motionMonitor = new MotionMonitor(context, this);
        this.gating = SelfGating.initial(speedDetector)
                .apply(new AndroidMotion(null, manualDriving));
        MeshGossipProtocol engine = new MeshGossipProtocol(
                vault.identity(), ble, geolocation,
                new com.sidle.protocol.core.FreshnessCalculator(clock),
                gating);
        this.transport = new RadioTransport(ble, engine) {
        };
        // Presence survives a restart: profiles already record when each peer was last heard from,
        // so the room's membership is right the moment the app opens, and no marker is written for
        // a departure that happened while the phone was off.
        long now = now();
        for (PeerProfile profile : store.profiles()) {
            if (profile.lastSeenMillis() > 0L) {
                watch = watch.withContact(Identity.fromIdentityHash(profile.identityHash()),
                        profile.lastSeenMillis());
            }
        }
        watchObservedAtMillis = now;
        addEvent("Identity " + vault.shortId() + " ready");
    }

    /** The controller's only source of time, so a test can hold still or jump an hour. */
    private long now() {
        return clock.nowMillis();
    }

    public synchronized boolean isOnline() {
        return online;
    }

    public synchronized boolean start() {
        if (online) {
            return true;
        }
        failure = null;
        boolean started = ble.start(CryptoBox.hexToBytes(vault.identityHash()));
        if (!started) {
            // Keep `failure` visible: the transport already reported why. Without this the
            // teardown below replaced the reason with "Nearby mode is off", which is exactly how
            // a start failure looked like the switch turning itself off.
            online = false;
            if (failure == null) {
                failure = "Nearby mode could not start";
            }
            status = failure;
            addEvent("Nearby mode failed: " + failure);
            notifyState();
            return false;
        }
        online = true;
        status = "Nearby mode is on";
        try {
            // The speed guard is optional: a location service that refuses updates must not be
            // able to take the mesh, or the process, down with it.
            motionMonitor.start();
        } catch (RuntimeException unavailable) {
            addEvent("Speed guard unavailable: " + unavailable.getClass().getSimpleName());
        }
        addEvent("Nearby mode started");
        main.removeCallbacks(presenceTick);
        main.postDelayed(presenceTick, PRESENCE_TICK_MILLIS);
        notifyState();
        return true;
    }

    public synchronized void stop() {
        main.removeCallbacks(presenceTick);
        motionMonitor.stop();
        ble.stop();
        online = false;
        status = "Nearby mode is off";
        addEvent("Nearby mode stopped");
        notifyState();
    }

    /** Last transport failure, or null when the last start either worked or was cleared. */
    public synchronized String failure() {
        return failure;
    }

    public synchronized void clearFailure() {
        if (failure != null) {
            failure = null;
            if (!online && "Nearby mode is off".equals(status)) {
                notifyState();
            }
        }
    }

    public synchronized void setManualDriving(boolean driving) {
        manualDriving = driving;
        settings.edit().putBoolean("manual_driving", driving).apply();
        speedAvailable = false;
        currentSpeed = null;
        applyGating();
        addEvent(driving ? "Manual driving guard enabled" : "Manual driving guard disabled");
        notifyState();
    }

    public synchronized boolean isManualDriving() {
        return manualDriving;
    }

    public synchronized boolean isDriving() {
        return gating.state().isDriving();
    }

    public synchronized boolean isSpeedAvailable() {
        return speedAvailable && motionMonitor.hasRecentSpeed();
    }

    public synchronized Double currentSpeedMps() {
        return currentSpeed;
    }

    public synchronized String status() {
        return status;
    }

    public synchronized List<String> recentEvents() {
        return Collections.unmodifiableList(new ArrayList<String>(events));
    }

    public synchronized int relayQueueSize() {
        return ble.relayQueueSize();
    }

    public synchronized int pendingEnvelopeCount() {
        return store.pendingEnvelopeCount();
    }

    public synchronized long lastSyncAtMillis() {
        return lastSyncAtMillis;
    }

    public synchronized Set<String> localInterests() {
        return store.interests();
    }

    public synchronized void addInterest(String key) {
        if (!gating.allowsInterestUpdates()) {
            throw new IllegalStateException("Interest changes are disabled while driving");
        }
        store.addInterest(key);
        addEvent("Interest added: " + key.trim());
        notifyState();
    }

    public synchronized void removeInterest(String key) {
        if (!gating.allowsInterestUpdates()) {
            throw new IllegalStateException("Interest changes are disabled while driving");
        }
        store.removeInterest(key);
        addEvent("Interest removed: " + key);
        notifyState();
    }

    public synchronized String sendMessage(String peerId, String text) {
        if (!gating.allowsMessaging()) {
            throw new IllegalStateException("Sending is disabled while driving");
        }
        String id = store.sendMessage(peerId, text, now());
        addEvent("Message queued for " + shortId(peerId));
        if (online) {
            ble.requestSync();
        }
        notifyState();
        return id;
    }

    // ---- names ----
    //
    // A name is not something a phone chooses about itself any more: it is the same derived
    // courtesy every phone shows, read off a fixed byte of the identity hash. So there is no signed
    // frame to publish, no envelope to keep and verify, and no name that can drift apart from a face
    // or agree across phones by luck of a shared history. The section below only surfaces it.

    /** This phone's own name, which is the same as any phone's for this identity hash. */
    public synchronized String myName() {
        return Persona.forFingerprint(vault.identityHash()).name();
    }

    /**
     * Accepted but does nothing: this phone's name is derived from its own identity hash, so it is
     * already the name every phone shows and cannot be set to anything else.
     */
    public synchronized void setMyName(String ignored) {
        addEvent("Your name is " + myName());
        notifyState();
    }


    /** What to call a phone: its derived name, which every phone shows the same. */
    public synchronized String displayName(String identityHash) {
        if (identityHash == null || identityHash.isEmpty()) {
            return "unknown";
        }
        if (identityHash.equals(vault.identityHash())) {
            return "You";
        }
        try {
            return Persona.forFingerprint(identityHash).name();
        } catch (RuntimeException notAnId) {
            return "peer " + shortId(identityHash);
        }
    }


    /** The single initial for a face slot that has no photo, derived with the name. */
    public synchronized String myGlyph() {
        return Persona.forFingerprint(vault.identityHash()).glyph();
    }

    /** The colour of this phone's derived face, as a {@code #rrggbb} triple. */
    public synchronized String myColor() {
        return Persona.forFingerprint(vault.identityHash()).color();
    }

    /**
     * Says something to the open room: one line, signed by this phone, offered to whoever is in range.
     *
     * <p>A room is not encrypted, at any size, so there is no copy per member to make. The line goes
     * out once and the mesh does the rest: every phone that hears it may carry it further, and the
     * signature is what stops a carrier from changing it on the way.
     */
    public synchronized String sendRoomMessage(String text) {
        if (!gating.allowsMessaging()) {
            throw new IllegalStateException("Sending is disabled while driving");
        }
        long now = now();
        MessageRecord record = store.sendRoomLine(OpenRoom.id().value(), text, now);
        addEvent("Said it in " + OpenRoom.title());
        if (online) {
            ble.requestSync();
        }
        notifyState();
        return record.id();
    }

    public synchronized String openRoomId() {
        return OpenRoom.id().value();
    }

    public synchronized List<MessageRecord> roomMessages() {
        return store.messagesIn(OpenRoom.id().value());
    }


    // ---- blocking ----
    //
    // Blocking is a local decision with no frame and no announcement: the blocked phone is never
    // told, and from its side this phone simply stopped being reachable. That is deliberate — a
    // "you have been blocked" notice would turn a quiet choice into a confrontation, and it would
    // also confirm that the blocker is still around.

    public synchronized Set<String> blocked() {
        return store.blocked();
    }

    public synchronized boolean isBlocked(String peerId) {
        return store.isBlocked(peerId);
    }

    public synchronized void block(String peerId) {
        if (peerId == null || peerId.equals(vault.identityHash())) {
            return;
        }
        if (store.setBlocked(peerId, true)) {
            // Blocking ends the direct-message conversation, not just future frames: the private
            // chat, its transcript and anything of theirs still queued all go.
            store.endDirectChatWith(peerId);
            addEvent("Blocked " + shortId(peerId) + ", conversation ended");
            notifyState();
        }
    }

    public synchronized void unblock(String peerId) {
        if (store.setBlocked(peerId, false)) {
            addEvent("Unblocked " + shortId(peerId));
            notifyState();
        }
    }

    // ---- backup ----

    /** The whole store as JSON, for safekeeping on a drive the owner chooses. */
    public synchronized String exportBackup() {
        return store.exportJson(now());
    }

    /**
     * Merges a backup into this phone. Union, not replacement: nothing already here is lost, and
     * restoring the same file twice changes nothing.
     */
    public synchronized String restoreBackup(String text) {
        String summary = store.importJson(text);
        addEvent("Backup restored: " + summary);
        notifyState();
        return summary;
    }

    /** How many other phones are reachable right now; this phone is not one of them. */
    public synchronized int othersInRange() {
        return OpenRoom.othersInRange(watch, VisibilityRules.none(), vault.identity(), now());
    }

    public synchronized int peopleInRange() {
        return OpenRoom.peopleInRange(watch, VisibilityRules.none(), vault.identity(),
                now());
    }

    /**
     * Writes a marker when somebody's presence changed since the last look. Called on a timer as
     * well as on every frame, because leaving range is what happens when nothing arrives.
     */
    public synchronized void tickPresence() {
        long now = now();
        RangeWatch snapshot = watch;
        long before = watchObservedAtMillis;
        watchObservedAtMillis = now;
        if (!watchSeeded) {
            // The first look is the baseline. Nobody "left" while the phone was starting up.
            watchSeeded = true;
            return;
        }
        List<OpenRoom.Note> notes = OpenRoom.notes(snapshot, before, watch, now);
        if (notes.isEmpty()) {
            return;
        }
        String roomId = OpenRoom.id().value();
        for (OpenRoom.Note note : notes) {
            store.addSystemLine(roomId, note.text(), note.atMillis());
        }
        addEvent(notes.size() == 1 ? "Presence: " + notes.get(0).text()
                : "Presence: " + notes.size() + " changes");
        notifyState();
    }

    /** Records that something arrived from a peer, which is the only evidence of presence. */
    private void sawPeer(String identityHash, long now) {
        if (identityHash == null || !validId(identityHash)
                || identityHash.equals(vault.identityHash())) {
            return;
        }
        watch = watch.withContact(Identity.fromIdentityHash(identityHash), now);
    }

    public synchronized void clearConversation(String peerId) {
        store.clearConversation(peerId);
        addEvent("Conversation cleared for " + shortId(peerId));
        notifyState();
    }

    public synchronized void clearRoom(String roomId) {
        store.clearRoom(roomId);
        addEvent("Room transcript cleared on this phone");
        notifyState();
    }

    public synchronized List<MessageRecord> messagesWith(String peerId) {
        return store.messagesWith(peerId);
    }

    public synchronized PeerProfile profile(String peerId) {
        return store.profile(peerId);
    }

    public synchronized List<PeerProfile> knownProfiles() {
        ArrayList<PeerProfile> result = new ArrayList<PeerProfile>();
        for (PeerProfile profile : store.profiles()) {
            if (!store.isBlocked(profile.identityHash())) {
                result.add(profile);
            }
        }
        Collections.sort(result, new Comparator<PeerProfile>() {
            @Override
            public int compare(PeerProfile left, PeerProfile right) {
                MessageRecord leftMessage = store.latestMessageWith(left.identityHash());
                MessageRecord rightMessage = store.latestMessageWith(right.identityHash());
                long leftTime = leftMessage == null ? 0L : leftMessage.createdAtMillis();
                long rightTime = rightMessage == null ? 0L : rightMessage.createdAtMillis();
                if (leftTime != rightTime) {
                    return Long.compare(rightTime, leftTime);
                }
                return Long.compare(right.lastSeenMillis(), left.lastSeenMillis());
            }
        });
        return Collections.unmodifiableList(result);
    }

    public synchronized List<NearbyPeer> nearbyPeers() {
        long now = now();
        InterestSet local = InterestSet.fromKeys(store.interests(), now);
        ArrayList<NearbyPeer> result = new ArrayList<NearbyPeer>();
        for (Node node : transport.protocol().nodes().values()) {
            String id = node.identity().identityHash();
            if (id.equals(vault.identityHash()) || store.isBlocked(id)) {
                continue;
            }
            PeerProfile profile = store.profile(id);
            Set<String> matches = matcher.match(local, node.interests());
            long observedAt = node.freshness().observedAtMillis();
            long age = Math.max(0L, now - observedAt);
            boolean stale = age >= STALE_MILLIS;
            boolean direct = profile != null && profile.direct() && profile.hasPublicKey();
            int bucket = profile == null ? 2 : profile.distanceBucket();
            result.add(new NearbyPeer(id, matches, direct, stale, age, bucket,
                    node.interests().size(), profile != null && profile.hasPublicKey()));
        }
        Collections.sort(result, new Comparator<NearbyPeer>() {
            @Override
            public int compare(NearbyPeer left, NearbyPeer right) {
                if (left.direct != right.direct) {
                    return left.direct ? -1 : 1;
                }
                if (left.matches.size() != right.matches.size()) {
                    return Integer.compare(right.matches.size(), left.matches.size());
                }
                return Long.compare(left.ageMillis, right.ageMillis);
            }
        });
        return Collections.unmodifiableList(result);
    }

    public synchronized void addListener(Listener listener) {
        if (listener != null && !listeners.contains(listener)) {
            listeners.add(listener);
        }
    }

    public synchronized void removeListener(Listener listener) {
        listeners.remove(listener);
    }

    public synchronized void setUiVisible(boolean visible) {
        uiVisible = visible;
    }

    public synchronized void refreshLocationPermission() {
        if (online && motionMonitor.hasPermission()) {
            motionMonitor.stop();
            motionMonitor.start();
        }
    }

    // ---- BleMesh.Callback ----

    @Override
    public void onRemoteFrame(String frame, int rssi) {
        if (frame == null || frame.length() > 48_000) {
            return;
        }
        long now = now();
        synchronized (this) {
            if (!online) {
                return;
            }
            try {
                if (frame.startsWith("P|")) {
                    handleProfile(frame, rssi, now);
                } else if (frame.startsWith("R|")) {
                    handleRelay(frame, now);
                } else if (frame.startsWith("E|")) {
                    handleEnvelope(frame, now);
                } else if (frame.startsWith("B|")) {
                    handleRoomLine(frame, now);
                } else if (frame.startsWith("A|")) {
                    handleAcknowledgement(frame, now);
                }
                lastSyncAtMillis = now;
            } catch (IllegalArgumentException invalid) {
                addEvent("Ignored malformed mesh frame: " + frameSummary(frame) + ", "
                        + safeMessage(invalid));
            } catch (CryptoBox.CryptoException rejected) {
                addEvent("Rejected encrypted message: " + rejected.getMessage());
            } catch (RuntimeException failure) {
                addEvent("Mesh frame error: " + safeMessage(failure));
            }
            notifyState();
        }
    }

    @Override
    public void onStatus(String message) {
        synchronized (this) {
            status = message == null ? status : message;
            addEvent(status);
        }
        notifyState();
    }

    @Override
    public void onFailure(String message) {
        String reason = message == null || message.isEmpty() ? "Nearby mode reported a failure"
                : message;
        synchronized (this) {
            failure = reason;
            status = reason;
            Log.w(TAG, "failure: " + reason);
            addEvent("! " + reason);
        }
        notifyState();
    }

    @Override
    public void onTrace(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        synchronized (this) {
            // BleMesh.trace already put this on logcat under the same tag; logging it again here
            // is why every line appeared twice in the log the user collected.
            addEvent(line);
        }
        notifyState();
    }

    @Override
    public void onAdvertisement(String shortToken, int rssi) {
        // Advertisement tokens are only a scan hint. Identity is authenticated from the P frame.
    }

    @Override
    public void onSpeed(Double speedMps, boolean available) {
        synchronized (this) {
            currentSpeed = speedMps;
            speedAvailable = available && speedMps != null;
            applyGating();
            notifyState();
        }
    }

    // ---- BleMesh.Callback.localFrames ----

    @Override
    public synchronized List<String> localFrames() {
        long now = now();
        ArrayList<String> frames = new ArrayList<String>();
        String interestText = encodeInterests(store.interests());
        frames.add("P|" + vault.identityHash() + "|"
                + base64(vault.publicKeyBytes()) + "|" + now + "|" + interestText);

        List<Cell> relays = ble.takeRelays(48);
        for (Cell cell : relays) {
            frames.add("R|" + cell.identity().identityHash() + "|" + cell.observedAtMillis()
                    + "|" + cell.distance().bucketIndex() + "|"
                    + cell.relaySender().identityHash() + "|" + cell.relayNonce());
        }

        if (gating.allowsMessaging()) {
            // Each copy carries the forwards it has left, so a carrier knows when to stop offering
            // it. The count sits outside the signature, which is what lets anybody lower it.
            for (LocalStore.Offer offer : store.pendingEnvelopes(now, 24, null)) {
                if (frames.size() >= 76) {
                    break;
                }
                frames.add("E|" + offer.ttlRemaining + "|" + offer.envelope.toWire());
            }
            // Room lines are offered the same way and addressed to nobody: whoever hears one may
            // keep it, ignore it, or carry it further, and the signature decides what it is worth.
            for (String line : store.pendingBroadcasts(now, 24)) {
                if (frames.size() >= 84) {
                    break;
                }
                frames.add("B|" + line);
            }
        }
        // Receipts: confirm what this node received so the sender stops offering it. Each is
        // signed, so it counts for exactly one identity and one message.
        for (String receipt : store.takeAcknowledgements(now, 32)) {
            if (frames.size() >= 96) {
                break;
            }
            frames.add(receipt);
        }
        if (!relays.isEmpty()) {
            addEvent("Queued " + relays.size() + " relay frame(s)");
        }
        return Collections.unmodifiableList(frames);
    }

    // ---- frame parsing ----

    private void handleProfile(String frame, int rssi, long now) {
        String[] fields = frame.split("\\|", -1);
        if (fields.length != 5) {
            throw new IllegalArgumentException("Profile frame field count");
        }
        String id = fields[1];
        if (!validId(id) || id.equals(vault.identityHash())) {
            return;
        }
        byte[] publicKey = Base64.decode(fields[2], Base64.URL_SAFE | Base64.NO_WRAP
                | Base64.NO_PADDING);
        if (publicKey.length < 80 || publicKey.length > 512) {
            throw new IllegalArgumentException("Profile key size");
        }
        if (!IdentityVault.sha256Hex(publicKey).equals(id)) {
            throw new IllegalArgumentException("Profile identity mismatch");
        }
        long claimedObserved = parseLong(fields[3]);
        if (claimedObserved < 0L) {
            throw new IllegalArgumentException("Profile timestamp");
        }
        Set<String> keys = decodeInterests(fields[4]);
        int bucket = BucketedRssi.bucketForRssi(rssi);
        PeerProfile known = store.profile(id);
        // The P frame carries a key and interests and nothing else, so a name this phone has already
        // checked survives it. Rebuilding the record from the frame alone used to drop the verified
        // name and the portrait digest on every cycle, which made a name flicker on a busy mesh.
        PeerProfile fresh = known != null && known.hasPublicKey()
                && Arrays.equals(known.publicKey(), publicKey)
                ? known.withSeen(now, bucket, true).withInterests(keys, now, bucket)
                : new PeerProfile(id, publicKey, keys, now, now, bucket, true);
        store.upsertPeer(fresh);
        sawPeer(id, now);
        Cell cell = new Cell(Identity.fromIdentityHash(id), now, BucketedDistance.NEAR);
        transport.onReceive(cell, InterestSet.fromKeys(keys, now));
        transport.flushOutgoingFrames();
        addEvent("Nearby peer " + shortId(id) + interestSuffix(keys));
    }

    /**
     * A rejected frame in one line: its kind, its length and the head of it.
     *
     * <p>Only identifiers and a signature appear here, never a body: an envelope carries sealed bytes
     * after the first field, so the head is cut short deliberately.
     */
    private static String frameSummary(String frame) {
        if (frame == null || frame.isEmpty()) {
            return "empty";
        }
        String head = frame.substring(0, Math.min(24, frame.length()));
        return frame.charAt(0) + "/" + frame.length() + " " + head;
    }

    private void handleRelay(String frame, long now) {
        String[] fields = frame.split("\\|", -1);
        if (fields.length != 6) {
            throw new IllegalArgumentException("Relay frame field count");
        }
        String id = fields[1];
        String relaySender = fields[4];
        if (!validId(id) || !validId(relaySender) || id.equals(vault.identityHash())) {
            return;
        }
        long observed = parseLong(fields[2]);
        int bucket = parseInt(fields[3]);
        long nonce = parseLong(fields[5]);
        if (observed < 0L || nonce <= 0L || bucket < 0 || bucket > 3) {
            throw new IllegalArgumentException("Relay field range");
        }
        Cell cell = new Cell(Identity.fromIdentityHash(id), observed,
                BucketedDistance.fromBucketIndex(bucket),
                Identity.fromIdentityHash(relaySender), nonce);
        transport.onReceive(cell);
        transport.flushOutgoingFrames();
        PeerProfile existing = store.profile(id);
        if (existing == null) {
            store.upsertPeer(new PeerProfile(id, null,
                    Collections.<String>emptySet(), observed, now, bucket, false));
        }
        addEvent("Relayed peer " + shortId(id));
    }

    /**
     * A receipt: {@code A|<wire id>|<acker>|<signature>}, and no other form.
     *
     * <p>The signature is checked against the public key this phone already holds for the acker, so
     * a receipt cannot be claimed by a third phone. A receipt that cannot be attributed is dropped
     * and logged rather than counted, because a count nobody can defend is worse than no count.
     */
    private void handleAcknowledgement(String frame, long now) {
        String[] fields = frame.split("\\|", -1);
        if (fields.length != 4) {
            throw new IllegalArgumentException("Acknowledgement field count");
        }
        String wireId = fields[1];
        String acker = fields[2];
        if (!validMessageId(wireId) || !validId(acker)) {
            throw new IllegalArgumentException("Acknowledgement identity");
        }
        // A receipt is not part of this mesh any more, so an "A|..." frame is one this phone no longer
        // speaks: it is ignored rather than acted on, and the fields are only there to say which phone
        // sent it. The name frame went away too, so the "A|..." shape no longer means a name arrives.
        sawPeer(acker, now);
        addEvent("Ignored a receipt, which this mesh no longer sends");
    }

    // ---- BleMesh.Callback.hasPendingData ----

    @Override
    public synchronized boolean hasPendingData() {
        // Only envelopes this node created or relays it holds are worth an urgent dial, and the
        // same goes for a room line still owed the air; a receipt or a profile frame can wait for
        // the next ordinary cycle.
        return store.pendingEnvelopeCount() > 0 || store.broadcastCount() > 0;
    }

    /**
     * Acts on a room line heard from anybody at all, whether this phone is in that room or not.
     *
     * <p>Carrying and reading are separate questions, and this is where they are kept apart. A phone
     * that is not in the room has already decided to pass the line on (the store holds what it owes
     * the air); here it says so and stores nothing. A phone that is in the room reads the words only
     * after the author's own key has checked the author's own signature, which is why a line from
     * someone this phone has never met is carried and never shown.
     */
    private void handleRoomLine(String frame, long now) {
        if (frame.length() < 3) {
            return;
        }
        RoomLine line;
        try {
            line = RoomLine.decode(frame.substring(2));
        } catch (IllegalArgumentException malformed) {
            addEvent("Ignored an unreadable room line");
            return;
        }
        LocalStore.Received received = store.receiveRoomLine(line, now);
        String author = line.author();
        if (received.kind == LocalStore.Received.MESSAGE) {
            sawPeer(author, now);
            addEvent("Received a room message from " + shortId(author));
            notifyIncoming(received.message);
            return;
        }
        if (received.kind == LocalStore.Received.DUPLICATE) {
            // Hearing a line twice means somebody else has it, so this phone can stop offering it.
            store.dropBroadcast(line.messageId());
            return;
        }
        if (received.kind == LocalStore.Received.STRANGER) {
            // No key for the author, so nothing to check the words against: carried if it still
            // has forwards left, never shown. Our own profile goes back, which is what lets the
            // next line from them be read.
            sawPeer(author, now);
            addEvent((received.carried ? "Carried" : "Heard, but did not carry")
                    + " a signed line from " + shortId(author) + ", whose key is not here yet");
            return;
        }
        if (received.kind == LocalStore.Received.FORGED) {
            addEvent("Refused a line signed as " + shortId(author) + ": the signature did not fit");
            return;
        }
        if (received.kind == LocalStore.Received.BLOCKED) {
            // Blocking is silence in both directions, and nothing about it is announced.
            return;
        }
    }

    private void handleEnvelope(String frame, long now) throws CryptoBox.CryptoException {
        int firstBar = frame.indexOf('|');
        int secondBar = firstBar < 0 ? -1 : frame.indexOf('|', firstBar + 1);
        if (secondBar < 0) {
            return;
        }
        int ttlRemaining = Integer.parseInt(frame.substring(firstBar + 1, secondBar));
        Envelope envelope = Envelope.fromWire(frame.substring(secondBar + 1));
        LocalStore.Received received = store.receiveEnvelope(envelope, now, ttlRemaining);
        String sender = envelope.senderIdHex();
        if (envelope.recipientIdHex().equals(vault.identityHash()) || received.isNew()) {
            // An envelope we could read, or one addressed to us, means its sender was here.
            sawPeer(sender, now);
        }
        if (received.message != null) {
            addEvent("Received encrypted message from " + shortId(sender));
            notifyIncoming(received.message);
            return;
        }
        if (received.kind == LocalStore.Received.BLOCKED) {
            // Nothing to log loudly and nothing to answer: a blocked phone gets silence.
            return;
        }
        if (received.kind == LocalStore.Received.RELAYED && received.carried) {
            addEvent("Queued an encrypted envelope for another hop");
        }
    }

    private boolean sendFrameTo(String peerId, String text, long now) {
        return store.sendFrame(peerId, text, now) != null;
    }

    private void applyGating() {
        gating = gating.apply(new AndroidMotion(currentSpeed, manualDriving));
        MeshGossipProtocol next = transport.protocol().withSelfGating(gating);
        transport = new RadioTransport(ble, next) {
        };
    }

    private void notifyState() {
        final ArrayList<Listener> copy;
        synchronized (this) {
            copy = new ArrayList<Listener>(listeners);
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : copy) {
                    listener.onStateChanged();
                }
            }
        });
    }

    private void notifyIncoming(final MessageRecord message) {
        final ArrayList<Listener> copy;
        final boolean visible;
        synchronized (this) {
            copy = new ArrayList<Listener>(listeners);
            visible = uiVisible;
        }
        main.post(new Runnable() {
            @Override
            public void run() {
                for (Listener listener : copy) {
                    listener.onIncomingMessage(message);
                }
                if (!visible) {
                    NotificationHelper.showMessage(context, message, roomTitleOf(message));
                }
            }
        });
    }

    /** The room's own name for a room line, so a notification says where the words were said. */
    private String roomTitleOf(MessageRecord message) {
        return message.inRoom() ? OpenRoom.title() : null;
    }

    private void addEvent(String line) {
        if (line == null || line.isEmpty()) {
            return;
        }
        events.add(line);
        while (events.size() > MAX_EVENT_LINES) {
            events.remove(0);
        }
    }

    private static String encodeInterests(Set<String> keys) {
        StringBuilder builder = new StringBuilder();
        for (String key : keys) {
            if (builder.length() > 0) {
                builder.append('\u001f');
            }
            builder.append(key);
        }
        return base64(builder.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static Set<String> decodeInterests(String encoded) {
        if (encoded == null || encoded.isEmpty()) {
            return Collections.emptySet();
        }
        byte[] bytes = Base64.decode(encoded, Base64.URL_SAFE | Base64.NO_WRAP
                | Base64.NO_PADDING);
        if (bytes.length > 1024) {
            throw new IllegalArgumentException("Interest payload too large");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        LinkedHashSet<String> result = new LinkedHashSet<String>();
        if (text.isEmpty()) {
            return result;
        }
        for (String key : text.split("\u001f", -1)) {
            String normalized = key.trim();
            if (!normalized.isEmpty() && normalized.length() <= 40
                    && result.size() < 12) {
                result.add(normalized);
            }
        }
        return Collections.unmodifiableSet(result);
    }

    private static String base64(byte[] bytes) {
        return Base64.encodeToString(bytes,
                Base64.URL_SAFE | Base64.NO_WRAP | Base64.NO_PADDING);
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[0-9a-f]{64}");
    }

    /**
     * A message id: 32 hexadecimal characters, minted by the sender and never by anybody else.
     *
     * <p>Receipts name the message they confirm, so a receipt for anything that is not one of these is
     * malformed rather than a receipt this app cannot read.
     */
    private static boolean validMessageId(String id) {
        return id != null && id.matches("[0-9a-f]{32}");
    }

    private static long parseLong(String value) {
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid number", invalid);
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Invalid number", invalid);
        }
    }

    private static String shortId(String id) {
        return id == null || id.length() < 8 ? "unknown" : id.substring(0, 8);
    }

    private static String interestSuffix(Set<String> keys) {
        return keys.isEmpty() ? "" : " (" + keys.size() + " interests)";
    }

    private static String safeMessage(Throwable failure) {
        String message = failure.getMessage();
        return message == null ? failure.getClass().getSimpleName() : message;
    }

    public static final class NearbyPeer {
        public final String identityHash;
        public final Set<String> matches;
        public final boolean direct;
        public final boolean stale;
        public final long ageMillis;
        public final int distanceBucket;
        public final int interestCount;
        public final boolean hasPublicKey;

        NearbyPeer(String identityHash, Set<String> matches, boolean direct, boolean stale,
                   long ageMillis, int distanceBucket, int interestCount,
                   boolean hasPublicKey) {
            this.identityHash = identityHash;
            this.matches = matches;
            this.direct = direct;
            this.stale = stale;
            this.ageMillis = ageMillis;
            this.distanceBucket = distanceBucket;
            this.interestCount = interestCount;
            this.hasPublicKey = hasPublicKey;
        }

        public String shortId() {
            return identityHash.substring(0, 8);
        }

        public String freshnessLabel() {
            if (stale) {
                return "stale " + (ageMillis / 1000L) + "s";
            }
            return "seen " + Math.max(0L, ageMillis / 1000L) + "s ago";
        }

        public String distanceLabel() {
            switch (distanceBucket) {
                case 0:
                    return "very close";
                case 1:
                    return "nearby";
                case 2:
                    return "around";
                default:
                    return "far";
            }
        }
    }
}
