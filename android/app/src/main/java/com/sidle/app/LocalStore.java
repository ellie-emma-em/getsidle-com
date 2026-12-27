package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.sidle.protocol.core.AffinityGroup;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.HistoryMerge;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.PhotoChunk;
import com.sidle.protocol.core.PhotoIndex;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.PhotoRequest;
import com.sidle.protocol.core.PrivateMessage;
import com.sidle.protocol.core.Profile;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomFrame;
import com.sidle.protocol.core.RoomLine;
import com.sidle.protocol.core.RoomRecord;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * App-private persistence. The whole state blob is encrypted with the Android Keystore wrap key,
 * so chat text, interests, and pending ciphertext envelopes are not stored in clear text.
 */
public final class LocalStore {
    private static final String PREFS = "sidle.state";
    private static final String BLOB = "state.blob";
    private static final int MAX_ENVELOPES = 160;
    /** Encoded queue bytes, including each hop-count prefix. Bounds memory as well as item count. */
    private static final int MAX_ENVELOPE_BYTES = 512 * 1024;
    private static final int MAX_SEEN = 1200;
    /** How long an acknowledgement keeps being repeated, in case the first exchange failed. */
    private static final long ACK_LIFETIME_MILLIS = 120_000L;
    private static final int MAX_PENDING_ACKS = 512;
    /** The longest receipt frame this phone will restore from its own encrypted state. */
    private static final int MAX_ACK_BYTES = 512;
    /** How many local groups are worth keeping; beyond this the list stops being a shortlist. */
    private static final int MAX_GROUPS = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SharedPreferences preferences;
    private final IdentityVault vault;
    private final LinkedHashMap<String, PeerProfile> profiles = new LinkedHashMap<String, PeerProfile>();
    private final LinkedHashSet<String> interests = new LinkedHashSet<String>();
    private final ArrayList<MessageRecord> messages = new ArrayList<MessageRecord>();
    private final LinkedHashMap<String, String> envelopes = new LinkedHashMap<String, String>();
    /**
     * Envelope and room-line ids this phone has already handled, oldest first, each with the exact
     * bytes accepted under it: a digest of the whole signed wire form, or empty when this phone
     * cannot say which bytes earned the id.
     *
     * <p>An id alone is not enough to answer for. The id is chosen by the sender, so the same sender
     * can sign a second, different envelope under an id this phone has already recorded. Without the
     * binding, a repeat would earn a receipt for words this phone never opened; with it, only the
     * envelope that was actually accepted can be confirmed twice, and anything else fails closed.
     */
    private final LinkedHashMap<String, String> seenEnvelopes = new LinkedHashMap<String, String>();
    /** Receipts this node has to repeat, keyed by wire id, with the first time each was owed. */
    private final LinkedHashMap<String, PendingAck> acknowledgements =
            new LinkedHashMap<String, PendingAck>();
    /** Private rooms, oldest first. The open room is not stored: it is the mesh itself. */
    private final LinkedHashMap<String, RoomRecord> rooms = new LinkedHashMap<String, RoomRecord>();
    /** Phones refused at the door. Blocking is local: the other side is never told. */
    private final LinkedHashSet<String> blockedIds = new LinkedHashSet<String>();
    /** Members whose lines are hidden inside one room: room id to identities. */
    private final LinkedHashMap<String, LinkedHashSet<String>> hidden =
            new LinkedHashMap<String, LinkedHashSet<String>>();
    /** When each outstanding invitation was sent, keyed "room|peer", so it can expire. */
    private final LinkedHashMap<String, Long> inviteTimes = new LinkedHashMap<String, Long>();
    /** Room lines this phone still owes the air, by message id, with the instant to offer them. */
    private final LinkedHashMap<String, Held> broadcasts = new LinkedHashMap<String, Held>();
    /** How many unsent room lines this phone keeps before the oldest is let go. */
    private static final int MAX_BROADCASTS = 96;
    /** Encoded room-line bytes; both queues use the same bounded storage budget. */
    private static final int MAX_BROADCAST_BYTES = 512 * 1024;
    /** This phone's own signed profile frame, and when the name was set. Empty until a name is chosen. */
    private String myProfile = "";
    private long myProfileAtMillis = 0L;
    /**
     * Which portraits this phone holds, by digest, with the size and instants the sheet needs.
     *
     * <p>The bytes live as files named after their own hash; this is only the index of them, kept encrypted
     * with everything else so a backup carries what a person would expect a backup to carry.
     */
    private final PhotoIndex photos = new PhotoIndex();
    /**
     * Groups of people this phone put together itself, by id.
     *
     * <p>A group is local: it is never announced, never published and never travels. It exists so that
     * inviting eight people to a room is one action rather than eight, and so that a person can see who
     * they would be inviting before anything is sent.
     */
    private final LinkedHashMap<String, AffinityGroup> groups =
            new LinkedHashMap<String, AffinityGroup>();

    public LocalStore(Context context, IdentityVault vault) {
        this(context, vault, "");
    }

    /**
     * The same store under a name of its own.
     *
     * <p>Production passes {@code ""} and keeps {@code sidle.state}; the self-test passes one
     * name per simulated phone so two controllers can hold different chats, different photos and
     * different groups without one overwriting the other.
     */
    public LocalStore(Context context, IdentityVault vault, String namespace) {
        String suffix = namespace == null || namespace.isEmpty() ? "" : "." + namespace;
        this.preferences = context.getApplicationContext()
                .getSharedPreferences(PREFS + suffix, Context.MODE_PRIVATE);
        this.vault = vault;
        load();
    }

    public synchronized Set<String> interests() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(interests));
    }

    public synchronized void addInterest(String key) {
        String normalized = key == null ? "" : key.trim();
        if (normalized.isEmpty()) {
            return;
        }
        if (normalized.length() > 40) {
            normalized = normalized.substring(0, 40);
        }
        if (interests.size() >= 12) {
            throw new IllegalStateException("You can choose up to 12 interests");
        }
        if (interests.add(normalized)) {
            save();
        }
    }

    public synchronized void removeInterest(String key) {
        if (interests.remove(key)) {
            save();
        }
    }

    public synchronized Collection<PeerProfile> profiles() {
        return Collections.unmodifiableList(new ArrayList<PeerProfile>(profiles.values()));
    }

    public synchronized PeerProfile profile(String identityHash) {
        return profiles.get(identityHash);
    }

    // ---- portraits ----

    /** The digests of every portrait this phone holds, which is what a sheet asks before offering a fetch. */
    public synchronized Set<String> photoDigests() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(photos.digests()));
    }

    public synchronized boolean hasPhoto(String digest) {
        return digest != null && photos.contains(digest);
    }

    /**
     * Records a portrait this phone now holds, and names the digests it had to let go of.
     *
     * <p>The index is bounded in count and in bytes, so keeping a new photo can evict an old one. The
     * caller deletes the files those digests named: the index is the list of what this phone claims to
     * hold, and a claim without a file is worse than no claim at all.
     */
    public synchronized List<String> rememberPhoto(String digest, int byteLength, long nowMillis) {
        List<String> evicted = photos.put(PhotoMeta.requireDigest(digest), byteLength, nowMillis);
        save();
        return evicted;
    }

    /** Marks a photo as just used, so the oldest untouched one is the one evicted next. */
    public synchronized boolean touchPhoto(String digest, long nowMillis) {
        if (digest == null || !photos.touch(digest, nowMillis)) {
            return false;
        }
        save();
        return true;
    }

    /** Forgets one photo and answers with its digest, or null when this phone did not hold it. */
    public synchronized String forgetPhoto(String digest) {
        if (digest == null) {
            return null;
        }
        String removed = photos.remove(digest);
        if (removed != null) {
            save();
        }
        return removed;
    }

    // ---- groups ----

    public synchronized List<AffinityGroup> groups() {
        return Collections.unmodifiableList(new ArrayList<AffinityGroup>(groups.values()));
    }

    public synchronized AffinityGroup group(String id) {
        return id == null ? null : groups.get(id);
    }

    /**
     * Keeps one group, under its id.
     *
     * <p>Two groups may share a name: the id is what a member list belongs to, and renaming a group to a
     * name another one already has must not silently merge the two lists. The screen is where a repeated
     * name is worth pointing out, because only the person knows whether it is the same people.
     */
    public synchronized void putGroup(AffinityGroup group) {
        if (group == null) {
            throw new NullPointerException("A group is required");
        }
        if (!groups.containsKey(group.id()) && groups.size() >= MAX_GROUPS) {
            throw new IllegalStateException("You can keep up to " + MAX_GROUPS + " groups");
        }
        groups.put(group.id(), group);
        save();
    }

    public synchronized boolean removeGroup(String id) {
        if (id == null || groups.remove(id) == null) {
            return false;
        }
        save();
        return true;
    }

    public synchronized void upsertProfile(PeerProfile incoming) {
        if (incoming == null) {
            return;
        }
        if (incoming.hasHybridKey() && !HybridCapability.verifies(incoming)) {
            throw new IllegalArgumentException("The peer hybrid key is not authenticated");
        }
        PeerProfile previous = profiles.get(incoming.identityHash());
        byte[] kemKey = incoming.kemPublicKey();
        long kemGeneration = incoming.kemGeneration();
        String kemSignature = incoming.kemSignature();
        if (previous != null && previous.hasHybridKey()) {
            if (!incoming.hasHybridKey() || incoming.kemGeneration() < previous.kemGeneration()) {
                kemKey = previous.kemPublicKey();
                kemGeneration = previous.kemGeneration();
                kemSignature = previous.kemSignature();
            } else if (incoming.kemGeneration() == previous.kemGeneration()
                    && !java.util.Arrays.equals(kemKey, previous.kemPublicKey())) {
                throw new IllegalArgumentException("Conflicting hybrid keys at one generation");
            }
        }
        String username = incoming.username();
        String photoDigest = incoming.photoDigest();
        long profileAt = incoming.profileAtMillis();
        if (previous != null && username.isEmpty()) {
            username = previous.username();
            photoDigest = previous.photoDigest();
            profileAt = previous.profileAtMillis();
        }
        byte[] publicKey = incoming.hasPublicKey() ? incoming.publicKey()
                : previous == null ? null : previous.publicKey();
        Set<String> peerInterests = incoming.interests().isEmpty() && previous != null
                ? previous.interests() : incoming.interests();
        PeerProfile profile = new PeerProfile(incoming.identityHash(), publicKey, peerInterests,
                incoming.observedAtMillis(), incoming.lastSeenMillis(), incoming.distanceBucket(),
                incoming.direct(), username, photoDigest, profileAt,
                kemKey, kemGeneration, kemSignature);
        profiles.put(profile.identityHash(), profile);
        pruneProfiles();
        save();
    }

    public synchronized List<MessageRecord> messagesWith(String peerId) {
        ArrayList<MessageRecord> result = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (!message.inRoom() && message.peerId().equals(peerId)) {
                result.add(message);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** The transcript of one room, markers and all, in the order things happened. */
    public synchronized List<MessageRecord> messagesIn(String roomId) {
        ArrayList<MessageRecord> result = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (message.inRoom() && message.roomId().equals(roomId)
                    && !hiddenFrom(roomId, message.peerId())) {
                result.add(message);
            }
        }
        return Collections.unmodifiableList(result);
    }

    public synchronized MessageRecord latestInRoom(String roomId) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            if (message.inRoom() && message.roomId().equals(roomId)
                    && !hiddenFrom(roomId, message.peerId())) {
                return message;
            }
        }
        return null;
    }

    /** Receipt frames still worth repeating, oldest first. Expired ones are dropped. */
    public synchronized List<String> takeAcknowledgements(long nowMillis, int maximum) {
        ArrayList<String> result = new ArrayList<String>();
        ArrayList<String> expired = new ArrayList<String>();
        for (Map.Entry<String, PendingAck> entry : acknowledgements.entrySet()) {
            long age = nowMillis - entry.getValue().firstSeenMillis;
            if (age > ACK_LIFETIME_MILLIS || age < 0L) {
                expired.add(entry.getKey());
                continue;
            }
            if (result.size() < maximum) {
                result.add(entry.getValue().frame);
            }
        }
        if (!expired.isEmpty()) {
            for (String id : expired) {
                acknowledgements.remove(id);
            }
            // Expiry is a state change too. Otherwise a restart resurrects every expired receipt.
            save();
        }
        return result;
    }

    public synchronized MessageRecord latestMessageWith(String peerId) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            if (!message.inRoom() && message.peerId().equals(peerId)) {
                return message;
            }
        }
        return null;
    }

    // ---- private rooms ----

    public synchronized List<RoomRecord> rooms() {
        return new ArrayList<RoomRecord>(rooms.values());
    }

    public synchronized RoomRecord room(String roomId) {
        return roomId == null ? null : rooms.get(roomId);
    }

    /**
     * Stores a room and persists immediately. Membership is a decision that must survive the app
     * being closed a moment later, so there is no deferred save here.
     */
    public synchronized void putRoom(RoomRecord record) {
        if (record == null) {
            throw new NullPointerException("Room must not be null");
        }
        if (record.chat().kind() == GroupChat.Kind.PRIVATE
                && (record.joinedIds().size() != GroupChat.PRIVATE_CHAT_SIZE
                || !record.isMember(vault.identityHash()))) {
            // Receipts repeat while an envelope repeats. Ending either side's private membership
            // must therefore retire the receipts already owed, not merely reject future openings.
            for (MessageRecord message : messages) {
                if (message.incoming() && record.id().equals(message.roomId())) {
                    acknowledgements.remove(message.id());
                }
            }
        }
        rooms.put(record.id(), record);
        save();
    }

    // ---- visibility: block, hide, invite age ----

    public synchronized Set<String> blocked() {
        return Collections.unmodifiableSet(new LinkedHashSet<String>(blockedIds));
    }

    public synchronized boolean isBlocked(String identityHash) {
        return identityHash != null && blockedIds.contains(identityHash);
    }

    /**
     * Blocks or unblocks one phone. A blocked phone's envelopes are not opened, not stored and not
     * acknowledged, so nothing it says can reach the transcript; the relay copies it addressed to
     * others still pass through, because blocking is about what this phone reads, not about
     * cutting a third party's connection.
     */
    public synchronized boolean setBlocked(String identityHash, boolean blocked) {
        if (identityHash == null || identityHash.isEmpty()) {
            return false;
        }
        boolean changed = blocked ? blockedIds.add(identityHash) : blockedIds.remove(identityHash);
        if (changed) {
            save();
        }
        return changed;
    }

    public synchronized Set<String> hiddenIn(String roomId) {
        LinkedHashSet<String> ids = hidden.get(roomId);
        return ids == null ? Collections.<String>emptySet()
                : Collections.unmodifiableSet(new LinkedHashSet<String>(ids));
    }

    public synchronized boolean hideInRoom(String roomId, String identityHash) {
        if (roomId == null || identityHash == null) {
            return false;
        }
        LinkedHashSet<String> ids = hidden.get(roomId);
        if (ids == null) {
            ids = new LinkedHashSet<String>();
            hidden.put(roomId, ids);
        }
        if (!ids.add(identityHash)) {
            return false;
        }
        save();
        return true;
    }

    public synchronized boolean unhideInRoom(String roomId, String identityHash) {
        LinkedHashSet<String> ids = hidden.get(roomId);
        if (ids == null || !ids.remove(identityHash)) {
            return false;
        }
        if (ids.isEmpty()) {
            hidden.remove(roomId);
        }
        save();
        return true;
    }

    /** A line is hidden when the member who wrote it was hidden in that room. */
    private boolean hiddenFrom(String roomId, String senderId) {
        LinkedHashSet<String> ids = hidden.get(roomId);
        return ids != null && ids.contains(senderId);
    }

    public synchronized long inviteSentAt(String roomId, String peerId) {
        Long sentAt = inviteTimes.get(roomId + "|" + peerId);
        return sentAt == null ? 0L : sentAt.longValue();
    }

    public synchronized void markInvited(String roomId, String peerId, long nowMillis) {
        inviteTimes.put(roomId + "|" + peerId, Long.valueOf(nowMillis));
        save();
    }

    public synchronized void clearInvite(String roomId, String peerId) {
        if (inviteTimes.remove(roomId + "|" + peerId) != null) {
            save();
        }
    }

    /**
     * Says something in a room: one line, signed by this phone, offered to whoever hears it.
     *
     * <p>A room has no key at any size, so there is no copy per member and no audience list. One
     * line goes out, and the mesh carries it as far as it goes: any phone that hears it may pass it
     * on, member or not, because carrying a message and being allowed to read it are different
     * questions. What keeps that safe is the signature — a relay can drop the line but cannot alter
     * a character of it, and a reader who cannot check the author refuses it.
     */
    public synchronized MessageRecord sendRoomLine(String roomIdHex, String text, long nowMillis) {
        GroupId room;
        try {
            room = GroupId.of(roomIdHex);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("This room id is not valid", invalid);
        }
        RoomRecord existing = rooms.get(room.value());
        if (existing != null && existing.chat().kind() == GroupChat.Kind.PRIVATE) {
            throw new IllegalStateException("Private-chat bodies must use a sealed envelope");
        }
        String id = randomId();
        RoomLine draft = RoomLine.draft(room, id, vault.identityHash(), nowMillis, text);
        RoomLine line = draft.withSignature(CryptoBox.sign(draft.signedBytes(), vault));
        markSeen(id);
        holdBroadcast(line, nowMillis + FloodPolicy.jitterMillis(id));
        MessageRecord record = new MessageRecord(id, "", MessageRecord.DIRECTION_OUT, line.body(),
                nowMillis, MessageRecord.STATE_QUEUED, roomIdHex);
        messages.add(record);
        trimMessages();
        save();
        return record;
    }

    /**
     * Handles a room line heard from anybody.
     *
     * <p>The order below is the whole rule: a blocked author is silence, a line already seen is a
     * repeat, and a line whose signature does not match its words is refused outright — not stored,
     * not shown, not passed on. Without a verified author key the line is likewise neither displayed
     * nor relayed. Only then does it matter whether this phone is in the room: a member keeps the
     * words, while a non-member with a verified author may still carry an open-room line.
     */
    public synchronized Received receiveRoomLine(RoomLine line, long nowMillis) {
        String id = line.messageId();
        String author = line.author();
        if (blockedIds.contains(author)) {
            return Received.blocked(author);
        }
        if (seenEnvelopes.containsKey(id)) {
            return Received.duplicate(author);
        }
        PeerProfile profile = profiles.get(author);
        boolean knownAuthor = profile != null && profile.hasPublicKey();
        if (knownAuthor
                && !CryptoBox.verify(line.signedBytes(), line.signature(), profile.publicKey())) {
            // A key is held and the signature does not fit it: that is a forgery, and a forgery is
            // amplified by nobody.
            return Received.forged(author);
        }
        if (!knownAuthor) {
            return Received.stranger(author, false);
        }
        if (!FloodPolicy.withinLifetime(line.createdMillis(), nowMillis)) {
            return Received.stale(author);
        }
        RoomRecord localRoom = rooms.get(line.room().value());
        if (localRoom != null && localRoom.chat().kind() == GroupChat.Kind.PRIVATE) {
            return Received.forged(author);
        }
        markSeen(id);
        boolean carried = FloodPolicy.shouldForward(false, line.ttl(), line.createdMillis(), nowMillis)
                && holdBroadcast(line.withTtl(FloodPolicy.nextTtl(line.ttl())),
                        nowMillis + FloodPolicy.jitterMillis(id));
        if (!rooms.containsKey(line.room().value())
                && !OpenRoom.id().value().equals(line.room().value())) {
            // Not this phone's conversation: it carries the line and keeps nothing.
            save();
            return Received.foreign(author, carried);
        }
        MessageRecord stored = new MessageRecord(id, author, MessageRecord.DIRECTION_IN,
                line.body(), line.createdMillis(), MessageRecord.STATE_RECEIVED,
                line.room().value());
        messages.add(stored);
        trimMessages();
        pruneProfiles();
        acknowledgements.put(id, new PendingAck(CryptoBox.receiptFrame(id, vault), nowMillis));
        capAcknowledgements();
        save();
        return Received.message(author, stored);
    }

    /**
     * The room lines this phone owes the air, oldest offer first.
     *
     * <p>A line may be offered on later cycles until a receipt retires it or it expires, so the queue
     * holds what has not been acknowledged rather than what has been said. Expired and unreadable
     * entries are removed and persisted here as well.
     */
    public synchronized List<String> pendingBroadcasts(long nowMillis, int max) {
        ArrayList<String> frames = new ArrayList<String>();
        boolean changed = false;
        Iterator<Map.Entry<String, Held>> entries = broadcasts.entrySet().iterator();
        while (entries.hasNext()) {
            Map.Entry<String, Held> entry = entries.next();
            Held held = entry.getValue();
            RoomLine line;
            try {
                line = RoomLine.decode(held.line);
            } catch (IllegalArgumentException malformed) {
                entries.remove();
                changed = true;
                continue;
            }
            if (!FloodPolicy.withinLifetime(line.createdMillis(), nowMillis)
                    || line.ttl() <= 0) {
                entries.remove();
                changed = true;
                continue;
            }
            if (frames.size() < max && held.offerAtMillis <= nowMillis) {
                frames.add(held.line);
            }
        }
        if (changed) {
            save();
        }
        return frames;
    }

    /** How many room lines are still owed the air. */
    public synchronized int broadcastCount() {
        return broadcasts.size();
    }

    /**
     * True when this phone still holds something worth offering right now.
     *
     * <p>Counting is not the question a radio asks. A queue can be full of entries that have run
     * out of forwards or out of lifetime, and dialling for those would spend battery on work that
     * {@link #pendingEnvelopes} and {@link #pendingBroadcasts} are about to discard.
     */
    public synchronized boolean hasPendingWork(long nowMillis) {
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            try {
                Envelope envelope = Envelope.fromWire(wireOf(entry.getValue()));
                if (ttlOf(entry.getValue()) > 0 && FloodPolicy.withinLifetime(
                        envelope.createdAtMillis(), envelope.expiresAtMillis(), nowMillis)) {
                    return true;
                }
            } catch (RuntimeException unreadable) {
                // An entry that no longer decodes is not work; the next scan drops it.
            }
        }
        for (Map.Entry<String, Held> entry : broadcasts.entrySet()) {
            try {
                RoomLine line = RoomLine.decode(entry.getValue().line);
                if (line.ttl() > 0 && FloodPolicy.withinLifetime(line.createdMillis(), nowMillis)) {
                    return true;
                }
            } catch (RuntimeException unreadable) {
                // Same again: an unreadable line is not a reason to dial.
            }
        }
        return false;
    }

    /** Stops offering a line, because somebody confirmed it. */
    public synchronized boolean dropBroadcast(String messageId) {
        if (messageId == null || broadcasts.remove(messageId) == null) {
            return false;
        }
        save();
        return true;
    }

    private boolean holdBroadcast(RoomLine line, long offerAtMillis) {
        if (line.ttl() <= 0) {
            return false;
        }
        String encoded = line.encode();
        if (encodedBytes(encoded) > MAX_BROADCAST_BYTES) {
            return false;
        }
        broadcasts.put(line.messageId(), new Held(encoded, offerAtMillis));
        capBroadcasts();
        return broadcasts.containsKey(line.messageId());
    }

    /**
     * Keeps the newest lines within both the item and byte budgets. A queue that grows without
     * bound is a phone that slowly stops working; the oldest unsent line is evicted first.
     */
    private boolean capBroadcasts() {
        boolean changed = false;
        long bytes = 0L;
        for (Held held : broadcasts.values()) {
            bytes += encodedBytes(held.line);
        }
        Iterator<Map.Entry<String, Held>> entries = broadcasts.entrySet().iterator();
        while ((broadcasts.size() > MAX_BROADCASTS || bytes > MAX_BROADCAST_BYTES)
                && entries.hasNext()) {
            Map.Entry<String, Held> oldest = entries.next();
            bytes -= encodedBytes(oldest.getValue().line);
            entries.remove();
            changed = true;
        }
        return changed;
    }

    /** This phone's own signed profile frame, or empty when no name has been chosen. */
    public synchronized String myProfile() {
        return myProfile;
    }

    /**
     * Records this phone's own signed profile, so the next launch can publish it again without asking
     * the keystore to sign a second time. The frame carries its own signature; nothing here re-derives it.
     */
    public synchronized void putMyProfile(String frame, long atMillis) {
        myProfile = frame == null ? "" : frame;
        myProfileAtMillis = atMillis < 0L ? 0L : atMillis;
        save();
    }

    /** When this phone last signed a profile, so the next one can be made newer rather than equal. */
    public synchronized long myProfileAtMillis() {
        return myProfileAtMillis;
    }

    /**
     * Sends one membership frame to one peer, sealed in the ordinary way.
     *
     * <p>A frame is not a message: it is not stored in the transcript, but it is acknowledged like
     * one, because the sender needs to know the invitation arrived before wondering why nobody
     * answered. Returns the wire id, or null when this phone holds no key for that peer yet — which
     * is the honest condition for "I cannot address you until we have met".
     */
    public synchronized String sendFrame(String peerId, String plaintext, long nowMillis) {
        if (peerId == null || plaintext == null || plaintext.isEmpty()) {
            return null;
        }
        PeerProfile profile = profiles.get(peerId);
        if (profile == null || !profile.hasPublicKey()
                || !profile.hasHybridKey() || !HybridCapability.verifies(profile)) {
            return null;
        }
        Envelope envelope = CryptoBox.seal(plaintext, profile.publicKey(),
                profile.kemPublicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopes.containsKey(id)) {
            return null;
        }
        if (!enqueue(envelope, nowMillis)) {
            return null;
        }
        markSeen(id);
        save();
        return id;
    }

    public synchronized String sendMessage(String peerId, String text, long nowMillis) {
        PeerProfile profile = profiles.get(peerId);
        if (profile == null || !profile.hasPublicKey()) {
            throw new IllegalStateException("This peer has not shared a public key yet");
        }
        if (!profile.hasHybridKey() || !HybridCapability.verifies(profile)) {
            throw new IllegalStateException("Waiting for this peer's signed hybrid encryption key");
        }
        Envelope envelope = CryptoBox.sealDirect(text.trim(), profile.publicKey(),
                profile.kemPublicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopes.containsKey(id)) {
            throw new IllegalStateException("Message identifier collision");
        }
        if (!enqueue(envelope, nowMillis)) {
            throw new IllegalStateException("This message is too old or too large to queue");
        }
        markSeen(id);
        messages.add(new MessageRecord(id, peerId, MessageRecord.DIRECTION_OUT,
                text.trim(), nowMillis, MessageRecord.STATE_QUEUED));
        trimMessages();
        save();
        return id;
    }

    /** Sends a two-person private body only as authenticated hybrid ciphertext, never as B|. */
    public synchronized MessageRecord sendPrivateMessage(String roomId, String text, long nowMillis) {
        RoomRecord room = rooms.get(roomId);
        String self = vault.identityHash();
        if (room == null || room.chat().kind() != GroupChat.Kind.PRIVATE
                || !room.isMember(self) || room.joinedIds().size() != GroupChat.PRIVATE_CHAT_SIZE) {
            throw new IllegalStateException("Both people must accept this private chat before sending");
        }
        String recipient = null;
        for (String member : room.joinedIds()) {
            if (!self.equals(member)) {
                recipient = member;
            }
        }
        if (recipient == null) {
            throw new IllegalStateException("The private-chat recipient is not a joined member");
        }
        PeerProfile profile = profiles.get(recipient);
        if (profile == null || !profile.hasPublicKey()
                || !profile.hasHybridKey() || !HybridCapability.verifies(profile)) {
            throw new IllegalStateException("Waiting for the recipient's signed hybrid encryption key");
        }
        String body = PrivateMessage.encode(roomId, text.trim());
        Envelope envelope = CryptoBox.seal(body, profile.publicKey(), profile.kemPublicKey(),
                vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopes.containsKey(id) || !enqueue(envelope, nowMillis)) {
            throw new IllegalStateException("This private message could not be queued");
        }
        markSeen(id);
        MessageRecord record = new MessageRecord(id, recipient, MessageRecord.DIRECTION_OUT,
                text.trim(), nowMillis, MessageRecord.STATE_QUEUED, roomId);
        messages.add(record);
        trimMessages();
        save();
        return record;
    }

    /** Stops locally queued private bodies for an ended membership incarnation. */
    public synchronized void purgePrivateQueue(String roomId) {
        boolean changed = false;
        for (MessageRecord message : messages) {
            if (message.inRoom() && roomId.equals(message.roomId())
                    && MessageRecord.DIRECTION_OUT.equals(message.direction())
                    && MessageRecord.STATE_QUEUED.equals(message.state())) {
                changed = discardQueued(message.id()) || changed;
            }
        }
        if (changed) {
            save();
        }
    }

    /** A marker this phone wrote about somebody's presence: no envelope, no sender, no receipt. */
    public synchronized void addSystemLine(String roomIdHex, String text, long atMillis) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        messages.add(new MessageRecord(randomId(), "", MessageRecord.DIRECTION_SYS,
                text.trim(), atMillis, MessageRecord.STATE_RECEIVED, roomIdHex));
        trimMessages();
        save();
    }

    /**
     * Applies one receipt after the controller has verified its signature and the acker's key.
     *
     * <p>A receipt is a claim to be someone this message was for. A sealed private message is for
     * one person, so only that person's receipt counts. A named room proves membership, so only a
     * joined member counts. The open room has no membership to check, so the only thing that can be
     * asked is whether the acker was here when the message was sent: presence is passed in as the
     * watch the controller held before it accepted the receipt, which is why replayed or invented
     * receipts from strangers cannot retire a broadcast.
     *
     * @return true when stored state changed; repeated or misattributed receipts return false
     */
    public synchronized boolean applyReceipt(String wireId, String ackerId, RangeWatch watch,
                                             long nowMillis) {
        if (wireId == null || wireId.isEmpty() || ackerId == null || ackerId.isEmpty()) {
            return false;
        }
        boolean changed = false;
        for (int i = 0; i < messages.size(); i++) {
            MessageRecord message = messages.get(i);
            if (message.incoming() || message.system() || !wireId.equals(message.id())) {
                continue;
            }
            if (message.inRoom()) {
                RoomRecord room = rooms.get(message.roomId());
                boolean privateRecipient = room != null
                        && room.chat().kind() == GroupChat.Kind.PRIVATE
                        && ackerId.equals(message.peerId());
                boolean namedMember = room != null && room.chat().kind() == GroupChat.Kind.ROOM
                        && room.joinedIds().contains(ackerId);
                boolean openParticipant = OpenRoom.id().value().equals(message.roomId())
                        && wasReachable(watch, ackerId, nowMillis);
                if (!privateRecipient && !namedMember && !openParticipant) {
                    continue;
                }
                if (!MessageRecord.STATE_DELIVERED.equals(message.state())) {
                    messages.set(i, message.withState(MessageRecord.STATE_DELIVERED));
                    changed = true;
                }
                if (room == null || room.chat().kind() != GroupChat.Kind.PRIVATE) {
                    changed = broadcasts.remove(wireId) != null || changed;
                }
            } else if (ackerId.equals(message.peerId())
                    && !MessageRecord.STATE_DELIVERED.equals(message.state())) {
                messages.set(i, message.withState(MessageRecord.STATE_DELIVERED));
                changed = true;
            }
        }
        String stored = envelopes.get(wireId);
        if (stored != null) {
            try {
                Envelope envelope = Envelope.fromWire(wireOf(stored));
                if (ackerId.equals(envelope.recipientIdHex())) {
                    envelopes.remove(wireId);
                    changed = true;
                }
            } catch (IllegalArgumentException malformed) {
                // A damaged queue entry must not make an otherwise valid receipt crash the phone.
            }
        }
        if (changed) {
            save();
        }
        return changed;
    }

    /**
     * Whether the open room can credit this acker with having been there.
     *
     * <p>A malformed identity hash is not a participant, and neither is somebody this phone has no
     * contact with. Presence is the only evidence the open room has, since by design it has no
     * roster to consult.
     */
    private static boolean wasReachable(RangeWatch watch, String ackerId, long nowMillis) {
        if (watch == null) {
            return false;
        }
        try {
            return watch.isReachable(Identity.fromIdentityHash(ackerId), nowMillis);
        } catch (RuntimeException malformed) {
            return false;
        }
    }

    /**
     * Handles a decrypted or relayed envelope. Envelopes addressed to another identity are
     * stored as opaque ciphertext for forwarding.
     *
     * <p>An envelope opened here can contain an ordinary message, a signed profile, a photo frame,
     * or a membership frame. Membership and photo frames are returned rather than acted on,
     * because their meaning depends on controller state. Room lines use their own signed broadcast
     * form and are handled by {@link #receiveRoomLine(RoomLine, long)}, never nested in a DM.
     */
    public synchronized Received receiveEnvelope(Envelope envelope, long nowMillis, int ttlRemaining)
            throws CryptoBox.CryptoException {
        String id = envelope.messageIdHex();
        if (!CryptoBox.verifyForRelay(envelope, nowMillis)) {
            return Received.forged(envelope.senderIdHex());
        }
        if (envelope.recipientIdHex().equals(vault.identityHash())
                && blockedIds.contains(envelope.senderIdHex())) {
            // Refused at the door: not decrypted, not stored, not acknowledged. Silence is the only
            // answer a blocked phone gets, and it is indistinguishable from a phone out of range.
            return Received.blocked(envelope.senderIdHex());
        }
        if (seenEnvelopes.containsKey(id)) {
            // An id is chosen by the sender, so an id already on record proves only that this phone
            // saw *that* id once. A receipt can only answer for the exact bytes that were accepted
            // here: re-signing the same id over different ciphertext would otherwise turn a repeat
            // into a voucher for words this phone never opened. An id recorded without a binding,
            // as older builds wrote them, cannot be tied to anything and therefore earns nothing.
            String bound = seenEnvelopes.get(id);
            boolean sameEnvelope = bound != null && !bound.isEmpty()
                    && bound.equals(fingerprintOf(envelope));
            if (sameEnvelope && envelope.recipientIdHex().equals(vault.identityHash())) {
                MessageRecord previousMessage = messageById(id);
                if (previousMessage != null && previousMessage.incoming() && previousMessage.inRoom()) {
                    RoomRecord currentRoom = rooms.get(previousMessage.roomId());
                    if (currentRoom == null
                            || currentRoom.chat().kind() == GroupChat.Kind.PRIVATE) {
                        // A delayed private-body repeat must not resurrect a receipt after either
                        // person has left. The transcript may remain, but membership is checked now.
                        requirePrivateMembership(currentRoom, envelope.senderIdHex());
                    }
                }
                // The sender is still offering the envelope this phone already accepted, which means
                // the receipt it owes has not arrived yet: a receipt is worth repeating for as long
                // as the message is worth repeating, and a lost one therefore heals itself.
                rememberAck(id, nowMillis);
                capAcknowledgements();
            }
            return Received.duplicate(envelope.senderIdHex());
        }
        if (!envelope.recipientIdHex().equals(vault.identityHash())) {
            // Relay-only traffic remains opaque ciphertext and is never decrypted here. The hop
            // count travels outside the signature, so a carrier can lower it without touching what
            // the sender signed. An expired copy or one with no forwards left is not queued.
            if (ttlRemaining <= 0) {
                return Received.relayed(envelope.senderIdHex(), false);
            }
            boolean carried = enqueue(envelope,
                    FloodPolicy.nextTtl(Math.min(ttlRemaining, FloodPolicy.MAX_HOPS)), nowMillis);
            if (carried) {
                markSeen(envelope);
                save();
            }
            return Received.relayed(envelope.senderIdHex(), carried);
        }
        CryptoBox.Opened opened = CryptoBox.open(envelope, vault, nowMillis);
        PrivateMessage privateMessage = null;
        if (!opened.isDirectText() && PrivateMessage.looksLike(opened.text())) {
            try {
                privateMessage = PrivateMessage.decode(opened.text());
            } catch (IllegalArgumentException malformed) {
                throw new CryptoBox.CryptoException("Malformed private-chat payload", malformed);
            }
            requirePrivateMembership(rooms.get(privateMessage.roomId()), opened.senderId());
        }
        if (RoomFrame.looksLikeRoomFrame(opened.text())) {
            RoomFrame frame = RoomFrame.decode(opened.text());
            // A control frame is only a claim about rooms, and only the controller knows whether the
            // claim applies to this phone. Nothing here suppresses the id or owes a receipt yet: a
            // frame the controller refuses must not leave a valid receipt behind, and must not
            // poison an id that a later, acceptable frame could legitimately use.
            noteSenderPresent(envelope, opened, nowMillis);
            pruneProfiles();
            save();
            return Received.frame(opened.senderId(), frame);
        }
        // Only a fully authenticated, structurally valid payload that this phone itself accepts earns
        // replay suppression and a receipt. An invalid private payload must not be acknowledged or
        // poison its message id, and neither must a control frame the controller has not judged yet.
        markSeen(envelope);
        rememberAck(id, nowMillis);
        capAcknowledgements();
        // The sender was here in the cryptographic sense whether or not what it said is a message.
        noteSenderPresent(envelope, opened, nowMillis);
        if (privateMessage != null) {
            MessageRecord stored = new MessageRecord(id, opened.senderId(),
                    MessageRecord.DIRECTION_IN, privateMessage.text(), opened.createdAtMillis(),
                    MessageRecord.STATE_RECEIVED, privateMessage.roomId());
            messages.add(stored);
            trimMessages();
            pruneProfiles();
            save();
            return Received.message(opened.senderId(), stored);
        }
        if (PhotoRequest.looksLikeRequestFrame(opened.text())
                || PhotoChunk.looksLikeChunkFrame(opened.text())) {
            // A photo request or one piece of a photo. Neither is a message: it is never a line in a
            // transcript, never relayed on this phone's own account, and only the controller decides
            // whether to answer the request or keep the piece.
            pruneProfiles();
            save();
            return Received.photo(opened.senderId(), opened.text());
        }
        if (Profile.looksLikeProfileFrame(opened.text())) {
            // A name this peer signed for itself. Whether it may be believed is the controller's
            // question: only it knows which key belongs to which phone.
            pruneProfiles();
            save();
            return Received.profile(opened.senderId(), opened.text());
        }
        MessageRecord stored = new MessageRecord(id, opened.senderId(),
                MessageRecord.DIRECTION_IN, opened.text(), opened.createdAtMillis(),
                MessageRecord.STATE_RECEIVED);
        messages.add(stored);
        trimMessages();
        pruneProfiles();
        save();
        return Received.message(opened.senderId(), stored);
    }

    private void requirePrivateMembership(RoomRecord room, String senderId)
            throws CryptoBox.CryptoException {
        if (room == null || room.chat().kind() != GroupChat.Kind.PRIVATE
                || !room.isMember(vault.identityHash()) || !room.isMember(senderId)
                || room.joinedIds().size() != GroupChat.PRIVATE_CHAT_SIZE) {
            throw new CryptoBox.CryptoException("Private-chat membership is no longer valid");
        }
    }

    private MessageRecord messageById(String id) {
        for (MessageRecord message : messages) {
            if (id.equals(message.id())) {
                return message;
            }
        }
        return null;
    }

    public synchronized List<Offer> pendingEnvelopes(long nowMillis, int maximum,
                                                     String excludeSenderId) {
        ArrayList<Offer> result = new ArrayList<Offer>();
        ArrayList<String> expired = new ArrayList<String>();
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            try {
                int ttl = ttlOf(entry.getValue());
                Envelope envelope = Envelope.fromWire(wireOf(entry.getValue()));
                if (!FloodPolicy.withinLifetime(envelope.createdAtMillis(),
                        envelope.expiresAtMillis(), nowMillis) || ttl <= 0) {
                    expired.add(entry.getKey());
                    continue;
                }
                if (excludeSenderId != null
                        && excludeSenderId.equals(envelope.senderIdHex())) {
                    continue;
                }
                if (result.size() < maximum) {
                    result.add(new Offer(envelope, ttl));
                }
            } catch (IllegalArgumentException invalid) {
                expired.add(entry.getKey());
            }
        }
        if (!expired.isEmpty()) {
            for (String id : expired) {
                discardQueued(id);
            }
            save();
        }
        return result;
    }

    public synchronized int pendingEnvelopeCount() {
        return envelopes.size();
    }

    public synchronized void clearConversation(String peerId) {
        ArrayList<MessageRecord> remaining = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (message.inRoom() || !message.peerId().equals(peerId)) {
                remaining.add(message);
            }
        }
        messages.clear();
        messages.addAll(remaining);
        save();
    }

    /**
     * Ends the direct-message conversation with one phone, which is what blocking them means: the
     * private chat and its transcript go, and anything of theirs still waiting in the queue goes
     * with it. Rooms are untouched — blocking a person is not leaving a channel, and a room they
     * also speak in keeps its other authors.
     *
     * @return true when anything was removed
     */
    public synchronized boolean endDirectChatWith(String peerId) {
        if (peerId == null || peerId.isEmpty()) {
            return false;
        }
        boolean changed = false;
        ArrayList<MessageRecord> remaining = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (!message.inRoom() && peerId.equals(message.peerId())) {
                changed = true;
                continue;
            }
            remaining.add(message);
        }
        messages.clear();
        messages.addAll(remaining);
        for (RoomRecord record : new ArrayList<RoomRecord>(rooms.values())) {
            // An unanswered invitation is not a conversation yet, but it is still a private chat
            // with this person, and it must not survive the block either.
            if (record.chat().isDirect() && (record.joinedIds().contains(peerId)
                    || record.invitedIds().contains(peerId))) {
                rooms.remove(record.id());
                changed = true;
                ArrayList<MessageRecord> kept = new ArrayList<MessageRecord>();
                for (MessageRecord message : messages) {
                    if (!message.inRoom() || !record.id().equals(message.roomId())) {
                        kept.add(message);
                    }
                }
                messages.clear();
                messages.addAll(kept);
            }
        }
        ArrayList<String> drop = new ArrayList<String>();
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            Envelope envelope;
            try {
                envelope = Envelope.fromWire(wireOf(entry.getValue()));
            } catch (RuntimeException unreadable) {
                continue;
            }
            if (peerId.equals(envelope.senderIdHex()) || peerId.equals(envelope.recipientIdHex())) {
                drop.add(entry.getKey());
            }
        }
        for (String id : drop) {
            envelopes.remove(id);
            changed = true;
        }
        if (changed) {
            save();
        }
        return changed;
    }

    /** Removes this phone's copy of one room transcript. Other members keep theirs. */
    public synchronized void clearRoom(String roomId) {
        ArrayList<MessageRecord> remaining = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (!message.inRoom() || !message.roomId().equals(roomId)) {
                remaining.add(message);
            }
        }
        messages.clear();
        messages.addAll(remaining);
        save();
    }

    /** Bounds the receipts map so a long session cannot grow it without limit. */
    private void capAcknowledgements() {
        while (acknowledgements.size() > MAX_PENDING_ACKS) {
            Iterator<String> keys = acknowledgements.keySet().iterator();
            if (!keys.hasNext()) {
                return;
            }
            keys.next();
            keys.remove();
        }
    }

    private static String randomId() {
        byte[] raw = new byte[16];
        RANDOM.nextBytes(raw);
        StringBuilder hex = new StringBuilder(32);
        for (byte value : raw) {
            hex.append(Character.forDigit((value >> 4) & 0xf, 16));
            hex.append(Character.forDigit(value & 0xf, 16));
        }
        return hex.toString();
    }

    private boolean enqueue(Envelope envelope, long nowMillis) {
        return enqueue(envelope, FloodPolicy.MAX_HOPS, nowMillis);
    }

    /**
     * Puts one envelope in the queue with the number of forwards it has left.
     *
     * <p>The count is stored beside the wire rather than inside it, because the wire is what the
     * sender signed and a carrier may only lower the count.
     */
    private boolean enqueue(Envelope envelope, int ttlRemaining, long nowMillis) {
        if (ttlRemaining <= 0 || !CryptoBox.verifyForRelay(envelope, nowMillis)) {
            return false;
        }
        String stored = ttlRemaining + "|" + envelope.toWire();
        if (encodedBytes(stored) > MAX_ENVELOPE_BYTES) {
            return false;
        }
        envelopes.put(envelope.messageIdHex(), stored);
        capEnvelopes();
        return envelopes.containsKey(envelope.messageIdHex());
    }

    /** Evicts oldest first, whether the queue crossed its item limit or its byte limit. */
    private boolean capEnvelopes() {
        boolean changed = false;
        long bytes = 0L;
        for (String stored : envelopes.values()) {
            bytes += encodedBytes(stored);
        }
        Iterator<Map.Entry<String, String>> entries = envelopes.entrySet().iterator();
        while ((envelopes.size() > MAX_ENVELOPES || bytes > MAX_ENVELOPE_BYTES)
                && entries.hasNext()) {
            Map.Entry<String, String> oldest = entries.next();
            bytes -= encodedBytes(oldest.getValue());
            entries.remove();
            markUnconfirmed(oldest.getKey());
            changed = true;
        }
        return changed;
    }

    private static int encodedBytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }

    /**
     * Notes that this phone has stopped offering one outgoing message.
     *
     * <p>{@code QUEUED} is a promise that a wire copy still exists to offer. When the copy is
     * purged, expired, evicted or pruned, that promise is false, and a transcript that keeps making
     * it leaves somebody waiting for something that will never be sent. The message becomes
     * {@link MessageRecord#STATE_UNCONFIRMED}: this phone stopped offering it, and no receipt ever
     * arrived. Incoming lines and system markers never carried a copy of their own, and a record a
     * receipt already confirmed is evidence, so none of those are ever relabelled here.
     */
    private void markUnconfirmed(String id) {
        for (int i = 0; i < messages.size(); i++) {
            MessageRecord message = messages.get(i);
            if (id.equals(message.id()) && !message.incoming() && !message.system()
                    && MessageRecord.STATE_QUEUED.equals(message.state())) {
                messages.set(i, message.withState(MessageRecord.STATE_UNCONFIRMED));
            }
        }
    }

    /** Removes one queued copy, and stops its record claiming the copy is still there. */
    private boolean discardQueued(String id) {
        if (envelopes.remove(id) == null) {
            return false;
        }
        markUnconfirmed(id);
        return true;
    }

    /**
     * Records an id as handled, with no binding to any particular bytes.
     *
     * <p>Used for this phone's own outgoing lines and for signed room broadcasts, where replay is
     * judged by the line's own signature. An entry without a binding can suppress a repeat, but it
     * can never be used to vouch for a message, which is the safe direction to be wrong in.
     */
    private void markSeen(String id) {
        remember(id, "");
    }

    /** Records an accepted envelope together with the exact bytes accepted under its id. */
    private void markSeen(Envelope envelope) {
        remember(envelope.messageIdHex(), fingerprintOf(envelope));
    }

    private void remember(String id, String fingerprint) {
        seenEnvelopes.put(id, fingerprint);
        while (seenEnvelopes.size() > MAX_SEEN) {
            String oldest = seenEnvelopes.keySet().iterator().next();
            seenEnvelopes.remove(oldest);
        }
    }

    /**
     * The exact bytes this phone accepted, digested.
     *
     * <p>The whole signed wire form is hashed, signature included: nothing about it is normalized,
     * so any change at all — a different ciphertext, iv, header or signature — is a different
     * envelope even when it claims the same id.
     */
    private static String fingerprintOf(Envelope envelope) {
        return IdentityVault.sha256Hex(envelope.toWire().getBytes(StandardCharsets.US_ASCII));
    }

    /**
     * Notes that a receipt for this envelope is owed, keeping the frame this phone already signed.
     *
     * <p>The clock is reset on every repeat, so a receipt keeps being offered as long as the sender
     * keeps asking; this is what lets a lost receipt heal itself without a retry protocol.
     */
    private void rememberAck(String id, long nowMillis) {
        PendingAck owed = acknowledgements.get(id);
        acknowledgements.put(id, owed == null
                ? new PendingAck(CryptoBox.receiptFrame(id, vault), nowMillis)
                : new PendingAck(owed.frame, nowMillis));
    }

    /**
     * Commits a control frame the controller has accepted: the id becomes a replay, and the sender
     * is owed a receipt.
     *
     * <p>This is deliberately separate from {@link #receiveEnvelope}. A frame that this phone's
     * controller refuses — an invitation to somebody else's chat, a join by a stranger, a rename
     * from a phone with no standing — must not produce a receipt, because a receipt is a signed
     * claim that the frame was received and the frame was in fact thrown away.
     */
    public synchronized void acceptControl(Envelope envelope, long nowMillis) {
        if (envelope == null || !envelope.recipientIdHex().equals(vault.identityHash())) {
            return;
        }
        String id = envelope.messageIdHex();
        markSeen(envelope);
        rememberAck(id, nowMillis);
        capAcknowledgements();
        save();
    }

    /**
     * Notes that the sender of an opened envelope is here, without touching what is known about it.
     *
     * <p>An opened envelope proves the sender is present, but it says nothing about a name.
     * Rebuilding the record from the seven-argument constructor would blank the name this phone has
     * already checked, so an existing record is only marked as seen.
     */
    private void noteSenderPresent(Envelope envelope, CryptoBox.Opened opened, long nowMillis) {
        PeerProfile previous = profiles.get(opened.senderId());
        Set<String> observed = previous == null
                ? Collections.<String>emptySet() : previous.interests();
        profiles.put(opened.senderId(), previous != null && previous.hasPublicKey()
                ? previous.withSeen(nowMillis, previous.distanceBucket(), true)
                : new PeerProfile(opened.senderId(), envelope.senderPublicKey(), observed, nowMillis,
                        nowMillis, previous == null ? 2 : previous.distanceBucket(), true));
    }

    private void trimMessages() {
        if (messages.size() <= HistoryMerge.MAX_MESSAGES) {
            return;
        }
        ArrayList<MessageRecord> kept = new ArrayList<MessageRecord>(
                HistoryMerge.trimmed(messages, HistoryMerge.MAX_MESSAGES));
        messages.clear();
        messages.addAll(kept);
    }

    private void pruneProfiles() {
        if (profiles.size() <= HistoryMerge.MAX_PROFILES) {
            return;
        }
        // Oldest first. Profiles whose conversation is still on screen are dropped last, because
        // dropping one would lose the public key needed to send another message to that peer — and
        // a name it signed, which nobody else can vouch for.
        LinkedHashSet<String> withConversation = new LinkedHashSet<String>();
        for (MessageRecord message : messages) {
            if (message.peerId() != null) {
                withConversation.add(message.peerId());
            }
        }
        List<String> forget = HistoryMerge.profilesToForget(profiles, HistoryMerge.MAX_PROFILES,
                withConversation);
        for (String id : forget) {
            profiles.remove(id);
        }
    }

    private void load() {
        String stored = preferences.getString(BLOB, null);
        if (stored == null) {
            return;
        }
        try {
            byte[] encrypted = Base64.decode(stored, Base64.NO_WRAP);
            String jsonText = new String(vault.decryptLocal(encrypted), StandardCharsets.UTF_8);
            JSONObject root = new JSONObject(jsonText);
            JSONArray interestArray = root.optJSONArray("interests");
            if (interestArray != null) {
                for (int i = 0; i < interestArray.length(); i++) {
                    interests.add(interestArray.getString(i));
                }
            }
            JSONArray profileArray = root.optJSONArray("profiles");
            if (profileArray != null) {
                for (int i = 0; i < profileArray.length(); i++) {
                    PeerProfile profile = restoreProfile(profileArray.getJSONObject(i));
                    if (profile.hasHybridKey() && !HybridCapability.verifies(profile)) {
                        profile = profile.withHybridKey(null, 0L, "");
                    }
                    profiles.put(profile.identityHash(), profile);
                }
            }
            JSONArray messageArray = root.optJSONArray("messages");
            if (messageArray != null) {
                for (int i = 0; i < messageArray.length(); i++) {
                    messages.add(restoreMessage(messageArray.getJSONObject(i)));
                }
            }
            JSONArray envelopeArray = root.optJSONArray("envelopes");
            if (envelopeArray != null) {
                for (int i = 0; i < envelopeArray.length(); i++) {
                    String queued = envelopeArray.getString(i);
                    try {
                        Envelope envelope = Envelope.fromWire(wireOf(queued));
                        envelopes.put(envelope.messageIdHex(), queued);
                    } catch (IllegalArgumentException ignored) {
                        // Drop a corrupt cached envelope rather than failing the whole store.
                    }
                }
            }
            JSONArray seenArray = root.optJSONArray("seen");
            if (seenArray != null) {
                for (int i = 0; i < seenArray.length(); i++) {
                    seenEnvelopes.put(seenArray.getString(i), "");
                }
            }
            JSONObject seenBindings = root.optJSONObject("seenfp");
            if (seenBindings != null) {
                Iterator<String> keys = seenBindings.keys();
                while (keys.hasNext()) {
                    String id = keys.next();
                    String fingerprint = seenBindings.optString(id, "");
                    if (seenEnvelopes.containsKey(id) && !fingerprint.isEmpty()) {
                        seenEnvelopes.put(id, fingerprint);
                    }
                }
            }
            while (seenEnvelopes.size() > MAX_SEEN) {
                seenEnvelopes.remove(seenEnvelopes.keySet().iterator().next());
            }
            JSONArray ackArray = root.optJSONArray("acks");
            if (ackArray != null) {
                for (int i = 0; i < ackArray.length(); i++) {
                    JSONObject item = ackArray.getJSONObject(i);
                    String id = item.optString("id", "");
                    String frame = item.optString("frame", "");
                    if (id.isEmpty() || frame.isEmpty() || frame.length() > MAX_ACK_BYTES) {
                        continue;
                    }
                    // Restored as already owed, never as freshly owed: expiry is judged against the
                    // clock the caller passes in, so a receipt that has run out of life is dropped
                    // by the next takeAcknowledgements instead of being resurrected by a restart.
                    acknowledgements.put(id, new PendingAck(frame, item.optLong("at", 0L)));
                }
                capAcknowledgements();
            }
            JSONArray broadcastArray = root.optJSONArray("broadcasts");
            if (broadcastArray != null) {
                for (int i = 0; i < broadcastArray.length(); i++) {
                    JSONObject item = broadcastArray.getJSONObject(i);
                    try {
                        RoomLine line = RoomLine.decode(item.getString("line"));
                        broadcasts.put(line.messageId(),
                                new Held(line.encode(), item.optLong("at", 0L)));
                    } catch (IllegalArgumentException ignored) {
                        // A line that no longer parses is a line that could never have been read.
                    }
                }
            }
            myProfile = root.optString("myProfile", "");
            myProfileAtMillis = root.optLong("myProfileAt", 0L);
            JSONArray photoArray = root.optJSONArray("photos");
            if (photoArray != null) {
                for (int i = 0; i < photoArray.length(); i++) {
                    JSONObject item = photoArray.getJSONObject(i);
                    try {
                        photos.restore(item.getString("d"), item.optInt("n", 0),
                                item.optLong("at", 0L),
                                item.optLong("used", item.optLong("at", 0L)));
                    } catch (IllegalArgumentException corrupt) {
                        // A row that cannot be read is a photo whose file may still be on disk; the sheet
                        // simply does not offer it, and a fresh request brings it back.
                    }
                }
            }
            JSONArray groupArray = root.optJSONArray("affinity");
            if (groupArray != null) {
                for (int i = 0; i < groupArray.length(); i++) {
                    JSONObject item = groupArray.getJSONObject(i);
                    try {
                        ArrayList<String> members = new ArrayList<String>();
                        JSONArray memberArray = item.optJSONArray("members");
                        if (memberArray != null) {
                            for (int m = 0; m < memberArray.length(); m++) {
                                members.add(memberArray.getString(m));
                            }
                        }
                        AffinityGroup group = AffinityGroup.create(item.getString("id"),
                                item.optString("name", "Group"), members, item.optLong("at", 0L));
                        groups.put(group.id(), group);
                    } catch (IllegalArgumentException corrupt) {
                        // A group that no longer parses is a group whose members cannot be trusted to be
                        // the ones it named, so it is dropped rather than half-restored.
                    }
                }
            }
            JSONArray blockedArray = root.optJSONArray("blocked");
            if (blockedArray != null) {
                for (int i = 0; i < blockedArray.length(); i++) {
                    blockedIds.add(blockedArray.getString(i));
                }
            }
            JSONObject hiddenObject = root.optJSONObject("hidden");
            if (hiddenObject != null) {
                Iterator<String> roomIds = hiddenObject.keys();
                while (roomIds.hasNext()) {
                    String roomId = roomIds.next();
                    JSONArray ids = hiddenObject.optJSONArray(roomId);
                    if (ids == null) {
                        continue;
                    }
                    LinkedHashSet<String> members = new LinkedHashSet<String>();
                    for (int i = 0; i < ids.length(); i++) {
                        members.add(ids.getString(i));
                    }
                    if (!members.isEmpty()) {
                        hidden.put(roomId, members);
                    }
                }
            }
            JSONArray inviteArray = root.optJSONArray("invites");
            if (inviteArray != null) {
                for (int i = 0; i < inviteArray.length(); i++) {
                    JSONObject item = inviteArray.getJSONObject(i);
                    inviteTimes.put(item.getString("room") + "|" + item.getString("peer"),
                            Long.valueOf(item.optLong("at")));
                }
            }
            JSONArray roomArray = root.optJSONArray("rooms");
            if (roomArray != null) {
                for (int i = 0; i < roomArray.length(); i++) {
                    RoomRecord record = restoreRoom(roomArray.getJSONObject(i));
                    if (record != null) {
                        rooms.put(record.id(), record);
                    }
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Sidle's encrypted local state is unreadable", failure);
        }
        boolean pruned = capEnvelopes() | capBroadcasts();
        pruned = dropUnsendableQueueEntries() | pruned;
        if (pruned) {
            // State written by an older build may exceed today's limits or still hold work this
            // build must never send. Persist the same bounded snapshot immediately rather than
            // redoing the pruning after every launch.
            save();
        }
    }

    /**
     * Drops queued work an older build could still put on the air.
     *
     * <p>Before private chats were sealed end to end, their words travelled as ordinary room lines.
     * Nothing on this phone may send such a line again, so a held line that belongs to a private
     * room — or one that no longer decodes at all — is discarded at start-up. An envelope entry this
     * phone wrote before it had a hybrid key is dropped for the same reason: no peer can open it
     * now, and re-offering it would only broadcast an address it can no longer use.
     *
     * <p>The transcript is left alone. Those words were really said on this phone, and forgetting
     * them is a different decision from refusing to repeat them.
     */
    private boolean dropUnsendableQueueEntries() {
        boolean changed = false;
        Iterator<Map.Entry<String, Held>> lines = broadcasts.entrySet().iterator();
        while (lines.hasNext()) {
            Map.Entry<String, Held> entry = lines.next();
            boolean unsendable;
            try {
                RoomLine line = RoomLine.decode(entry.getValue().line);
                RoomRecord room = rooms.get(line.room().value());
                unsendable = room != null && room.chat().kind() == GroupChat.Kind.PRIVATE;
            } catch (RuntimeException unreadable) {
                unsendable = true;
            }
            if (unsendable) {
                lines.remove();
                changed = true;
            }
        }
        Iterator<Map.Entry<String, String>> queued = envelopes.entrySet().iterator();
        while (queued.hasNext()) {
            Map.Entry<String, String> entry = queued.next();
            try {
                Envelope envelope = Envelope.fromWire(wireOf(entry.getValue()));
                if (!envelope.isHybrid() && envelope.senderIdHex().equals(vault.identityHash())) {
                    queued.remove();
                    markUnconfirmed(entry.getKey());
                    changed = true;
                }
            } catch (RuntimeException unreadable) {
                // An entry that will not parse can never be offered, and the next scan drops it.
            }
        }
        return changed;
    }

    /**
     * The whole store as JSON. One builder for saving, exporting and restoring, so a backup cannot
     * drift away from what the app actually writes.
     */
    private JSONObject toJson() throws JSONException {
        JSONObject root = new JSONObject();
        JSONArray interestArray = new JSONArray();
        for (String interest : interests) {
            interestArray.put(interest);
        }
        root.put("interests", interestArray);

        JSONArray profileArray = new JSONArray();
        for (PeerProfile profile : profiles.values()) {
            JSONObject item = new JSONObject();
            item.put("id", profile.identityHash());
            if (profile.hasPublicKey()) {
                item.put("pub", Base64.encodeToString(profile.publicKey(), Base64.NO_WRAP));
            }
            if (profile.hasHybridKey()) {
                item.put("kem", Base64.encodeToString(profile.kemPublicKey(), Base64.NO_WRAP));
                item.put("kgen", profile.kemGeneration());
                item.put("ksig", profile.kemSignature());
            }
            JSONArray peerInterests = new JSONArray();
            for (String interest : profile.interests()) {
                peerInterests.put(interest);
            }
            item.put("interests", peerInterests);
            item.put("obs", profile.observedAtMillis());
            item.put("seen", profile.lastSeenMillis());
            item.put("bucket", profile.distanceBucket());
            item.put("direct", profile.direct());
            if (!profile.username().isEmpty()) {
                item.put("name", profile.username());
                item.put("pat", profile.profileAtMillis());

                if (!profile.photoDigest().isEmpty()) {
                    item.put("photo", profile.photoDigest());
                }
            }
            profileArray.put(item);
        }
        root.put("profiles", profileArray);

        JSONArray messageArray = new JSONArray();
        for (MessageRecord message : messages) {
            JSONObject item = new JSONObject();
            item.put("id", message.id());
            item.put("peer", message.peerId());
            item.put("dir", message.direction());
            item.put("text", message.text());
            item.put("at", message.createdAtMillis());
            item.put("state", message.state());
            if (message.inRoom()) {
                item.put("room", message.roomId());
            }
            messageArray.put(item);
        }
        root.put("messages", messageArray);

        JSONArray envelopeArray = new JSONArray();
        for (String wire : envelopes.values()) {
            envelopeArray.put(wire);
        }
        root.put("envelopes", envelopeArray);

        JSONArray broadcastArray = new JSONArray();
        for (Map.Entry<String, Held> entry : broadcasts.entrySet()) {
            JSONObject item = new JSONObject();
            item.put("line", entry.getValue().line);
            item.put("at", entry.getValue().offerAtMillis);
            broadcastArray.put(item);
        }
        root.put("broadcasts", broadcastArray);
        if (!myProfile.isEmpty()) {
            root.put("myProfile", myProfile);
            root.put("myProfileAt", myProfileAtMillis);
        }

        JSONArray seenArray = new JSONArray();
        JSONObject seenBindings = new JSONObject();
        for (Map.Entry<String, String> entry : seenEnvelopes.entrySet()) {
            seenArray.put(entry.getKey());
            if (!entry.getValue().isEmpty()) {
                seenBindings.put(entry.getKey(), entry.getValue());
            }
        }
        root.put("seen", seenArray);
        // The binding is a separate map so an older build, which only reads the id list, still loads
        // this state: it will suppress repeats and decline to vouch for any of them.
        root.put("seenfp", seenBindings);

        JSONArray ackArray = new JSONArray();
        for (Map.Entry<String, PendingAck> entry : acknowledgements.entrySet()) {
            JSONObject item = new JSONObject();
            item.put("id", entry.getKey());
            item.put("frame", entry.getValue().frame);
            item.put("at", entry.getValue().firstSeenMillis);
            ackArray.put(item);
        }
        // A receipt owed when the app was closed is still owed when it reopens; otherwise the
        // sender keeps offering the message and never learns that it arrived.
        root.put("acks", ackArray);

        JSONArray roomArray = new JSONArray();
        for (RoomRecord record : rooms.values()) {
            JSONObject item = new JSONObject();
            item.put("id", record.id());
            item.put("name", record.title());
            item.put("at", record.createdAtMillis());
            item.put("named", record.namedAtMillis());
            item.put("by", record.invitedBy());
            // The kind is written down because it is what decides whether the room is sealed at all.
            // Guessing it from the member count is how a room of five was mistaken for a private chat.
            item.put("kind", record.chat().kind().name());
            JSONArray memberArray = new JSONArray();
            putMembers(memberArray, record.joinedIds(), GroupChat.Membership.JOINED);
            putMembers(memberArray, record.invitedIds(), GroupChat.Membership.INVITED);
            putMembers(memberArray, record.departedIds(), GroupChat.Membership.LEFT);
            item.put("members", memberArray);
            roomArray.put(item);
        }
        root.put("rooms", roomArray);

        JSONArray blockedArray = new JSONArray();
        for (String id : blockedIds) {
            blockedArray.put(id);
        }
        root.put("blocked", blockedArray);

        JSONObject hiddenObject = new JSONObject();
        for (Map.Entry<String, LinkedHashSet<String>> entry : hidden.entrySet()) {
            JSONArray ids = new JSONArray();
            for (String id : entry.getValue()) {
                ids.put(id);
            }
            hiddenObject.put(entry.getKey(), ids);
        }
        root.put("hidden", hiddenObject);

        JSONArray inviteArray = new JSONArray();
        for (Map.Entry<String, Long> entry : inviteTimes.entrySet()) {
            String key = entry.getKey();
            int split = key.indexOf('|');
            if (split <= 0) {
                continue;
            }
            JSONObject item = new JSONObject();
            item.put("room", key.substring(0, split));
            item.put("peer", key.substring(split + 1));
            item.put("at", entry.getValue().longValue());
            inviteArray.put(item);
        }
        root.put("invites", inviteArray);

        JSONArray photoArray = new JSONArray();
        for (PhotoIndex.Entry entry : photos.entries()) {
            JSONObject item = new JSONObject();
            item.put("d", entry.digest());
            item.put("n", entry.byteLength());
            item.put("at", entry.storedAtMillis());
            item.put("used", entry.lastUsedMillis());
            photoArray.put(item);
        }
        root.put("photos", photoArray);

        JSONArray groupArray = new JSONArray();
        for (AffinityGroup group : groups.values()) {
            JSONObject item = new JSONObject();
            item.put("id", group.id());
            item.put("name", group.name());
            JSONArray members = new JSONArray();
            for (String member : group.memberList()) {
                members.put(member);
            }
            item.put("members", members);
            item.put("at", group.createdAtMillis());
            groupArray.put(item);
        }
        root.put("affinity", groupArray);

        return root;
    }

    private void save() {
        try {
            byte[] encrypted = vault.encryptLocal(
                    toJson().toString().getBytes(StandardCharsets.UTF_8));
            preferences.edit()
                    .putString(BLOB, Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .apply();
        } catch (Exception failure) {
            throw new IllegalStateException("Sidle could not save encrypted local state", failure);
        }
    }

    /**
     * A backup this phone can hand to somebody it trusts: the whole store as JSON, minus the
     * transient ciphertext queue. Envelopes are traffic, not history — a restored phone must not
     * try to deliver envelopes addressed from a device that no longer exists.
     *
     * <p>The file is not encrypted by the app. It is meant for the system's own storage encryption
     * and for a place the owner chooses, and it says so in its first line.
     */
    public synchronized String exportJson(long nowMillis) {
        try {
            JSONObject root = toJson();
            root.put("format", "sidle-backup");
            root.put("exportedAt", nowMillis);
            root.put("identity", vault.identityHash());
            root.put("envelopes", new JSONArray());
            // Receipts and the bindings behind them are transient traffic, not history: a different
            // phone restoring this file would be signing answers to questions it never asked.
            root.put("acks", new JSONArray());
            root.put("seenfp", new JSONObject());
            return root.toString(2);
        } catch (JSONException failure) {
            throw new IllegalStateException("Sidle could not build the backup", failure);
        }
    }

    /**
     * Merges a backup into this phone's store and leaves everything already here alone.
     *
     * <p>Restoring is a union, not a replacement: a message that is already stored keeps its delivery
     * state, a room that exists keeps its current name and roster, and a profile keeps the public key
     * this phone learned by itself. Restore therefore can never make a phone forget a key, and restoring
     * the same file twice changes nothing.
     */
    public synchronized String importJson(String text) {
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalStateException("That file is empty");
        }
        try {
            JSONObject root = new JSONObject(text);
            if (!root.optString("format", "").equals("sidle-backup")) {
                throw new IllegalStateException("That is not a Sidle backup");
            }
            int addedProfiles = 0;
            int addedMessages = 0;
            int addedRooms = 0;
            JSONArray profileArray = root.optJSONArray("profiles");
            if (profileArray != null) {
                for (int i = 0; i < profileArray.length(); i++) {
                    PeerProfile profile = restoreProfile(profileArray.getJSONObject(i));
                    if (profile.hasHybridKey() && !HybridCapability.verifies(profile)) {
                        profile = profile.withHybridKey(null, 0L, "");
                    }
                    if (!profiles.containsKey(profile.identityHash())) {
                        profiles.put(profile.identityHash(), profile);
                        addedProfiles++;
                    }
                }
            }
            ArrayList<MessageRecord> arriving = new ArrayList<MessageRecord>();
            JSONArray messageArray = root.optJSONArray("messages");
            if (messageArray != null) {
                for (int i = 0; i < messageArray.length(); i++) {
                    arriving.add(restoreMessage(messageArray.getJSONObject(i)));
                }
            }
            if (!arriving.isEmpty()) {
                ArrayList<MessageRecord> merged = new ArrayList<MessageRecord>(
                        HistoryMerge.merge(messages, arriving));
                addedMessages = merged.size() - messages.size();
                messages.clear();
                messages.addAll(merged);
            }
            JSONArray roomArray = root.optJSONArray("rooms");
            if (roomArray != null) {
                for (int i = 0; i < roomArray.length(); i++) {
                    RoomRecord record = restoreRoom(roomArray.getJSONObject(i));
                    if (record != null && !rooms.containsKey(record.id())) {
                        rooms.put(record.id(), record);
                        addedRooms++;
                    }
                }
            }
            sortMessages();
            trimMessages();
            save();
            return addedMessages + " messages, " + addedRooms + " rooms, " + addedProfiles
                    + " peers restored";
        } catch (JSONException malformed) {
            throw new IllegalStateException("That file is not a Sidle backup", malformed);
        }
    }

    /** Transcript order is time order, and a restore can bring older lines in later. */
    private void sortMessages() {
        // The order is a rule, not a detail: two lines in the same millisecond must not swap places
        // between launches, so the tie is broken by id and the rule lives in the core with its tests.
        ArrayList<MessageRecord> ordered = new ArrayList<MessageRecord>(HistoryMerge.ordered(messages));
        messages.clear();
        messages.addAll(ordered);
    }

    private static PeerProfile restoreProfile(JSONObject item) throws JSONException {
        String id = item.getString("id");
        String pub = item.optString("pub", "");
        byte[] key = pub.isEmpty() ? null : Base64.decode(pub, Base64.NO_WRAP);
        LinkedHashSet<String> peerInterests = new LinkedHashSet<String>();
        JSONArray peerInterestArray = item.optJSONArray("interests");
        if (peerInterestArray != null) {
            for (int j = 0; j < peerInterestArray.length(); j++) {
                peerInterests.add(peerInterestArray.getString(j));
            }
        }
        String kem = item.optString("kem", "");
        byte[] kemKey = kem.isEmpty() ? null : Base64.decode(kem, Base64.NO_WRAP);
        return new PeerProfile(id, key, peerInterests, item.optLong("obs"), item.optLong("seen"),
                item.optInt("bucket", 2), item.optBoolean("direct", false),
                item.optString("name", ""), item.optString("photo", ""),
                item.optLong("pat", 0L), kemKey, item.optLong("kgen", 0L),
                item.optString("ksig", ""));
    }

    private static MessageRecord restoreMessage(JSONObject item) throws JSONException {
        return new MessageRecord(item.getString("id"), item.getString("peer"),
                item.getString("dir"), item.getString("text"), item.getLong("at"),
                item.getString("state"), item.optString("room", ""));
    }

    /** Package-private so a test can prove a stored blob comes back as the same kind of conversation. */
    static RoomRecord restoreRoom(JSONObject item) throws JSONException {
        Map<Identity, GroupChat.Membership> members =
                new LinkedHashMap<Identity, GroupChat.Membership>();
        JSONArray memberArray = item.optJSONArray("members");
        if (memberArray != null) {
            for (int j = 0; j < memberArray.length(); j++) {
                JSONObject member = memberArray.getJSONObject(j);
                members.put(Identity.fromIdentityHash(member.getString("id")),
                        GroupChat.Membership.valueOf(member.getString("state")));
            }
        }
        if (members.isEmpty()) {
            return null;
        }
        // The kind is stored, never inferred: a room of two is a room, and a private chat is the
        // only sealed conversation there is.
        return RoomRecord.restore(item.getString("id"), item.optString("name", "Room"),
                item.getString("kind"),
                item.optLong("at"), item.optLong("named", item.optLong("at")),
                item.optString("by", ""), members);
    }

    /**
     * What came out of one frame. Exactly one of {@link #message} and {@link #frame} is set, and
     * both are null when nothing new arrived.
     */
    public static final class Received {
        public static final int DUPLICATE = 0;
        public static final int RELAYED = 1;
        public static final int MESSAGE = 2;
        public static final int FRAME = 3;
        public static final int BLOCKED = 4;
        /** A signed statement of a peer's own name: checked by the controller, not by storage. */
        public static final int PROFILE = 5;
        /** A photo request, or one piece of a photo: still on the wire form, for the controller. */
        public static final int PHOTO = 6;
        /** An author whose key this phone does not hold, so a room line from it cannot be checked. */
        public static final int STRANGER = 7;
        /** A room line whose signature does not match its words, refused and never passed on. */
        public static final int FORGED = 8;
        /** A room line for a conversation this phone is not in: carried when possible, not read. */
        public static final int FOREIGN = 9;
        /** A message outside the accepted age/future-clock window. */
        public static final int STALE = 10;

        public final int kind;
        public final String senderId;
        public final MessageRecord message;
        public final RoomFrame frame;
        /** Set for {@link #PROFILE}: the frame text, with its signature still attached. */
        public final String profileText;
        /** Set for {@link #PHOTO}: a request or a piece, still encoded as it travelled. */
        public final String photoText;
        /** Whether this phone actually queued a copy for another hop. */
        public final boolean carried;

        private Received(int kind, String senderId, MessageRecord message, RoomFrame frame,
                String profileText, String photoText, boolean carried) {
            this.kind = kind;
            this.senderId = senderId;
            this.message = message;
            this.frame = frame;
            this.profileText = profileText;
            this.photoText = photoText;
            this.carried = carried;
        }

        private static Received result(int kind, String senderId, MessageRecord message,
                RoomFrame frame, String profileText, String photoText) {
            return new Received(kind, senderId, message, frame, profileText, photoText, false);
        }

        static Received duplicate(String senderId) {
            return result(DUPLICATE, senderId, null, null, null, null);
        }

        static Received relayed(String senderId, boolean carried) {
            return new Received(RELAYED, senderId, null, null, null, null, carried);
        }

        static Received message(String senderId, MessageRecord message) {
            return result(MESSAGE, senderId, message, null, null, null);
        }

        static Received blocked(String senderId) {
            return result(BLOCKED, senderId, null, null, null, null);
        }

        static Received frame(String senderId, RoomFrame frame) {
            return result(FRAME, senderId, null, frame, null, null);
        }

        static Received profile(String senderId, String profileText) {
            return result(PROFILE, senderId, null, null, profileText, null);
        }

        static Received photo(String senderId, String photoText) {
            return result(PHOTO, senderId, null, null, null, photoText);
        }

        static Received stranger(String senderId, boolean carried) {
            return new Received(STRANGER, senderId, null, null, null, null, carried);
        }

        static Received forged(String senderId) {
            return result(FORGED, senderId, null, null, null, null);
        }

        static Received foreign(String senderId, boolean carried) {
            return new Received(FOREIGN, senderId, null, null, null, null, carried);
        }

        static Received stale(String senderId) {
            return result(STALE, senderId, null, null, null, null);
        }

        /** True when something new and addressed to this phone was stored or handed on. */
        public boolean isNew() {
            return kind == MESSAGE || kind == FRAME || kind == PROFILE || kind == PHOTO;
        }
    }

    private static void putMembers(JSONArray array, List<String> ids,
            GroupChat.Membership state) throws JSONException {
        for (String id : ids) {
            JSONObject member = new JSONObject();
            member.put("id", id);
            member.put("state", state.name());
            array.put(member);
        }
    }

    /** One copy in the queue: the envelope as the sender signed it, and the forwards it has left. */
    public static final class Offer {
        public final Envelope envelope;
        public final int ttlRemaining;

        Offer(Envelope envelope, int ttlRemaining) {
            this.envelope = envelope;
            this.ttlRemaining = ttlRemaining;
        }
    }

    /** The forwards left in a stored copy, which is written as "<count>|<wire>". */
    private static int ttlOf(String stored) {
        int bar = stored.indexOf('|');
        if (bar <= 0) {
            throw new IllegalArgumentException("no hop count");
        }
        return Integer.parseInt(stored.substring(0, bar));
    }

    /** The envelope wire inside a stored copy, without the hop count in front of it. */
    private static String wireOf(String stored) {
        int bar = stored.indexOf('|');
        if (bar <= 0) {
            throw new IllegalArgumentException("no hop count");
        }
        return stored.substring(bar + 1);
    }

    /** A room line this phone still owes the air, and the instant it may offer it again. */
    private static final class Held {
        private final String line;
        private final long offerAtMillis;

        Held(String line, long offerAtMillis) {
            this.line = line;
            this.offerAtMillis = offerAtMillis;
        }
    }

    /** One receipt this phone owes a sender, signed once and repeated until it expires. */
    private static final class PendingAck {
        private final String frame;
        private final long firstSeenMillis;

        PendingAck(String frame, long firstSeenMillis) {
            this.frame = frame;
            this.firstSeenMillis = firstSeenMillis;
        }
    }
}
