package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.util.Base64;
import android.util.Log;

import com.sidle.protocol.core.AffinityGroup;
import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.BulkInvite;
import com.sidle.protocol.core.Cell;
import com.sidle.protocol.core.DeliveryLedger;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.KeyCatchUp;
import com.sidle.protocol.core.InviteLedger;
import com.sidle.protocol.core.InterestMatcher;
import com.sidle.protocol.core.InterestSet;
import com.sidle.protocol.core.MeshGossipProtocol;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.Node;
import com.sidle.protocol.core.PhotoChunk;
import com.sidle.protocol.core.PhotoInbox;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.PhotoRequest;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.RadioTransport;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomDirectory;
import com.sidle.protocol.core.RoomFrame;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyFrame;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomKeyRotation;
import com.sidle.protocol.core.SelfGating;
import com.sidle.protocol.core.SpeedDetector;
import com.sidle.protocol.core.Time;
import com.sidle.protocol.core.VisibilityRules;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Collection;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.Profile;
import com.sidle.protocol.core.RoomRecord;
import com.sidle.protocol.core.RoomRoster;
import com.sidle.protocol.core.BucketedRssi;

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
    /** Photo pieces handed to the outbox per radio cycle, so a portrait never floods it. */
    private static final int PHOTO_PIECES_PER_SYNC = 6;
    /**
     * How often a joined room says it exists. Often enough that a phone walking into range sees it,
     * rare enough that a room is not a broadcast station: every member does it, so one voice in any
     * group covers the room.
     */
    private static final long ADVERTISE_INTERVAL_MILLIS = 30_000L;

    private final Context context;
    private final IdentityVault vault;
    private final LocalStore store;
    private final MeshRadio ble;
    /** Clock seam: production reads the wall clock, the self-test moves it. */
    private final Time clock;
    private final BucketedRssi geolocation = new BucketedRssi();
    /** Room key material comes from here and nowhere else; a predictable key is no key. */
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
    /**
     * Rooms other people have said exist, deduplicated and timed out by the core. Deliberately in
     * memory: the list is a picture of what is reachable now, and a room that nobody has mentioned
     * for a quarter of an hour has no business being offered after a restart.
     */
    private RoomDirectory directory = RoomDirectory.empty();
    private long advertisedAtMillis;
    /** Peers whose key this phone holds and to whom it has already published its own name. */
    private final LinkedHashSet<String> profileSentTo = new LinkedHashSet<String>();
    /** The instant {@link #watch} was last read as a snapshot, which is what makes silence visible. */
    private long watchObservedAtMillis;
    private boolean watchSeeded;
    /** Where portraits live on this phone: one file per digest, and nothing about them in the clear. */
    private final PhotoFiles photoFiles;
    /**
     * Pieces of other people's photos as they arrive, kept only in memory.
     *
     * <p>A half-arrived photo is not worth keeping across a restart: the request is cheap, the sender
     * still has the file, and a partial transfer on disk is a way for a bug to become a corrupt portrait.
     */
    private final PhotoInbox photoInbox = new PhotoInbox();
    /**
     * Pieces still to hand to the store for each peer, oldest request first.
     *
     * <p>A photo is up to two hundred and fifteen pieces and the store keeps a hundred and sixty envelopes,
     * so sending them all at once would evict the first pieces before they were ever sent. The outbox is
     * therefore paced by {@link #localFrames()}: a few pieces per radio cycle, in order.
     */
    private final LinkedHashMap<String, PhotoOut> photoOutbox =
            new LinkedHashMap<String, PhotoOut>();
    /**
     * Peers who asked for this phone's photo and have not been answered yet.
     *
     * <p>Asking is not consent. A request is remembered so the person can be told, and the photo only
     * leaves the phone when they say so.
     */
    /**
     * Newest room generation already handed to a peer, this run, keyed {@code roomId|peerId}. Only an
     * epoch, never a key: it exists so a catch-up is not repeated on every frame a peer sends.
     */
    private final LinkedHashMap<String, Integer> handedKeyEpochs =
            new LinkedHashMap<String, Integer>();

    private final LinkedHashMap<String, PhotoRequest> photoRequests =
            new LinkedHashMap<String, PhotoRequest>();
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
        }, new SystemTime(), new PhotoFiles(context));
    }

    /**
     * The same controller over injected parts.
     *
     * <p>Everything the controller reaches outside itself now arrives through this constructor: the
     * radio, the clock and the photo folder. That is what makes two controllers in one process
     * possible, which is the only way to exercise the two-phone flows — a name published, a body
     * held until a key arrives, a photo that waits for a yes — without two handsets.
     */
    public MeshController(Context context, IdentityVault vault, LocalStore store,
                          MeshRadioFactory radioFactory, Time clock, PhotoFiles photos) {
        this.context = context.getApplicationContext();
        this.vault = vault;
        this.store = store;
        this.settings = context.getSharedPreferences("sidle.settings", Context.MODE_PRIVATE);
        this.photoFiles = photos;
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

    public synchronized String lastEvent() {
        return events.isEmpty() ? "" : events.get(events.size() - 1);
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

    public synchronized InterestSet localInterestSet() {
        return InterestSet.fromKeys(store.interests(), now());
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
    // A name is a claim a phone makes about itself and signs with its own key. Nothing else in the app
    // trusts one: every decision keys on the identity hash, and a name only ever replaces the first eight
    // characters of that hash on a screen. So a name that does not verify is not refused with an error —
    // it is simply not shown, and the hash speaks instead.

    /** This phone's own chosen name, or empty when it has never set one. */
    public synchronized String myName() {
        String stored = store.myProfile();
        if (stored.isEmpty()) {
            return "";
        }
        try {
            return Profile.decode(stored).name();
        } catch (RuntimeException unreadable) {
            // A frame this phone cannot read is a frame it should not repeat; the hash stays on screen.
            return "";
        }
    }

    /**
     * Chooses the name this phone publishes, and tells everyone it already holds a key for.
     *
     * <p>The name is trimmed and checked by the same rule that checks a name arriving from a peer, so a
     * person cannot pick something another phone would have to refuse. Signing happens here, with this
     * phone's key, and the signed frame is stored: the signature is what makes the name worth showing, so
     * it travels with it rather than being re-derived on every launch.
     */
    public synchronized void setMyName(String typed) {
        String name = Profile.cleanName(typed);
        long now = now();
        signProfile(name, myPhotoDigest(), now);
        addEvent("Your name is now " + name);
        notifyState();
    }

    /**
     * Signs a statement of this phone's name and portrait, keeps it and hands it to everybody it can.
     *
     * <p>One frame carries both, so a photo can never be announced under a name the signer did not vouch
     * for: changing either means signing a new frame, and every phone that already holds the old one
     * replaces it only because the signature and the instant say it is newer.
     */
    private void signProfile(String name, String photoDigest, long now) {
        Profile signed;
        try {
            signed = Profile.sign(vault.identityHash(), name, now, photoDigest, new Profile.Signer() {
                @Override
                public byte[] sign(byte[] payload) {
                    return vault.sign(payload);
                }
            });
        } catch (Exception cannotSign) {
            // A keystore that cannot sign cannot vouch for a name either, and an unsigned name is one
            // nobody should show: the person is told rather than given a name that will not travel.
            throw new IllegalStateException("This phone could not sign your name", cannotSign);
        }
        store.putMyProfile(signed.encode(), now);
        // Every peer is told again, because the frame they hold no longer says what this phone says.
        profileSentTo.clear();
        publishProfile(now);
    }

    /** What to call a phone: its verified name, or the start of its hash when it has none. */
    public synchronized String displayName(String identityHash) {
        if (identityHash == null || identityHash.isEmpty()) {
            return "unknown";
        }
        if (identityHash.equals(vault.identityHash())) {
            return "You";
        }
        PeerProfile profile = store.profile(identityHash);
        if (profile != null && profile.hasVerifiedName()) {
            return profile.username();
        }
        return "peer " + shortId(identityHash);
    }

    // ---- portraits ----

    /** The digest of the photo this phone publishes, or empty when it publishes none. */
    public synchronized String myPhotoDigest() {
        String stored = store.myProfile();
        if (stored.isEmpty()) {
            return "";
        }
        try {
            return Profile.decode(stored).photoDigest();
        } catch (RuntimeException unreadable) {
            return "";
        }
    }

    /** This phone's own photo, or null when it has none or the file has gone. */
    public synchronized byte[] myPhoto() {
        String digest = myPhotoDigest();
        return digest.isEmpty() ? null : photoFiles.load(digest);
    }

    /** A peer's photo, if this phone holds the exact bytes that peer's profile names. */
    public synchronized byte[] photoOf(String peerId) {
        PeerProfile profile = store.profile(peerId);
        if (profile == null) {
            return null;
        }
        String digest = profile.photoDigest();
        if (digest.isEmpty()) {
            return null;
        }
        byte[] bytes = photoFiles.load(digest);
        if (bytes != null) {
            store.touchPhoto(digest, now());
        }
        return bytes;
    }

    public synchronized boolean hasPhoto(String digest) {
        return store.hasPhoto(digest);
    }

    /**
     * Publishes a photo, which means signing it into this phone's profile.
     *
     * <p>Refused when there is no name yet: a photo travels with the name that vouches for it, and an
     * unnamed phone has nothing to sign. The bytes are checked by the same inspection every receiving
     * phone runs, so a photo this app accepts is one the mesh will carry.
     */
    public synchronized void setMyPhoto(byte[] jpeg) {
        PhotoMeta meta = PhotoMeta.inspect(jpeg);
        String name = myName();
        if (name.isEmpty()) {
            throw new IllegalStateException("Choose a name before adding a photo: a photo travels "
                    + "with the name that vouches for it");
        }
        if (!photoFiles.store(meta.digest(), jpeg)) {
            throw new IllegalStateException("This phone could not save that photo");
        }
        long now = now();
        ArrayList<String> evicted = new ArrayList<String>();
        evicted.addAll(store.rememberPhoto(meta.digest(), meta.byteLength(), now));
        for (String gone : evicted) {
            photoFiles.delete(gone);
        }
        String previous = myPhotoDigest();
        signProfile(name, meta.digest(), now);
        if (!previous.isEmpty() && !previous.equals(meta.digest())) {
            forgetStoredPortrait(previous);
        }
        addEvent("Your photo is now " + meta.longEdge() + " px, "
                + (meta.byteLength() / 1024) + " KB");
        notifyState();
    }

    /** Stops publishing a photo. Every peer's next look at the profile sees that there is none. */
    public synchronized void clearMyPhoto() {
        String previous = myPhotoDigest();
        if (previous.isEmpty()) {
            return;
        }
        String name = myName();
        if (name.isEmpty()) {
            return;
        }
        signProfile(name, "", now());
        forgetStoredPortrait(previous);
        addEvent("Your photo is no longer published");
        notifyState();
    }

    private void forgetStoredPortrait(String digest) {
        if (digest.isEmpty()) {
            return;
        }
        if (store.forgetPhoto(digest) != null) {
            photoFiles.delete(digest);
        }
    }

    /**
     * Asks one peer for the photo its profile names.
     *
     * <p>A request is a sealed envelope addressed to that phone, so it is delivered and acknowledged like
     * any other frame and costs nothing when the peer is out of range. Nothing is broadcast: a photo is
     * fetched by asking the person who has it.
     */
    public synchronized void requestPhoto(String peerId) {
        PeerProfile profile = store.profile(peerId);
        if (profile == null || !profile.hasPublicKey()) {
            throw new IllegalStateException("Only a phone met directly can be asked: its photo needs a "
                    + "profile that has been signed for it");
        }
        String digest = profile.photoDigest();
        if (digest.isEmpty()) {
            throw new IllegalStateException("That phone has not published a photo");
        }
        if (store.hasPhoto(digest)) {
            addEvent("You already hold " + shortId(peerId) + "'s photo");
            return;
        }
        if (photoInbox.isPending(peerId, digest)) {
            addEvent("That photo is already arriving");
            return;
        }
        long now = now();
        if (store.sendFrame(peerId, PhotoRequest.of(digest, now).encode(), now) == null) {
            throw new IllegalStateException("Could not ask right now. Try again when that phone is closer.");
        }
        addEvent("Asked " + shortId(peerId) + " for their photo");
        notifyState();
    }

    /** True when this peer has asked for this phone's photo and has not been answered. */
    public synchronized boolean photoRequestPending(String peerId) {
        PhotoRequest request = photoRequests.get(peerId);
        return request != null && !request.isExpired(now());
    }

    /** Answers "no" to a request by forgetting it. Nothing is sent, so the asker learns nothing. */
    public synchronized void declinePhotoRequest(String peerId) {
        if (photoRequests.remove(peerId) != null) {
            addEvent("Did not send your photo to " + shortId(peerId));
            notifyState();
        }
    }

    /**
     * Sends this phone's photo to one peer, in pieces.
     *
     * <p>Called when the person says yes. The first pieces are handed over at once and the rest follow a
     * few per radio cycle, because the store's outbox is smaller than a portrait.
     */
    public synchronized void sendPhotoTo(String peerId) {
        String digest = myPhotoDigest();
        byte[] bytes = digest.isEmpty() ? null : photoFiles.load(digest);
        if (bytes == null) {
            throw new IllegalStateException("This phone has no photo to send");
        }
        PhotoRequest request = photoRequests.get(peerId);
        if (request != null && !request.isExpired(now())
                && !request.digest().equals(digest)) {
            throw new IllegalStateException("They asked for an older photo. Ask them to request again.");
        }
        if (store.profile(peerId) == null || !store.profile(peerId).hasPublicKey()) {
            throw new IllegalStateException("Sidle has no key for that phone yet");
        }
        ArrayList<PhotoChunk> pieces = new ArrayList<PhotoChunk>(PhotoChunk.plan(bytes));
        if (pieces.isEmpty()) {
            throw new IllegalStateException("That photo cannot be sent");
        }
        photoOutbox.put(peerId, new PhotoOut(digest, pieces));
        photoRequests.remove(peerId);
        pumpPhotoOutbox(now(), PHOTO_PIECES_PER_SYNC);
        addEvent("Sending your photo to " + shortId(peerId) + " in " + pieces.size() + " piece(s)");
        if (online) {
            ble.requestSync();
        }
        notifyState();
    }

    /** How many pieces of a photo are still waiting to be handed over for one peer. */
    public synchronized int photoPiecesQueued(String peerId) {
        PhotoOut out = photoOutbox.get(peerId);
        return out == null ? 0 : out.chunks.size() - out.next;
    }

    public synchronized int photoPiecesTotal(String peerId) {
        PhotoOut out = photoOutbox.get(peerId);
        return out == null ? 0 : out.chunks.size();
    }

    /** How many pieces of one peer's photo have arrived, and how many there will be. */
    public synchronized int photoIncomingPieces(String peerId) {
        PeerProfile profile = store.profile(peerId);
        if (profile == null || profile.photoDigest().isEmpty()) {
            return 0;
        }
        // progress answers -1 when nothing is in flight; to a screen that is zero pieces, not minus one.
        return Math.max(0, photoInbox.progress(peerId, profile.photoDigest()));
    }

    public synchronized int photoIncomingTotal(String peerId) {
        PeerProfile profile = store.profile(peerId);
        if (profile == null || profile.photoDigest().isEmpty()) {
            return 0;
        }
        return photoInbox.total(peerId, profile.photoDigest());
    }

    // ---- groups ----

    /** The groups this phone keeps, in the order they were made. */
    public synchronized List<AffinityGroup> affinityGroups() {
        return store.groups();
    }

    public synchronized AffinityGroup affinityGroup(String groupId) {
        return store.group(groupId);
    }

    /**
     * Keeps a new group of people under a name.
     *
     * <p>Local only: nothing here is announced. The id is random so that a group cannot be guessed or
     * collide with another phone's, and the members are identity hashes, never names.
     */
    public synchronized String createAffinityGroup(String name, Collection<String> members) {
        byte[] id = new byte[16];
        random.nextBytes(id);
        AffinityGroup group = AffinityGroup.create(hex(id), name, members, now());
        store.putGroup(group);
        addEvent("Group " + group.name() + " with " + group.size() + " people");
        notifyState();
        return group.id();
    }

    public synchronized void renameAffinityGroup(String groupId, String name) {
        AffinityGroup group = requireGroup(groupId);
        store.putGroup(group.renamed(name));
        addEvent("Renamed a group to " + Profile.cleanName(name));
        notifyState();
    }

    public synchronized void removeAffinityGroup(String groupId) {
        AffinityGroup group = store.group(groupId);
        if (store.removeGroup(groupId)) {
            addEvent("Removed the group " + (group == null ? "?" : group.name()));
            notifyState();
        }
    }

    public synchronized void addToAffinityGroup(String groupId, String peerId) {
        AffinityGroup group = requireGroup(groupId);
        if (!validId(peerId) || peerId.equals(vault.identityHash())) {
            throw new IllegalArgumentException("A group member is another phone's identity hash");
        }
        store.putGroup(group.withMember(peerId));
        addEvent("Added " + shortId(peerId) + " to " + group.name());
        notifyState();
    }

    public synchronized void removeFromAffinityGroup(String groupId, String peerId) {
        AffinityGroup group = requireGroup(groupId);
        store.putGroup(group.withoutMember(peerId));
        addEvent("Took " + shortId(peerId) + " out of " + group.name());
        notifyState();
    }

    /**
     * Invites everybody in a group to a room, in one action.
     *
     * <p>The plan comes from the core, which knows the ceiling, who is already in the room and who has an
     * invitation outstanding, so one tap cannot become twenty invitations or repeat one that is already
     * unanswered. A phone this app holds no key for is counted as skipped rather than silently dropped.
     */
    public synchronized int inviteGroupToRoom(String roomId, String groupId) {
        RoomRecord record = requireRoom(roomId);
        requireMembership(record, "Only members of this room can invite somebody");
        AffinityGroup group = requireGroup(groupId);
        java.util.LinkedHashSet<String> inRoom = new java.util.LinkedHashSet<String>();
        inRoom.addAll(record.joinedIds());
        // A blocked phone is one this person has already decided not to talk to: inviting it through a
        // group would be a way around that decision.
        inRoom.addAll(store.blocked());
        java.util.LinkedHashSet<String> invited = new java.util.LinkedHashSet<String>();
        invited.addAll(record.invitedIds());
        BulkInvite.Plan plan = BulkInvite.plan(group, inRoom, invited,
                vault.identityHash(), BulkInvite.MAX_INVITES);
        int sent = 0;
        for (String member : plan.invitees()) {
            try {
                inviteToRoom(roomId, member);
                sent++;
            } catch (IllegalStateException refused) {
                // One phone with no key, or an invitation still outstanding, does not stop the rest.
                addEvent("Could not invite " + shortId(member) + ": " + refused.getMessage());
            }
        }
        addEvent("Invited " + sent + " of " + plan.size() + " from " + group.name()
                + (plan.skipped() == 0 ? "" : " (" + plan.skipped() + " already here or without a key)"));
        notifyState();
        return sent;
    }

    private AffinityGroup requireGroup(String groupId) {
        AffinityGroup group = store.group(groupId);
        if (group == null) {
            throw new IllegalStateException("That group is not on this phone");
        }
        return group;
    }

    private static String hex(byte[] bytes) {
        StringBuilder text = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            text.append(Character.forDigit((value >> 4) & 0xf, 16));
            text.append(Character.forDigit(value & 0xf, 16));
        }
        return text.toString();
    }

    /** Who is nearby, as a list the sheet can render: reachable first, then named, then freshest. */
    public synchronized List<NearbyView.Entry> nearbyView() {
        return NearbyView.snapshot(store.profiles(), watch, store.photoDigests(),
                now());
    }

    /** Publishes this phone's name to every peer whose key it holds and has not told yet. */
    private void publishProfile(long now) {
        String frame = store.myProfile();
        if (frame.isEmpty()) {
            return;
        }
        for (PeerProfile profile : store.profiles()) {
            publishProfileTo(profile.identityHash(), now);
        }
    }

    /**
     * Hands this phone's signed name to one peer.
     *
     * <p>A name frame is an ordinary sealed envelope addressed to one phone, so it is delivered, relayed
     * and acknowledged exactly like a message, and a peer that is out of range learns the name when it
     * next comes back rather than never.
     */
    private void publishProfileTo(String peerId, long now) {
        String frame = store.myProfile();
        if (frame.isEmpty() || peerId == null || peerId.equals(vault.identityHash())
                || profileSentTo.contains(peerId)) {
            return;
        }
        if (store.sendFrame(peerId, frame, now) != null) {
            profileSentTo.add(peerId);
            if (online) {
                ble.requestSync();
            }
        }
    }

    /**
     * Acts on a name another phone claims for itself.
     *
     * <p>Three refusals come before belief: the frame must decode, it must name the phone that sent it —
     * a name for somebody else is not a name — and its signature must check out against the key this
     * phone learned from that phone directly. Only then does the name replace the hash on screen, and only
     * if it is newer than the one already held, so a replay cannot walk a name backwards.
     */
    private void handleProfile(String senderId, String text) {
        Profile claimed;
        try {
            claimed = Profile.decode(text);
        } catch (RuntimeException malformed) {
            addEvent("Ignored an unreadable name from " + shortId(senderId));
            return;
        }
        if (!claimed.identityHash().equals(senderId)) {
            addEvent("Ignored a name that claims to belong to someone else");
            return;
        }
        PeerProfile known = store.profile(senderId);
        if (known == null || !known.hasPublicKey()) {
            // Without a key learned directly there is nothing to check a signature against, and an
            // unchecked name is a rumour.
            return;
        }
        if (!vault.verify(known.publicKey(), claimed.payload(), claimed.signature())) {
            addEvent("Ignored a name from " + shortId(senderId) + ": the signature did not match");
            return;
        }
        if (known.hasVerifiedName() && claimed.updatedAtMillis() <= known.profileAtMillis()) {
            return;
        }
        store.upsertProfile(known.withName(claimed.name(), claimed.photoDigest(),
                claimed.updatedAtMillis(), true));
        addEvent("Now calling " + shortId(senderId) + " \"" + claimed.name() + "\"");
        notifyState();
    }

    /**
     * Says something to everyone the open room currently reaches. Sealing one copy per member is
     * the whole delivery model: no member can read a copy addressed to somebody else, and every
     * copy carries its own id so every receipt can be attributed to one person.
     */
    public synchronized String sendRoomMessage(String text) {
        if (!gating.allowsMessaging()) {
            throw new IllegalStateException("Sending is disabled while driving");
        }
        long now = now();
        List<Identity> audience = OpenRoom.audience(watch, VisibilityRules.none(),
                vault.identity(), now);
        ArrayList<PeerProfile> recipients = new ArrayList<PeerProfile>(audience.size());
        for (Identity member : audience) {
            PeerProfile profile = store.profile(member.identityHash());
            if (profile != null && profile.hasPublicKey()) {
                recipients.add(profile);
            }
        }
        if (recipients.isEmpty()) {
            throw new IllegalStateException(
                    "Nobody is in range to hear it yet. Keep Sidle open on both phones.");
        }
        MessageRecord record = store.sendRoomMessage(OpenRoom.id().value(), text, recipients,
                null, now);
        addEvent("Said it in " + OpenRoom.title() + " (" + recipients.size() + " copies)");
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

    // ---- private rooms ----
    //
    // The open room needs no membership: range is the only qualification. A private room does, and
    // every change to it is one sealed frame per person it concerns. The rules for what a frame
    // means live in the core (GroupChat, RoomFrame, both tested); this class only decides who to
    // tell and what to store.

    /** Every private room this phone knows about, oldest first. */
    public synchronized List<RoomRecord> rooms() {
        return store.rooms();
    }

    public synchronized RoomRecord room(String roomId) {
        return store.room(roomId);
    }

    /**
     * Founds a room. The id comes from this phone's identity and a random value, so no two rooms
     * collide and the id says nothing about who is in it.
     *
     * <p>A room starts with exactly one member and can stay that way: it is named, it is advertised
     * so that people in range can see it exists, and it holds no key because a room holds no secret.
     * Anybody may join it and anybody may leave it, without asking this phone.
     */
    public synchronized String createRoom(String name) {
        long now = now();
        GroupId id = GroupId.fromSeed(vault.identityHash() + ":" + UUID.randomUUID());
        GroupChat chat = GroupChat.createRoom(id, name, vault.identity());
        store.putRoom(new RoomRecord(chat, now, now, ""));
        // A room that used to hold a key is a room no more: the key is dropped rather than left to be
        // used by mistake by anything that still asks for one.
        store.forgetRoomRing(id.value());
        directory = directory.without(id.value());
        addEvent("Room created: " + chat.name());
        advertiseRooms(now);
        notifyState();
        return id.value();
    }

    /**
     * Starts a private chat: two people, an invitation, and a key they exchange. This is the only
     * thing in the app that is sealed, and it is sealed because exactly one person was asked and
     * answered. There is no third seat to offer.
     */
    public synchronized String createPrivateChat(String name, String peerId) {
        if (peerId == null || !validId(peerId) || peerId.equals(vault.identityHash())) {
            throw new IllegalArgumentException("A private chat needs somebody else");
        }
        long now = now();
        GroupId id = GroupId.fromSeed(vault.identityHash() + ":" + UUID.randomUUID());
        GroupChat chat = GroupChat.createPrivate(id, name, vault.identity());
        store.putRoom(new RoomRecord(chat, now, now, ""));
        // Generation 0 is minted here, by the founder, because nobody else could: the chat has no
        // members yet to agree with. It is handed over, one sealed envelope, when the other accepts.
        byte[] seed = new byte[RoomKey.KEY_BYTES];
        random.nextBytes(seed);
        store.putRoomRing(id.value(), RoomKeyRing.founding(seed), RoomKeyRotation.stamp(chat));
        inviteToRoom(id.value(), peerId);
        addEvent("Private chat with " + shortId(peerId));
        notifyState();
        return id.value();
    }

    /**
     * Joins a room that was heard about, or rejoins one this phone left. Joining needs no invitation
     * and no permission: a room is a channel. The room is created on this phone if it was only a line
     * in the list until now, which is how a room of one becomes a room of two.
     */
    public synchronized void joinRoom(String roomId, String name, String announcedBy) {
        long now = now();
        String self = vault.identityHash();
        RoomRecord record = store.room(roomId);
        if (record == null) {
            GroupChat created = GroupChat.createRoom(GroupId.of(roomId),
                    name == null ? "Room" : name, vault.identity());
            record = new RoomRecord(created, now, now, "");
        } else if (record.chat().kind() != GroupChat.Kind.ROOM) {
            throw new IllegalStateException("That is a private chat, not a room. It needs an "
                    + "invitation and an answer from the other person.");
        }
        GroupChat joined = record.chat();
        boolean changed = false;
        if (!joined.isMember(vault.identity())) {
            joined = joined.withJoin(vault.identity());
            changed = true;
        }
        // The phone that announced the room holds it: for a channel, holding it is being in it.
        // That is a local observation, not a membership check -- nothing here asks them.
        if (announcedBy != null && validId(announcedBy) && !announcedBy.equals(self)
                && !joined.isMember(Identity.fromIdentityHash(announcedBy))) {
            joined = joined.withJoin(Identity.fromIdentityHash(announcedBy));
            changed = true;
        }
        if (changed) {
            record = record.withChat(joined, record.namedAtMillis());
        }
        store.putRoom(record);
        store.forgetRoomRing(roomId);
        directory = directory.without(roomId);
        // Say that this phone is in it, so the people already there can be heard and can hear back.
        RoomFrame here = RoomFrame.join(record.groupId(), vault.identity(), now);
        for (String member : record.joinedIds()) {
            if (!member.equals(self)) {
                sendFrameTo(member, here, now);
            }
        }
        addEvent("Joined " + record.title());
        advertiseRooms(now);
        notifyState();
    }

    /**
     * The rooms other people in range say exist, minus the ones this phone is already in or has left,
     * and minus anything announced by somebody it blocked. Deduplicated by the core: five members of
     * one room are one line.
     */
    public synchronized List<RoomDirectory.Entry> availableRooms() {
        long now = now();
        ArrayList<RoomRecord> known = new ArrayList<RoomRecord>(store.rooms());
        java.util.HashSet<String> already = new java.util.HashSet<String>();
        for (RoomRecord record : known) {
            already.add(record.id());
        }
        ArrayList<RoomDirectory.Entry> offered = new ArrayList<RoomDirectory.Entry>();
        for (RoomDirectory.Entry entry : directory.prune(now).entries(now, already)) {
            if (!store.isBlocked(entry.fromId())) {
                offered.add(entry);
            }
        }
        return offered;
    }

    /**
     * Says, to everyone in range, that this phone is in these rooms. Sent on a timer and again
     * whenever something about a room changes, because the list everybody sees is only ever what has
     * been heard lately. Rooms only: a private chat is not advertised, or it would be a room.
     */
    private void advertiseRooms(long now) {
        if (!online) {
            return;
        }
        ArrayList<RoomRecord> rooms = new ArrayList<RoomRecord>();
        for (RoomRecord record : store.rooms()) {
            if (record.chat().kind() == GroupChat.Kind.ROOM
                    && record.isMember(vault.identityHash())) {
                rooms.add(record);
            }
        }
        if (rooms.isEmpty()) {
            return;
        }
        List<Identity> audience = OpenRoom.audience(watch, VisibilityRules.none(),
                vault.identity(), now);
        for (Identity peer : audience) {
            String peerId = peer.identityHash();
            PeerProfile profile = store.profile(peerId);
            if (profile == null || !profile.hasPublicKey()) {
                continue;
            }
            for (RoomRecord record : rooms) {
                // Relayed, not flooded: one announcement per room per neighbour per interval is enough
                // for everybody they in turn reach.
                sendFrameTo(peerId, RoomFrame.advertise(record.groupId(), record.title(), now), now);
            }
        }
        advertisedAtMillis = now;
    }

    /**
     * Renames a room and tells every accepted member. Only a member who accepted may do this, which
     * the core enforces; the message here is only about what the screen should say.
     */
    public synchronized void renameRoom(String roomId, String name) {
        RoomRecord record = requireRoom(roomId);
        long now = now();
        GroupChat renamed;
        try {
            renamed = record.chat().withName(vault.identity(), name);
        } catch (IllegalStateException refused) {
            throw new IllegalStateException("Only members of this room can rename it", refused);
        }
        store.putRoom(record.withChat(renamed, now));
        RoomFrame frame = RoomFrame.rename(renamed.id(), renamed.name(), now);
        for (String member : record.joinedIds()) {
            if (!member.equals(vault.identityHash())) {
                sendFrameTo(member, frame, now);
            }
        }
        addEvent("Room renamed: " + renamed.name());
        notifyState();
    }

    /**
     * Offers somebody a place in a room. The invitation is a frame carrying the room's name, because
     * the invitee has to be able to read what it is being asked to join before it agrees. Nothing
     * about the room travels in the clear: the frame is sealed to that one phone.
     */
    public synchronized void inviteToRoom(String roomId, String peerId) {
        RoomRecord record = requireRoom(roomId);
        requireMembership(record, "Only members of this room can invite somebody");
        long now = now();
        if (record.chat().kind() == GroupChat.Kind.ROOM) {
            // A room needs no permission to enter, so its invitation is a welcome with a notification
            // on it. Nothing is written into the ledger: being asked into a channel never made anybody
            // a member, and the ledger is about consent, which a room does not ask for.
            long welcomedAt = store.inviteSentAt(roomId, peerId);
            if (welcomedAt > 0L && now - welcomedAt < InviteLedger.PENDING_TTL_MS) {
                throw new IllegalStateException("That welcome was sent recently. The room is in "
                        + "their list either way; it can be sent again in about twenty minutes.");
            }
            if (!sendFrameTo(peerId, RoomFrame.welcome(record.groupId(), record.title(), now), now)) {
                throw new IllegalStateException("Sidle has no key for this phone yet. Meet once in "
                        + "the open room, then welcome them.");
            }
            store.markInvited(roomId, peerId, now);
            addEvent("Welcomed " + shortId(peerId) + " to " + record.title());
            notifyState();
            return;
        }
        if (record.chat().joinedCount() >= GroupChat.PRIVATE_CHAT_SIZE) {
            throw new IllegalStateException("A private chat is two people. Make a room if you want "
                    + "to talk to a group.");
        }
        long sentAt = store.inviteSentAt(roomId, peerId);
        if (sentAt > 0L && now - sentAt < InviteLedger.PENDING_TTL_MS && record.isInvited(peerId)) {
            throw new IllegalStateException("That invitation is still waiting for an answer. "
                    + "It can be sent again in about twenty minutes.");
        }
        GroupChat invited = record.chat().withInvite(Identity.fromIdentityHash(peerId));
        if (sendFrameTo(peerId, RoomFrame.invite(invited.id(), invited.name(), now), now)) {
            store.markInvited(roomId, peerId, now);
            store.putRoom(record.withChat(invited, record.namedAtMillis()));
            addEvent("Invited " + shortId(peerId) + " to " + invited.name());
            notifyState();
            return;
        }
        throw new IllegalStateException("Sidle has no key for this phone yet. Meet once in the "
                + "open room, then invite.");
    }

    /** Accepts an invitation: from here on this phone is a member and can read and speak. */
    public synchronized void acceptInvite(String roomId) {
        RoomRecord record = requireRoom(roomId);
        if (!record.awaitingAnswer(vault.identityHash())) {
            throw new IllegalStateException("There is no invitation to accept");
        }
        long now = now();
        GroupChat joined = record.chat().withJoin(vault.identity());
        store.putRoom(record.withChat(joined, record.namedAtMillis()));
        if (!record.invitedBy().isEmpty()) {
            sendFrameTo(record.invitedBy(), RoomFrame.accept(joined.id(), now), now);
        }
        addEvent("Joined " + joined.name());
        notifyState();
    }

    /** Declines an invitation. The room stays on this phone as a fact; it just is not joined. */
    public synchronized void declineInvite(String roomId) {
        RoomRecord record = requireRoom(roomId);
        if (!record.awaitingAnswer(vault.identityHash())) {
            throw new IllegalStateException("There is no invitation to decline");
        }
        long now = now();
        store.putRoom(record.withChat(record.chat().withLeave(vault.identity()),
                record.namedAtMillis()));
        if (!record.invitedBy().isEmpty()) {
            sendFrameTo(record.invitedBy(), RoomFrame.decline(record.groupId(), now), now);
        }
        addEvent("Declined " + record.title());
        notifyState();
    }

    /**
     * Leaves a room. Being out of range is not leaving, so this is the only way out; the history
     * stays on this phone and on every other member's, and the rest of the room is told.
     */
    public synchronized void leaveRoom(String roomId) {
        RoomRecord record = requireRoom(roomId);
        requireMembership(record, "This phone is not in this room");
        long now = now();
        store.putRoom(record.withChat(record.chat().withLeave(vault.identity()),
                record.namedAtMillis()));
        RoomFrame frame = RoomFrame.leave(record.groupId(), now);
        for (String member : record.joinedIds()) {
            if (!member.equals(vault.identityHash())) {
                sendFrameTo(member, frame, now);
            }
        }
        if (record.chat().sealed()) {
            rotateKeyIfNeeded(record.id(), now);
        }
        addEvent("Left " + record.title());
        notifyState();
    }

    /** Removes somebody else. Telling the room is the whole point: silence would leave them able. */
    public synchronized void revokeFromRoom(String roomId, String peerId) {
        RoomRecord record = requireRoom(roomId);
        requireMembership(record, "Only members of this room can remove somebody");
        if (record.chat().kind() == GroupChat.Kind.ROOM) {
            // A channel has no door to shut: anybody may be in a room, and blocking is how a person
            // stops hearing somebody. Removing them from the room would claim an authority the room
            // does not have and everybody else would ignore.
            throw new IllegalStateException("Nobody can be removed from a room. Block them instead.");
        }
        if (peerId.equals(vault.identityHash())) {
            throw new IllegalStateException("Use Leave to leave a room");
        }
        long now = now();
        GroupChat next = record.chat().withLeave(Identity.fromIdentityHash(peerId));
        store.putRoom(record.withChat(next, record.namedAtMillis()));
        RoomFrame frame = RoomFrame.revoke(record.groupId(), Identity.fromIdentityHash(peerId),
                now);
        for (String member : record.joinedIds()) {
            if (!member.equals(vault.identityHash()) && !member.equals(peerId)) {
                sendFrameTo(member, frame, now);
            }
        }
        rotateKeyIfNeeded(record.id(), now);
        addEvent("Removed " + shortId(peerId) + " from " + record.title());
        notifyState();
    }

    /** Says something in a private room: the same per-member sealing the open room uses. */
    public synchronized String sendRoomMessage(String roomId, String text) {
        RoomRecord room = requireRoom(roomId);
        requireMembership(room, "This phone is not in this room");
        if (!gating.allowsMessaging()) {
            throw new IllegalStateException("Sending is disabled while driving");
        }
        long now = now();
        ArrayList<PeerProfile> recipients = new ArrayList<PeerProfile>();
        for (String member : room.joinedIds()) {
            if (member.equals(vault.identityHash())) {
                continue;
            }
            PeerProfile profile = store.profile(member);
            if (profile != null && profile.hasPublicKey()) {
                recipients.add(profile);
            }
        }
        if (recipients.isEmpty()) {
            throw new IllegalStateException("Nobody else in this room has shared a key yet. Meet "
                    + "once in the open room, then speak here.");
        }
        // Whether this is sealed is a question about what was made, not about how many people are in
        // it: a private chat holds a key its two people exchanged, and a room holds none at any size.
        // A room of two is still a room, and telling those two their words are private would be a lie
        // inside a channel anybody may join.
        boolean sealedRoom = room.chat().sealed();
        RoomKeyRing ring = sealedRoom ? ensureRoomKey(roomId) : null;
        if (sealedRoom && ring == null) {
            throw new IllegalStateException("This room has no key yet. The member with the lowest "
                    + "identity in the room mints it, and it arrives when that phone is in range.");
        }
        MessageRecord record = store.sendRoomMessage(roomId, text, recipients, ring, now);
        addEvent("Said it in " + room.title() + " (" + recipients.size() + " copies)");
        if (online) {
            ble.requestSync();
        }
        notifyState();
        return record.id();
    }

    /** Messages in a private room. The open room's own method above stays as it was. */
    public synchronized List<MessageRecord> roomMessages(String roomId) {
        return store.messagesIn(roomId);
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
            addEvent("Blocked " + shortId(peerId));
            notifyState();
        }
    }

    public synchronized void unblock(String peerId) {
        if (store.setBlocked(peerId, false)) {
            addEvent("Unblocked " + shortId(peerId));
            notifyState();
        }
    }

    // ---- hiding a member inside one room ----
    //
    // Hiding is not blocking and not removing: the member keeps their place, keeps receiving
    // everything, and can still speak — this phone simply does not put their lines on the screen.
    // It is the one setting that changes what one person sees without changing what the room is.

    public synchronized Set<String> hiddenIn(String roomId) {
        return store.hiddenIn(roomId);
    }

    public synchronized void hideInRoom(String roomId, String peerId) {
        if (store.hideInRoom(roomId, peerId)) {
            addEvent("Hid " + shortId(peerId) + " in " + roomTitleOf(roomId));
            notifyState();
        }
    }

    public synchronized void unhideInRoom(String roomId, String peerId) {
        if (store.unhideInRoom(roomId, peerId)) {
            addEvent("Showing " + shortId(peerId) + " again in " + roomTitleOf(roomId));
            notifyState();
        }
    }

    // ---- invitation age ----
    //
    // An invitation that has gone unanswered for longer than the core's pending window is treated
    // as lost rather than refused: the sender may offer it again, and the invitee may still accept
    // the old one. A lost frame is not a decision, so nothing is thrown away on either side.

    public synchronized boolean invitePending(String roomId, String peerId) {
        long sentAt = store.inviteSentAt(roomId, peerId);
        if (sentAt <= 0L) {
            return false;
        }
        return now() - sentAt < InviteLedger.PENDING_TTL_MS;
    }

    public synchronized boolean inviteExpired(String roomId, String peerId) {
        long sentAt = store.inviteSentAt(roomId, peerId);
        if (sentAt <= 0L) {
            return false;
        }
        return now() - sentAt >= InviteLedger.PENDING_TTL_MS;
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

    private String roomTitleOf(String roomId) {
        RoomRecord room = store.room(roomId);
        return room == null ? "that room" : room.title();
    }

    /** How many other phones are accepted members, whether or not they are reachable right now. */
    public synchronized int roomAudienceSize(String roomId) {
        RoomRecord room = store.room(roomId);
        if (room == null) {
            return 0;
        }
        int others = 0;
        for (String member : room.joinedIds()) {
            if (!member.equals(vault.identityHash())) {
                others++;
            }
        }
        return others;
    }

    /**
     * Members other than this phone whose public key this phone holds, which is exactly the set a
     * message from here could reach. A member whose key is missing is still in the room — being
     * unreachable is not being absent — but it cannot be spoken to until the two phones meet.
     */
    /**
     * Who is in a room, with the ones this phone can hear at this moment marked.
     *
     * <p>Two different kinds of fact meet here and the roster keeps them apart. Membership is a decision
     * somebody made and it stands; being in range is an observation that expires after the same silence as
     * everything else, so this is a picture and not a promise -- ask again in a minute and it may name a
     * different set of people as reachable. Null when there is no such room.
     */
    public synchronized RoomRoster roomRoster(String roomId) {
        RoomRecord room = store.room(roomId);
        if (room == null) {
            return null;
        }
        return RoomRoster.of(room, nearbyView(), store.hiddenIn(roomId), vault.identityHash());
    }

    public synchronized int roomReachableMembers(String roomId) {
        RoomRecord room = store.room(roomId);
        if (room == null) {
            return 0;
        }
        int reachable = 0;
        for (String member : room.joinedIds()) {
            if (member.equals(vault.identityHash())) {
                continue;
            }
            PeerProfile profile = store.profile(member);
            if (profile != null && profile.hasPublicKey()) {
                reachable++;
            }
        }
        return reachable;
    }

    /** Peers this phone could invite: it holds their key and they are not already in the room. */
    public synchronized List<PeerProfile> invitable(String roomId) {
        RoomRecord room = store.room(roomId);
        ArrayList<PeerProfile> candidates = new ArrayList<PeerProfile>();
        for (PeerProfile profile : store.profiles()) {
            if (profile == null || !profile.hasPublicKey()) {
                continue;
            }
            if (profile.identityHash().equals(vault.identityHash())
                    || store.isBlocked(profile.identityHash())) {
                continue;
            }
            if (room != null && (room.isMember(profile.identityHash())
                    || room.isInvited(profile.identityHash()))) {
                continue;
            }
            candidates.add(profile);
        }
        return candidates;
    }

    /** How many other phones are reachable right now; this phone is not one of them. */
    public synchronized int othersInRange() {
        return OpenRoom.othersInRange(watch, VisibilityRules.none(), vault.identity(), now());
    }

    public synchronized int peopleInRange() {
        return OpenRoom.peopleInRange(watch, VisibilityRules.none(), vault.identity(),
                now());
    }

    /** Who a room message reached, counted by the core from the facts the store kept. */
    public synchronized DeliveryLedger receiptsFor(MessageRecord message) {
        if (message == null) {
            return DeliveryLedger.empty();
        }
        ArrayList<Identity> audience = new ArrayList<Identity>(message.audience().size());
        for (String member : message.audience()) {
            audience.add(Identity.fromIdentityHash(member));
        }
        ArrayList<Identity> receivers = new ArrayList<Identity>(message.receivers().size());
        for (String member : message.receivers()) {
            receivers.add(Identity.fromIdentityHash(member));
        }
        return DeliveryLedger.restored(message.id(), audience, receivers);
    }

    /**
     * Writes a marker when somebody's presence changed since the last look. Called on a timer as
     * well as on every frame, because leaving range is what happens when nothing arrives.
     */
    public synchronized void tickPresence() {
        long now = now();
        if (now - advertisedAtMillis >= ADVERTISE_INTERVAL_MILLIS) {
            advertiseRooms(now);
        }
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
        handKeysIfBehind(identityHash, now);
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
            List<Envelope> envelopes = store.pendingEnvelopes(now, 24, null);
            for (Envelope envelope : envelopes) {
                if (frames.size() >= 76) {
                    break;
                }
                frames.add("E|" + envelope.toWire());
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
        // Photo pieces become envelopes here, a few at a time and only when this cycle has room, which
        // is what keeps a two hundred piece portrait from evicting the first pieces it produced.
        pumpPhotoOutbox(now, Math.max(0, 96 - frames.size()));
        return Collections.unmodifiableList(frames);
    }

    /**
     * Hands a few photo pieces to the store, in order, and forgets a transfer once it is all handed over.
     *
     * <p>Order matters only for the reading of the code: the receiving inbox accepts pieces in any order,
     * because a radio cycle can carry one faster than another.
     */
    private void pumpPhotoOutbox(long now, int room) {
        if (room <= 0 || photoOutbox.isEmpty()) {
            return;
        }
        int released = 0;
        Iterator<Map.Entry<String, PhotoOut>> peers = photoOutbox.entrySet().iterator();
        while (peers.hasNext() && released < room) {
            Map.Entry<String, PhotoOut> entry = peers.next();
            PhotoOut out = entry.getValue();
            while (out.next < out.chunks.size() && released < room) {
                PhotoChunk piece = out.chunks.get(out.next);
                if (store.sendFrame(entry.getKey(), piece.encode(), now) == null) {
                    // The store's outbox is full for now. The rest waits for the next cycle rather than
                    // being dropped: a photo that silently loses its middle is worse than a slow photo.
                    break;
                }
                out.next++;
                released++;
            }
            if (out.next >= out.chunks.size()) {
                peers.remove();
                addEvent("Finished handing over a photo for " + shortId(entry.getKey()));
            }
        }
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
        store.upsertProfile(fresh);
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
            store.upsertProfile(new PeerProfile(id, null,
                    Collections.<String>emptySet(), observed, now, bucket, false));
        }
        addEvent("Relayed peer " + shortId(id));
    }

    /**
     * A receipt, either the signed form {@code A|<wire id>|<acker>|<signature>} or the bare
     * {@code A|<wire id>} an older build sends for a direct message.
     *
     * <p>The signed form is checked against the public key this phone already holds for the
     * acker, so a receipt cannot be claimed by a third phone. A receipt that cannot be attributed
     * is dropped and logged rather than counted, because a count nobody can defend is worse than
     * no count.
     */
    private void handleAcknowledgement(String frame, long now) {
        String[] fields = frame.split("\\|", -1);
        if (fields.length == 2) {
            String messageId = fields[1].trim();
            if (!validMessageId(messageId)) {
                throw new IllegalArgumentException("Acknowledgement id");
            }
            if (store.markDelivered(messageId)) {
                addEvent("Delivered: " + shortId(messageId));
            }
            return;
        }
        if (fields.length != 4) {
            throw new IllegalArgumentException("Acknowledgement field count");
        }
        String wireId = fields[1];
        String acker = fields[2];
        if (!validMessageId(wireId) || !validId(acker)) {
            throw new IllegalArgumentException("Acknowledgement identity");
        }
        PeerProfile profile = store.profile(acker);
        if (profile == null || !profile.hasPublicKey()) {
            addEvent("Receipt ignored: no key for " + shortId(acker));
            return;
        }
        if (!CryptoBox.verifyReceipt(wireId, acker, fields[3], profile.publicKey())) {
            addEvent("Receipt rejected: bad signature from " + shortId(acker));
            return;
        }
        sawPeer(acker, now);
        if (store.applyReceipt(wireId, acker, now)) {
            addEvent("Receipt from " + shortId(acker));
        }
    }

    // ---- BleMesh.Callback.hasPendingData ----

    @Override
    public synchronized boolean hasPendingData() {
        // Only envelopes this node created or relays it holds are worth an urgent dial; a receipt
        // or a profile frame can wait for the next ordinary cycle.
        return store.pendingEnvelopeCount() > 0;
    }

    private void handleEnvelope(String frame, long now) throws CryptoBox.CryptoException {
        if (frame.length() < 3) {
            return;
        }
        Envelope envelope = Envelope.fromWire(frame.substring(2));
        LocalStore.Received received = store.receiveEnvelope(envelope, now);
        String sender = envelope.senderIdHex();
        if (envelope.recipientIdHex().equals(vault.identityHash()) || received.isNew()) {
            // An envelope we could read, or one addressed to us, means its sender was here.
            sawPeer(sender, now);
            publishProfileTo(sender, now);
        }
        if (received.frame != null) {
            handleRoomFrame(received.frame, sender, now);
            return;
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
        if (received.kind == LocalStore.Received.PROFILE) {
            handleProfile(sender, received.profileText);
            return;
        }
        if (received.kind == LocalStore.Received.PHOTO) {
            handlePhotoFrame(sender, received.photoText, now);
            return;
        }
        if (received.kind == LocalStore.Received.KEY) {
            handleKeyFrame(received.keyFrame, sender);
            return;
        }
        if (received.kind == LocalStore.Received.UNKEYED) {
            // Stored nothing, acknowledged everything: a message this phone cannot open is not a
            // message it understood, and pretending otherwise would leave a hole in the transcript.
            addEvent("Could not read a message in " + roomTitleOf(received.unreadableRoom)
                    + ": that room's key has not arrived yet");
            return;
        }
        if (received.kind == LocalStore.Received.RELAYED) {
            addEvent("Relayed encrypted envelope");
        }
    }

    /**
     * Acts on a photo request or one piece of a photo.
     *
     * <p>Both arrive sealed and addressed, so the sender is known; what is not known is whether the person
     * wants their photo to leave the phone. A request is therefore only remembered, and a person answering
     * it is what puts pieces on the wire. Pieces are checked against the digest their request named, so a
     * peer cannot hand over a different photo under a name this phone asked for.
     */
    private void handlePhotoFrame(String senderId, String text, long now) {
        if (PhotoRequest.looksLikeRequestFrame(text)) {
            PhotoRequest request;
            try {
                request = PhotoRequest.decode(text);
            } catch (IllegalArgumentException malformed) {
                addEvent("Ignored an unreadable photo request from " + shortId(senderId));
                return;
            }
            if (request.isExpired(now)) {
                return;
            }
            String mine = myPhotoDigest();
            if (mine.isEmpty() || !mine.equals(request.digest())) {
                // Either this phone publishes nothing, or it publishes something newer: the asker is
                // working from an old profile, and answering with different bytes would be a lie about
                // the digest they asked for.
                addEvent(shortId(senderId) + " asked for a photo this phone no longer publishes");
                return;
            }
            photoRequests.put(senderId, request);
            addEvent(shortId(senderId) + " asked for your photo");
            notifyState();
            return;
        }
        PhotoChunk piece;
        try {
            piece = PhotoChunk.decode(text);
        } catch (IllegalArgumentException malformed) {
            addEvent("Ignored a malformed photo piece from " + shortId(senderId));
            return;
        }
        if (store.hasPhoto(piece.digest())) {
            photoInbox.forget(senderId, piece.digest());
            return;
        }
        PhotoInbox.Outcome outcome = photoInbox.accept(senderId, piece, now);
        if (outcome == PhotoInbox.Outcome.COMPLETE) {
            byte[] bytes = photoInbox.completedBytes();
            PhotoMeta meta = photoInbox.completedMeta();
            photoInbox.forget(senderId, piece.digest());
            if (bytes == null || meta == null) {
                return;
            }
            if (!photoFiles.store(meta.digest(), bytes)) {
                addEvent("Could not save the photo from " + shortId(senderId));
                return;
            }
            ArrayList<String> evicted = new ArrayList<String>();
            evicted.addAll(store.rememberPhoto(meta.digest(), meta.byteLength(), now));
            for (String gone : evicted) {
                photoFiles.delete(gone);
            }
            addEvent("Photo from " + shortId(senderId) + " arrived: " + meta.longEdge()
                    + " px, " + (meta.byteLength() / 1024) + " KB");
        } else if (outcome == PhotoInbox.Outcome.REFUSED) {
            addEvent("Refused a photo piece from " + shortId(senderId)
                    + ": it does not match the photo that was asked for");
        }
        notifyState();
    }

    /**
     * Acts on one membership frame.
     *
     * <p>Every branch begins by asking whether the sender is entitled to say this, because a frame
     * arrives sealed but not necessarily from a member: anybody who once met this phone can address
     * it. An invitation is the one frame that can create a room here, and even then the room is only
     * a pending question until somebody accepts it.
     */
    private void handleRoomFrame(RoomFrame frame, String senderId, long now) {
        String self = vault.identityHash();
        RoomRecord record = store.room(frame.room().value());
        Identity sender = Identity.fromIdentityHash(senderId);
        try {
            switch (frame.kind()) {
                case ADVERTISE: {
                    // Somebody in range says a room exists. It becomes one deduplicated line in the
                    // list everybody sees; five members of one room say it five times and the list
                    // still has one line, with the newest name.
                    if (senderId.equals(self) || store.isBlocked(senderId)) {
                        return;
                    }
                    boolean fresh = directory.find(frame.room().value(), now) == null;
                    directory = directory.prune(now).with(frame, senderId, now);
                    if (fresh) {
                        addEvent("Room in range: " + frame.name());
                        notifyState();
                    }
                    return;
                }
                case WELCOME: {
                    // A personal welcome, with a notification on it. It grants nothing: the room was
                    // joinable from the list before this frame arrived, and it stays joinable if this
                    // phone declines. All it adds is that a person thought of you.
                    if (record == null) {
                        java.util.LinkedHashMap<Identity, GroupChat.Membership> members =
                                new java.util.LinkedHashMap<Identity, GroupChat.Membership>();
                        members.put(Identity.fromIdentityHash(self), GroupChat.Membership.INVITED);
                        members.put(sender, GroupChat.Membership.JOINED);
                        GroupChat chat = GroupChat.restore(frame.room(), GroupChat.Kind.ROOM,
                                frame.name(), members);
                        store.putRoom(new RoomRecord(chat, now, frame.stampMillis(), senderId));
                        addEvent(shortId(senderId) + " says " + chat.name() + " is open");
                        notifyState();
                        return;
                    }
                    if (record.chat().kind() != GroupChat.Kind.ROOM
                            || record.isMember(self) || record.isInvited(self)) {
                        return;
                    }
                    store.putRoom(record.withChat(record.chat().withInvite(
                            Identity.fromIdentityHash(self)), record.namedAtMillis())
                            .withInviter(senderId));
                    addEvent(shortId(senderId) + " welcomes you to " + record.title());
                    notifyState();
                    return;
                }
                case INVITE: {
                    if (record == null) {
                        java.util.LinkedHashMap<Identity, GroupChat.Membership> members =
                                new java.util.LinkedHashMap<Identity, GroupChat.Membership>();
                        members.put(Identity.fromIdentityHash(self), GroupChat.Membership.INVITED);
                        members.put(sender, GroupChat.Membership.JOINED);
                        GroupChat chat = GroupChat.restore(frame.room(), GroupChat.Kind.PRIVATE,
                                frame.name(), members);
                        store.putRoom(new RoomRecord(chat, now, frame.stampMillis(), senderId));
                        addEvent("Invited to " + chat.name());
                    } else if (record.isDeparted(self)) {
                        // Somebody is offering this room again after we left or were removed.
                        store.putRoom(record.withChat(record.chat().withInvite(
                                Identity.fromIdentityHash(self)), record.namedAtMillis())
                                .withInviter(senderId));
                        addEvent("Invited back to " + record.title());
                    } else {
                        addEvent("Ignored a repeat invitation to " + record.title());
                        return;
                    }
                    notifyState();
                    return;
                }
                case ACCEPT: {
                    if (record == null || !record.isMember(self) || !record.isInvited(senderId)) {
                        addEvent("Ignored an acceptance nobody asked for");
                        return;
                    }
                    GroupChat joined = record.chat().withJoin(sender);
                    store.clearInvite(record.id(), senderId);
                    store.putRoom(record.withChat(joined, record.namedAtMillis()));
                    if (joined.sealed()) {
                        // Only a private chat hands over a key. A room has none to hand over, and
                        // sending one would be a key nobody is expected to use.
                        handKeyToNewcomer(store.room(record.id()),
                                Identity.fromIdentityHash(senderId), now);
                    }
                    addEvent(shortId(senderId) + " joined " + joined.name());
                    RoomFrame announcement = RoomFrame.join(joined.id(), sender, now);
                    for (String member : record.joinedIds()) {
                        if (!member.equals(self) && !member.equals(senderId)) {
                            sendFrameTo(member, announcement, now);
                        }
                    }
                    notifyState();
                    return;
                }
                case JOIN: {
                    boolean channel = record != null
                            && record.chat().kind() == GroupChat.Kind.ROOM;
                    if (record == null || (!channel && !record.isMember(senderId))) {
                        addEvent("Ignored a join from outside the room");
                        return;
                    }
                    Identity member = frame.subject();
                    if (member.identityHash().equals(self)
                            || store.isBlocked(member.identityHash())
                            || record.isMember(member.identityHash())) {
                        return;
                    }
                    // In a room nobody needs to have been asked, so a join is a fact, not a request.
                    // In a private chat the invitation still has to exist, and it is what is checked.
                    GroupChat next = channel || record.isInvited(member.identityHash())
                            ? record.chat().withJoin(member)
                            : record.chat().withInvite(member).withJoin(member);
                    store.putRoom(record.withChat(next, record.namedAtMillis()));
                    addEvent(shortId(member.identityHash()) + " joined "
                            + next.name());
                    notifyState();
                    return;
                }
                case RENAME: {
                    if (record == null || !record.isMember(senderId)) {
                        addEvent("Ignored a rename from outside the room");
                        return;
                    }
                    if (frame.stampMillis() < record.namedAtMillis()) {
                        return;
                    }
                    GroupChat renamed = record.chat().withName(sender, frame.name());
                    store.putRoom(record.withChat(renamed, frame.stampMillis()));
                    addEvent("Room renamed: " + renamed.name());
                    notifyState();
                    return;
                }
                case DECLINE: {
                    if (record == null || !record.isInvited(senderId)) {
                        addEvent("Ignored a refusal nobody asked for");
                        return;
                    }
                    store.clearInvite(record.id(), senderId);
                    store.putRoom(record.withChat(record.chat().withLeave(sender),
                            record.namedAtMillis()));
                    addEvent(shortId(senderId) + " declined " + record.title());
                    notifyState();
                    return;
                }
                case LEAVE: {
                    if (record == null || !record.isMember(senderId)) {
                        addEvent("Ignored a departure from outside the room");
                        return;
                    }
                    store.clearInvite(record.id(), senderId);
                    store.putRoom(record.withChat(record.chat().withLeave(sender),
                            record.namedAtMillis()));
                    rotateKeyIfNeeded(record.id(), now);
                    addEvent(shortId(senderId) + " left " + record.title());
                    notifyState();
                    return;
                }
                case REVOKE: {
                    if (record == null || !record.isMember(senderId)) {
                        addEvent("Ignored a removal from outside the room");
                        return;
                    }
                    Identity subject = frame.subject();
                    store.putRoom(record.withChat(record.chat().withLeave(subject),
                            record.namedAtMillis()));
                    rotateKeyIfNeeded(record.id(), now);
                    if (subject.identityHash().equals(self)) {
                        addEvent("You were removed from " + record.title());
                    } else {
                        addEvent(shortId(subject.identityHash()) + " was removed from "
                                + record.title());
                    }
                    notifyState();
                    return;
                }
                default:
                    addEvent("Ignored a frame this build does not know");
            }
        } catch (IllegalStateException refused) {
            addEvent("Room frame refused: " + refused.getMessage());
        }
    }

    // ---- room keys ----
    //
    // A private room's key is minted by one phone and handed to the others inside an ordinary sealed
    // envelope, one per person. Who mints is decided by RoomKeyRing.rotatorOf — the joined member with
    // the lowest identity hash, computed from the room each phone already holds — so rotation needs no
    // negotiation and cannot happen twice. The rules for when are in RoomKeyRotation; this is the
    // plumbing that applies them.

    /**
     * The generations for a room, minting generation 0 when this phone is the one allowed to and the
     * room has none.
     *
     * <p>A room founded by this version always has a key. This exists for the room that arrives without
     * one: a phone restored from a 1.3.0 backup, or a room whose founding phone is gone before anybody
     * spoke in it. In both cases the rotator sets the key once and the room is sealed from then on; the
     * other members only read sealed lines once it reaches them.
     */
    private RoomKeyRing ensureRoomKey(String roomId) {
        RoomKeyRing ring = store.roomRing(roomId);
        if (ring != null) {
            return ring;
        }
        RoomRecord record = store.room(roomId);
        if (record == null || !record.isMember(vault.identityHash())) {
            return null;
        }
        Identity rotator = RoomKeyRing.rotatorOf(record.chat());
        if (rotator == null || !rotator.equals(vault.identity())) {
            return null;
        }
        long now = now();
        byte[] seed = new byte[RoomKey.KEY_BYTES];
        random.nextBytes(seed);
        RoomKeyRing minted = RoomKeyRing.founding(seed);
        store.putRoomRing(roomId, minted, RoomKeyRotation.stamp(record.chat()));
        int copies = handKeyToMembers(record, minted.current(), now);
        addEvent("Set the key for " + record.title() + " (" + copies + " copies)");
        return minted;
    }

    /**
     * Hands the current generation to somebody who just joined, and to nobody else: what came before
     * they arrived is not theirs to read, and giving them one generation is exactly that promise.
     */
    private void handKeyToNewcomer(RoomRecord record, Identity newcomer, long now) {
        if (record == null) {
            return;
        }
        RoomKeyRing ring = store.roomRing(record.id());
        if (ring == null) {
            addEvent("No key to hand " + shortId(newcomer.identityHash()) + " yet");
            return;
        }
        if (handKeyTo(record.groupId(), ring.current(), newcomer.identityHash(), now)) {
            handedKeyEpochs.put(record.id() + "|" + newcomer.identityHash(),
                    Integer.valueOf(ring.currentEpoch()));
            addEvent("Handed the key for " + record.title() + " to "
                    + shortId(newcomer.identityHash()));
        }
    }

    private boolean handKeyTo(GroupId room, RoomKey key, String peerId, long now) {
        return sendFrameTo(peerId, RoomKeyFrame.of(room, key).encode(), now);
    }

    /**
     * Hands the current generation to a member who slept through rotations.
     *
     * <p>A rotation only reaches the members who were in range at that moment. A member out of range
     * keeps the generation they had, which means they cannot read a word written since -- and their own
     * words are sealed under a key the rest of the room has moved past. Silence is not a departure, so
     * their place is intact; this is where it becomes usable again. Only joined members inside this
     * phone's own rooms are ever offered a key, once per generation, and a phone that left is never
     * offered one.
     */
    private void handKeysIfBehind(String peerId, long now) {
        for (RoomRecord record : store.rooms()) {
            RoomKeyRing ring = store.roomRing(record.id());
            if (ring == null) {
                continue;
            }
            String slot = record.id() + "|" + peerId;
            Integer recorded = handedKeyEpochs.get(slot);
            int lastHanded = recorded == null ? KeyCatchUp.NEVER_HANDED : recorded.intValue();
            if (!KeyCatchUp.shouldHand(ring, record, peerId, vault.identityHash(), lastHanded)) {
                continue;
            }
            RoomKey current = KeyCatchUp.keyToHand(ring);
            if (handKeyTo(record.groupId(), current, peerId, now)) {
                handedKeyEpochs.put(slot, Integer.valueOf(KeyCatchUp.epochHanded(ring)));
                addEvent("Handed the current key for " + record.title() + " to " + shortId(peerId));
            }
        }
    }

    /** Gives one generation to every other member. Returns how many phones it reached. */
    private int handKeyToMembers(RoomRecord record, RoomKey key, long now) {
        int sent = 0;
        for (String member : record.joinedIds()) {
            if (member.equals(vault.identityHash())) {
                continue;
            }
            if (handKeyTo(record.groupId(), key, member, now)) {
                sent++;
            }
        }
        return sent;
    }

    /**
     * Mints the next generation when, and only when, this phone is the rotator and the room has moved
     * since the current key was built. A departure is the reason; a join is a hand-over instead.
     *
     * <p>The new generation is independent of the old one, so a phone that leaves never has the
     * material for what comes after it, and the history it was part of stays readable on both sides.
     */
    private void rotateKeyIfNeeded(String roomId, long now) {
        RoomRecord record = store.room(roomId);
        if (record == null) {
            return;
        }
        RoomKeyRing ring = store.roomRing(roomId);
        if (!RoomKeyRotation.shouldRotateOnDeparture(record.chat(), vault.identity(), ring,
                store.roomKeyStamp(roomId))) {
            return;
        }
        byte[] seed = new byte[RoomKey.KEY_BYTES];
        random.nextBytes(seed);
        RoomKey next = RoomKey.fromMaterial(seed, ring.currentEpoch() + 1);
        store.putRoomRing(roomId, ring.accept(next), RoomKeyRotation.stamp(record.chat()));
        int copies = handKeyToMembers(record, next, now);
        // One-based on screen and in the log alike: epoch 0 is the first key a room ever had, and a
        // person reading "generation 1" in the members sheet must see the same number in the log.
        addEvent("Rotated the key for " + record.title() + " to generation " + (next.epoch() + 1)
                + " (" + copies + " copies)");
    }

    /**
     * Acts on a generation another member handed over. Only a member of that room may change its key,
     * and only a newer generation is adopted: an old frame is a duplicate or a replay, and going
     * backwards would unseal messages this phone already has.
     */
    private void handleKeyFrame(RoomKeyFrame frame, String senderId) {
        RoomRecord record = store.room(frame.room().value());
        if (record == null) {
            addEvent("Ignored a room key for a room this phone does not have");
            return;
        }
        if (!record.isMember(senderId)) {
            addEvent("Ignored a room key from outside " + record.title());
            return;
        }
        RoomKeyRing ring = store.roomRing(record.id());
        RoomKey key = frame.key();
        if (!RoomKeyRotation.isNextGeneration(ring, key)) {
            return;
        }
        RoomKeyRing next = ring == null
                ? RoomKeyRing.restore(java.util.Collections.<RoomKey>singletonList(key))
                : ring.accept(key);
        store.putRoomRing(record.id(), next, RoomKeyRotation.stamp(record.chat()));
        if (ring == null) {
            addEvent("Received the key for " + record.title());
        } else {
            addEvent("Key for " + record.title() + " is now generation " + (key.epoch() + 1));
        }
        // Anything that arrived before this key was held rather than dropped, and is now readable
        // without asking the other phone to send it again.
        List<MessageRecord> recovered = store.flushHeld(next, now());
        if (!recovered.isEmpty()) {
            addEvent("Read " + recovered.size() + (recovered.size() == 1 ? " message" : " messages")
                    + " in " + record.title() + " that had been waiting for this key");
        }
        notifyState();
    }

    /**
     * Which generation of a room's key this phone holds, or -1 when it holds none. Counting from one on
     * screen: "generation 1" is the first key a room ever had, which is the number a person expects.
     */
    public synchronized int roomKeyGeneration(String roomId) {
        RoomKeyRing ring = store.roomRing(roomId);
        return ring == null ? -1 : ring.currentEpoch();
    }

    private RoomRecord requireRoom(String roomId) {
        RoomRecord record = store.room(roomId);
        if (record == null) {
            throw new IllegalStateException("This room is not on this phone");
        }
        return record;
    }

    private void requireMembership(RoomRecord record, String message) {
        if (!record.isMember(vault.identityHash())) {
            throw new IllegalStateException(message);
        }
    }

    private boolean sendFrameTo(String peerId, RoomFrame frame, long now) {
        return sendFrameTo(peerId, frame.encode(), now);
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
        if (!message.inRoom()) {
            return null;
        }
        RoomRecord room = store.room(message.roomId());
        return room == null ? null : room.title();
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
     * A message id: 32 hexadecimal characters from the envelope's own id, 64 from older builds, or a
     * UUID from a store that mints them.
     *
     * <p>Receipts name the message they confirm, so checking that name against the identity rule
     * rejected every receipt this app produced: the frame was thrown out as malformed and a sender
     * never learned its message had arrived. Both forms are accepted, because a store written by an
     * older release still holds the older ones.
     */
    private static boolean validMessageId(String id) {
        return id != null && (id.matches("[0-9a-f]{32}")
                || id.matches("[0-9a-f]{64}")
                || id.matches("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"));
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

    /** One photo on its way out: the pieces, and how many have been handed to the store. */
    private static final class PhotoOut {
        final String digest;
        final List<PhotoChunk> chunks;
        int next;

        PhotoOut(String digest, List<PhotoChunk> chunks) {
            this.digest = digest;
            this.chunks = chunks;
        }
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
