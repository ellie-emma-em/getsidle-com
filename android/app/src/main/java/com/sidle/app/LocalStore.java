package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import com.sidle.protocol.core.AffinityGroup;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.HistoryMerge;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.RoomFrame;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyFrame;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.RoomKeyRotation;
import com.sidle.protocol.core.RoomMessage;
import com.sidle.protocol.core.RoomSeal;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PhotoChunk;
import com.sidle.protocol.core.PhotoIndex;
import com.sidle.protocol.core.PhotoMeta;
import com.sidle.protocol.core.PhotoRequest;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.Profile;
import com.sidle.protocol.core.SealedHold;
import com.sidle.protocol.core.RoomRecord;

/**
 * App-private persistence. The whole state blob is encrypted with the Android Keystore wrap key,
 * so chat text, interests, and pending ciphertext envelopes are not stored in clear text.
 */
public final class LocalStore {
    private static final String PREFS = "sidle.state";
    private static final String BLOB = "state.blob";
    private static final int MAX_ENVELOPES = 160;
    private static final int MAX_SEEN = 1200;
    private static final long ENVELOPE_LIFETIME_MILLIS = 7L * 24L * 60L * 60L * 1000L;
    /** How long an acknowledgement keeps being repeated, in case the first exchange failed. */
    private static final long ACK_LIFETIME_MILLIS = 120_000L;
    private static final int MAX_PENDING_ACKS = 512;
    /** How many local groups are worth keeping; beyond this the list stops being a shortlist. */
    private static final int MAX_GROUPS = 12;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SharedPreferences preferences;
    private final IdentityVault vault;
    private final LinkedHashMap<String, PeerProfile> profiles = new LinkedHashMap<String, PeerProfile>();
    private final LinkedHashSet<String> interests = new LinkedHashSet<String>();
    private final ArrayList<MessageRecord> messages = new ArrayList<MessageRecord>();
    private final LinkedHashMap<String, String> envelopes = new LinkedHashMap<String, String>();
    private final LinkedHashSet<String> seenEnvelopeIds = new LinkedHashSet<String>();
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
    /**
     * The key generations of each private room, with the membership stamp each was minted for.
     *
     * <p>Stored encrypted with everything else, and carried in a backup, because a room key is the only
     * way to read that room's history again. A room whose key is lost is history that cannot be opened,
     * so the trade is deliberate: the file a person exports is exactly as sensitive as the phone.
     */
    private final LinkedHashMap<String, RoomKeyBox> roomKeys =
            new LinkedHashMap<String, RoomKeyBox>();
    /**
     * Sealed room bodies that arrived before the key that opens them.
     *
     * <p>Holding these is the difference between "that message is gone" and "that message is late": a key
     * frame is retried, and when it lands the words it unlocks are still worth reading. The hold is bounded
     * and ages out, so a room whose key never arrives costs a fixed amount of room rather than growing.
     */
    private SealedHold held = new SealedHold();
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

    public synchronized List<PhotoIndex.Entry> photoEntries() {
        return Collections.unmodifiableList(new ArrayList<PhotoIndex.Entry>(photos.entries()));
    }

    public synchronized int photoCount() {
        return photos.size();
    }

    public synchronized long photoBytes() {
        return photos.totalBytes();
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
        PeerProfile previous = profiles.get(incoming.identityHash());
        PeerProfile profile = incoming;
        if (previous != null) {
            // A P frame carries a key and interests and says nothing about a name or a portrait, so a
            // record rebuilt around a fresh sighting keeps what this phone already checked. The
            // seven-argument constructor sets the name fields to empty values, which is why a name
            // could be verified and then read back as "" a moment later.
            boolean named = !incoming.username().isEmpty();
            profile = new PeerProfile(incoming.identityHash(),
                    incoming.publicKey() != null ? incoming.publicKey() : previous.publicKey(),
                    incoming.interests().isEmpty() ? previous.interests() : incoming.interests(),
                    incoming.observedAtMillis(), incoming.lastSeenMillis(),
                    incoming.distanceBucket(), incoming.direct())
                    .withName(named ? incoming.username() : previous.username(),
                            named ? incoming.photoDigest() : previous.photoDigest(),
                            named ? incoming.profileAtMillis() : previous.profileAtMillis(),
                            named ? incoming.profileVerified() : previous.profileVerified());
        }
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

    /**
     * Confirms that a message this node sent has reached its recipient, which stops the envelope
     * from being offered on every later exchange.
     *
     * @return true when this call changed the stored state
     */
    public synchronized boolean markDelivered(String messageIdHex) {
        if (messageIdHex == null || messageIdHex.isEmpty()) {
            return false;
        }
        boolean removed = envelopes.remove(messageIdHex) != null;
        boolean marked = false;
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            if (message.id().equals(messageIdHex)
                    && MessageRecord.STATE_QUEUED.equals(message.state())) {
                messages.set(i, new MessageRecord(message.id(), message.peerId(),
                        message.direction(), message.text(), message.createdAtMillis(),
                        MessageRecord.STATE_DELIVERED));
                marked = true;
                break;
            }
        }
        if (removed || marked) {
            save();
        }
        return removed || marked;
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
        for (String id : expired) {
            acknowledgements.remove(id);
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

    /** The generations this phone holds for a room, or null when it holds none yet. */
    public synchronized RoomKeyRing roomRing(String roomId) {
        RoomKeyBox box = roomKeys.get(roomId);
        return box == null ? null : box.ring;
    }

    /** The membership stamp the room's current generation was minted or accepted for. */
    public synchronized String roomKeyStamp(String roomId) {
        RoomKeyBox box = roomKeys.get(roomId);
        return box == null ? "" : box.stamp;
    }

    /**
     * Remembers a new set of generations for a room. Passing a ring that is not newer than what is
     * already stored is allowed — the ring itself decides which keys it keeps — but the stamp only ever
     * describes the membership the newest generation was built for.
     */
    /**
     * Drops any room key this phone was holding for a room. A room is a channel and has no key; a
     * chat that became a room, or a room that was never sealed, must not leave one behind for
     * something to find and use.
     */
    public synchronized void forgetRoomRing(String roomId) {
        if (roomKeys.remove(roomId) != null) {
            save();
        }
    }

    public synchronized void putRoomRing(String roomId, RoomKeyRing ring, String stamp) {
        if (roomId == null || ring == null) {
            return;
        }
        roomKeys.put(roomId, new RoomKeyBox(ring, stamp == null ? "" : stamp));
        save();
    }

    /** Every room this phone holds a key for, for the backup and for an honest diagnostics line. */
    public synchronized int keyedRoomCount() {
        return roomKeys.size();
    }

    /** How many sealed bodies are waiting for a key that has not arrived. */
    public synchronized int heldCount() {
        return held.size();
    }

    /** The sealed bodies waiting for a key, newest last, for the backup file. */
    public synchronized List<SealedHold.Body> heldBodies() {
        return new ArrayList<SealedHold.Body>(held.bodies());
    }

    private void hold(String sealed, GroupId room, String senderId, long nowMillis) {
        // Bodies past their lifetime are dropped before the new one is added, so a hold can never
        // grow past its cap by one arrival and then wait for the next save to shrink again.
        held = held.expiredAt(nowMillis).with(new SealedHold.Body(sealed, room, senderId, nowMillis));
    }

    /**
     * Opens every held body that this ring can read, stores the room lines, and keeps the rest waiting.
     *
     * <p>Called when a key generation is adopted. A line recovered here is stored with the instant it was
     * sent, so a conversation that arrives late still sorts into the place it belongs rather than at the
     * bottom of the transcript.
     */
    public synchronized List<MessageRecord> flushHeld(RoomKeyRing ring, long nowMillis) {
        if (ring == null || held.isEmpty()) {
            return Collections.emptyList();
        }
        SealedHold.Drain drain = held.openWith(ring);
        held = drain.remaining().expiredAt(nowMillis);
        ArrayList<MessageRecord> recovered = new ArrayList<MessageRecord>();
        for (SealedHold.Opened opened : drain.opened()) {
            // The envelope's own send instant died with the envelope; its arrival is the one clock this
            // phone honestly has for a line recovered from the hold.
            MessageRecord line = roomLine(opened.text(), opened.body().senderId(),
                    opened.body().wireId(), opened.body().arrivedAtMillis(), true);
            if (line == null) {
                continue;
            }
            messages.add(line);
            recovered.add(line);
        }
        if (!recovered.isEmpty()) {
            sortMessages();
            trimMessages();
            pruneProfiles();
            save();
        } else {
            save();
        }
        return recovered;
    }

    /**
     * Turns a decrypted room line into a stored message, or null when it is not a room line at all.
     *
     * <p>Used both by the ordinary receive path and by a release from the hold, so a recovered line and a
     * line that arrived on time are stored by exactly the same rules.
     */
    private static MessageRecord roomLine(String text, String senderId, String storeAsId,
            long sentAtMillis, boolean sealed) {
        if (text == null || !RoomMessage.looksLikeRoomMessage(text)) {
            return null;
        }
        // `sealed` no longer decides whether a room line is stored — a channel's line was never sealed —
        // but it still records which shape arrived, so a reader of this history can tell them apart.
        RoomMessage line = RoomMessage.decode(text);
        ArrayList<String> audience = new ArrayList<String>(line.audience().size());
        for (Identity member : line.audience()) {
            audience.add(member.identityHash());
        }
        // An envelope arriving now keeps its wire id, so a receipt for that envelope still names this
        // line; a body released from the hold has no envelope left, and the line's own id is then the
        // only stable name it can have.
        String storedId = storeAsId == null || storeAsId.isEmpty() ? digestOf(text) : storeAsId;
        return new MessageRecord(storedId, senderId, MessageRecord.DIRECTION_IN, line.body(),
                sentAtMillis, MessageRecord.STATE_RECEIVED, line.room().value(), audience,
                Collections.<MessageRecord.Part>emptyList());
    }

    /**
     * A stable name for a line that has no envelope left.
     *
     * <p>The same sealed body always opens to the same words, so hashing the words gives the same id for
     * that line every time it is recovered, and a body released twice cannot become two messages.
     */
    private static String digestOf(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(Character.forDigit((value >> 4) & 0xf, 16));
                hex.append(Character.forDigit(value & 0xf, 16));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is part of every Java platform", impossible);
        }
    }

    /** This phone's own signed profile frame, or empty when no name has been chosen. */
    public synchronized String myProfile() {
        return myProfile;
    }

    /** When this phone's name was set, by this phone's clock; zero when it has never been set. */
    public synchronized long myProfileAtMillis() {
        return myProfileAtMillis;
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
        if (profile == null || !profile.hasPublicKey()) {
            return null;
        }
        Envelope envelope = CryptoBox.seal(plaintext, profile.publicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopeIds.contains(id)) {
            return null;
        }
        markSeen(id);
        enqueue(envelope);
        save();
        return id;
    }

    public synchronized String sendMessage(String peerId, String text, long nowMillis) {
        PeerProfile profile = profiles.get(peerId);
        if (profile == null || !profile.hasPublicKey()) {
            throw new IllegalStateException("This peer has not shared a public key yet");
        }
        Envelope envelope = CryptoBox.seal(text.trim(), profile.publicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopeIds.contains(id)) {
            throw new IllegalStateException("Message identifier collision");
        }
        markSeen(id);
        enqueue(envelope);
        messages.add(new MessageRecord(id, peerId, MessageRecord.DIRECTION_OUT,
                text.trim(), nowMillis, MessageRecord.STATE_QUEUED));
        trimMessages();
        save();
        return id;
    }

    /**
     * Says something in a room: one sealed copy per member, all carrying the same room id, the same
     * audience and the same words, each with its own wire id so its own receipt can be attributed.
     *
     * <p>Sealing per member is what makes the room private without a shared secret to hand around:
     * nothing on the wire identifies the room, and a phone that relays the copies learns only that
     * some envelopes passed through. It also means the room's size costs bytes once per member,
     * which is the honest price of not trusting a key server.
     */
    public synchronized MessageRecord sendRoomMessage(String roomIdHex, String text,
            List<PeerProfile> recipients, RoomKeyRing ring, long nowMillis) {
        if (recipients == null || recipients.isEmpty()) {
            throw new IllegalStateException("Nobody is in range to receive it yet");
        }
        GroupId room;
        try {
            room = GroupId.of(roomIdHex);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalStateException("This room id is not valid", invalid);
        }
        ArrayList<String> audience = new ArrayList<String>(recipients.size());
        for (PeerProfile recipient : recipients) {
            if (recipient != null && recipient.hasPublicKey()) {
                audience.add(recipient.identityHash());
            }
        }
        if (audience.isEmpty()) {
            throw new IllegalStateException("Nobody in range has shared a key yet");
        }
        ArrayList<Identity> members = new ArrayList<Identity>(audience.size());
        for (String hash : audience) {
            members.add(Identity.fromIdentityHash(hash));
        }
        String body = RoomMessage.of(room, members, text).encode();
        if (ring != null) {
            // Two layers, two jobs: the envelope says which phone may receive this, the room key says
            // which people may read it. A removed member still addressed by a stale profile learns
            // nothing, and a relay that forwards the envelope cannot open either layer.
            body = RoomSeal.seal(room, body, ring.current());
        }
        ArrayList<MessageRecord.Part> parts = new ArrayList<MessageRecord.Part>(audience.size());
        for (PeerProfile recipient : recipients) {
            if (recipient == null || !recipient.hasPublicKey()) {
                continue;
            }
            Envelope envelope = CryptoBox.seal(body, recipient.publicKey(), vault, nowMillis);
            String wireId = envelope.messageIdHex();
            if (seenEnvelopeIds.contains(wireId)) {
                throw new IllegalStateException("Message identifier collision");
            }
            markSeen(wireId);
            enqueue(envelope);
            parts.add(new MessageRecord.Part(wireId, recipient.identityHash(), 0L));
        }
        String id = randomId();
        MessageRecord record = new MessageRecord(id, "", MessageRecord.DIRECTION_OUT,
                text.trim(), nowMillis, MessageRecord.STATE_QUEUED, roomIdHex, audience, parts);
        messages.add(record);
        trimMessages();
        save();
        return record;
    }

    /** A marker this phone wrote about somebody's presence: no envelope, no sender, no receipt. */
    public synchronized void addSystemLine(String roomIdHex, String text, long atMillis) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        messages.add(new MessageRecord(randomId(), "", MessageRecord.DIRECTION_SYS,
                text.trim(), atMillis, MessageRecord.STATE_RECEIVED, roomIdHex,
                Collections.<String>emptyList(), Collections.<MessageRecord.Part>emptyList()));
        trimMessages();
        save();
    }

    /**
     * Records one member's confirmation of one sealed copy.
     *
     * @return true when this call changed the stored state, so the caller can log a real event
     *         rather than a repeat.
     */
    public synchronized boolean applyReceipt(String wireId, String ackerId, long nowMillis) {
        if (wireId == null || ackerId == null) {
            return false;
        }
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            MessageRecord.Part part = message.partFor(wireId);
            if (part == null) {
                continue;
            }
            if (!part.memberId().equals(ackerId)) {
                // A copy sealed for one member cannot be confirmed by another.
                return false;
            }
            if (part.received()) {
                return false;
            }
            messages.set(i, message.withReceipt(wireId, nowMillis));
            envelopes.remove(wireId);
            save();
            return true;
        }
        // A direct message has one copy and no parts: its wire id is the message id, and the only
        // identity allowed to confirm it is the one it was addressed to.
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            if (message.inRoom() || !message.id().equals(wireId)) {
                continue;
            }
            if (!message.peerId().equals(ackerId)
                    || !MessageRecord.STATE_QUEUED.equals(message.state())) {
                return false;
            }
            messages.set(i, message.withState(MessageRecord.STATE_DELIVERED));
            envelopes.remove(wireId);
            save();
            return true;
        }
        // A control frame -- a name, a portrait request -- is an envelope without a message record, so
        // no loop above can find it. A receipt for one retires it here. Without this the frame was
        // re-sent on every cycle for ever and the pending count never fell.
        if (envelopes.remove(wireId) != null) {
            save();
            return true;
        }
        return false;
    }

    /**
     * Handles a decrypted or relayed envelope. Envelopes addressed to another identity are
     * stored as opaque ciphertext for forwarding.
     *
     * <p>Four things can come out of an envelope opened here: nothing new (a duplicate, or a copy we
     * merely relay), an ordinary message, a room line, or a membership frame. The membership frame is
     * returned rather than acted on, because deciding what a frame means needs the controller's view
     * of who is who, and storage's job is only to say what arrived.
     */
    public synchronized Received receiveEnvelope(Envelope envelope, long nowMillis)
            throws CryptoBox.CryptoException {
        String id = envelope.messageIdHex();
        if (envelope.recipientIdHex().equals(vault.identityHash())
                && blockedIds.contains(envelope.senderIdHex())) {
            // Refused at the door: not decrypted, not stored, not acknowledged. Silence is the only
            // answer a blocked phone gets, and it is indistinguishable from a phone out of range.
            return Received.blocked(envelope.senderIdHex());
        }
        if (seenEnvelopeIds.contains(id)) {
            if (envelope.recipientIdHex().equals(vault.identityHash())) {
                // The sender is still offering an envelope this phone already has, which means the
                // receipt it owes has not arrived yet: a receipt is worth repeating for as long as
                // the message is worth repeating, and a lost one therefore heals itself.
                PendingAck owed = acknowledgements.get(id);
                acknowledgements.put(id, owed == null
                        ? new PendingAck(CryptoBox.receiptFrame(id, vault), nowMillis)
                        : new PendingAck(owed.frame, nowMillis));
                capAcknowledgements();
            }
            return Received.duplicate(envelope.senderIdHex());
        }
        if (!envelope.recipientIdHex().equals(vault.identityHash())) {
            // Relay-only traffic remains opaque ciphertext and is never decrypted here.
            markSeen(id);
            enqueue(envelope);
            save();
            return Received.relayed(envelope.senderIdHex());
        }
        CryptoBox.Opened opened = CryptoBox.open(envelope, vault, nowMillis);
        markSeen(id);
        acknowledgements.put(id, new PendingAck(CryptoBox.receiptFrame(id, vault), nowMillis));
        capAcknowledgements();
        // The sender was here in the cryptographic sense whether or not what it said is a message.
        PeerProfile previous = profiles.get(opened.senderId());
        Set<String> observed = previous == null
                ? Collections.<String>emptySet() : previous.interests();
        // An opened envelope proves the sender is here, but it says nothing about a name. Rebuilding
        // the record from the seven-argument constructor would blank the name this phone already
        // checked, so an existing record is only marked as seen.
        profiles.put(opened.senderId(), previous != null && previous.hasPublicKey()
                ? previous.withSeen(nowMillis, previous.distanceBucket(), true)
                : new PeerProfile(opened.senderId(), envelope.senderPublicKey(), observed, nowMillis,
                        nowMillis, previous == null ? 2 : previous.distanceBucket(), true));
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
        if (RoomFrame.looksLikeRoomFrame(opened.text())) {
            RoomFrame frame = RoomFrame.decode(opened.text());
            pruneProfiles();
            save();
            return Received.frame(opened.senderId(), frame);
        }
        if (RoomKeyFrame.looksLikeRoomKeyFrame(opened.text())) {
            RoomKeyFrame keyFrame = RoomKeyFrame.decode(opened.text());
            pruneProfiles();
            save();
            return Received.key(opened.senderId(), keyFrame);
        }
        String text = opened.text();
        boolean sealed = RoomSeal.looksSealed(text);
        if (sealed) {
            // A sealed room body: the words are only readable with the room's key, whatever the
            // envelope's recipient thinks of the sender.
            GroupId sealedRoom = RoomSeal.roomOf(text);
            RoomKeyBox box = roomKeys.get(sealedRoom.value());
            String sealedBody = text;
            if (box == null) {
                hold(sealedBody, sealedRoom, opened.senderId(), nowMillis);
                pruneProfiles();
                save();
                return Received.unkeyed(opened.senderId(), sealedRoom.value());
            }
            try {
                text = RoomSeal.open(text, box.ring);
            } catch (IllegalStateException cannotOpen) {
                hold(sealedBody, sealedRoom, opened.senderId(), nowMillis);
                pruneProfiles();
                save();
                return Received.unkeyed(opened.senderId(), sealedRoom.value());
            }
        }
        // A room line is either sealed under a two-person room's key or plain, because a room of three or
        // more is a channel and holds no key. Both shapes are read here: the envelope has already proved
        // who sent it, and the line names its own room, so an unsealed body is a channel message rather
        // than an unverifiable one. What the room key adds is privacy inside the room, and a channel does
        // not have any — which is what the room's own copy says.
        MessageRecord stored = roomLine(text, opened.senderId(), id, opened.createdAtMillis(), sealed);
        if (stored == null) {
            stored = new MessageRecord(id, opened.senderId(), MessageRecord.DIRECTION_IN,
                    text, opened.createdAtMillis(), MessageRecord.STATE_RECEIVED);
        }
        messages.add(stored);
        trimMessages();
        pruneProfiles();
        save();
        return Received.message(opened.senderId(), stored);
    }

    /** Opaque relaying must not decrypt; used when a stored envelope is received. */
    public synchronized boolean rememberRelayedEnvelope(String wire) {
        try {
            Envelope envelope = Envelope.fromWire(wire);
            if (seenEnvelopeIds.contains(envelope.messageIdHex())) {
                return false;
            }
            markSeen(envelope.messageIdHex());
            enqueue(envelope);
            save();
            return true;
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    public synchronized List<Envelope> pendingEnvelopes(long nowMillis, int maximum,
                                                        String excludeSenderId) {
        long cutoff = nowMillis - ENVELOPE_LIFETIME_MILLIS;
        ArrayList<Envelope> result = new ArrayList<Envelope>();
        ArrayList<String> expired = new ArrayList<String>();
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            try {
                Envelope envelope = Envelope.fromWire(entry.getValue());
                if (envelope.expiresAtMillis() < nowMillis
                        || envelope.createdAtMillis() < cutoff) {
                    expired.add(entry.getKey());
                    continue;
                }
                if (excludeSenderId != null
                        && excludeSenderId.equals(envelope.senderIdHex())) {
                    continue;
                }
                if (result.size() < maximum) {
                    result.add(envelope);
                }
            } catch (IllegalArgumentException invalid) {
                expired.add(entry.getKey());
            }
        }
        if (!expired.isEmpty()) {
            for (String id : expired) {
                envelopes.remove(id);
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

    private void enqueue(Envelope envelope) {
        if (envelope.expiresAtMillis() < System.currentTimeMillis()) {
            return;
        }
        envelopes.put(envelope.messageIdHex(), envelope.toWire());
        while (envelopes.size() > MAX_ENVELOPES) {
            String oldest = envelopes.keySet().iterator().next();
            envelopes.remove(oldest);
        }
    }

    private void markSeen(String id) {
        seenEnvelopeIds.add(id);
        while (seenEnvelopeIds.size() > MAX_SEEN) {
            String oldest = seenEnvelopeIds.iterator().next();
            seenEnvelopeIds.remove(oldest);
        }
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
                    String wire = envelopeArray.getString(i);
                    try {
                        Envelope envelope = Envelope.fromWire(wire);
                        envelopes.put(envelope.messageIdHex(), wire);
                    } catch (IllegalArgumentException ignored) {
                        // Drop a corrupt cached envelope rather than failing the whole store.
                    }
                }
            }
            JSONArray seenArray = root.optJSONArray("seen");
            if (seenArray != null) {
                for (int i = 0; i < seenArray.length(); i++) {
                    seenEnvelopeIds.add(seenArray.getString(i));
                }
            }
            JSONArray heldArray = root.optJSONArray("held");
            if (heldArray != null) {
                for (int i = 0; i < heldArray.length(); i++) {
                    JSONObject item = heldArray.getJSONObject(i);
                    try {
                        held = held.with(new SealedHold.Body(item.getString("sealed"),
                                GroupId.of(item.getString("room")), item.getString("sender"),
                                item.optLong("at", 0L)));
                    } catch (IllegalArgumentException ignored) {
                        // A body that no longer parses is a body that could never have opened.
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
            JSONObject keyObject = root.optJSONObject("roomKeys");
            if (keyObject != null) {
                Iterator<String> keyedRooms = keyObject.keys();
                while (keyedRooms.hasNext()) {
                    String roomId = keyedRooms.next();
                    JSONObject item = keyObject.optJSONObject(roomId);
                    if (item == null) {
                        continue;
                    }
                    ArrayList<RoomKey> generations = new ArrayList<RoomKey>();
                    JSONArray generationArray = item.optJSONArray("keys");
                    if (generationArray != null) {
                        for (int i = 0; i < generationArray.length(); i++) {
                            JSONObject entry = generationArray.getJSONObject(i);
                            try {
                                generations.add(RoomKey.decode(entry.optInt("epoch", 0),
                                        entry.getString("key")));
                            } catch (IllegalArgumentException corrupt) {
                                // A generation that cannot be read is dropped; the others still open.
                            }
                        }
                    }
                    if (!generations.isEmpty()) {
                        roomKeys.put(roomId, new RoomKeyBox(RoomKeyRing.restore(generations),
                                item.optString("stamp", "")));
                    }
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Sidle's encrypted local state is unreadable", failure);
        }
    }

    /**
     * The whole store as JSON, schema 4. One builder for saving, exporting and restoring, so a
     * backup cannot drift away from what the app actually writes.
     */
    private JSONObject toJson() throws JSONException {
        JSONObject root = new JSONObject();
        root.put("version", 7);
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
                item.put("ver", profile.profileVerified());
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
                JSONArray audience = new JSONArray();
                for (String member : message.audience()) {
                    audience.put(member);
                }
                item.put("aud", audience);
                JSONArray parts = new JSONArray();
                for (MessageRecord.Part part : message.parts()) {
                    JSONObject entry = new JSONObject();
                    entry.put("w", part.wireId());
                    entry.put("m", part.memberId());
                    entry.put("r", part.receivedAtMillis());
                    parts.put(entry);
                }
                item.put("parts", parts);
            }
            messageArray.put(item);
        }
        root.put("messages", messageArray);

        JSONArray envelopeArray = new JSONArray();
        for (String wire : envelopes.values()) {
            envelopeArray.put(wire);
        }
        root.put("envelopes", envelopeArray);

        JSONArray heldArray = new JSONArray();
        for (SealedHold.Body body : held.bodies()) {
            JSONObject item = new JSONObject();
            item.put("sealed", body.sealed());
            item.put("room", body.room().value());
            item.put("sender", body.senderId());
            item.put("at", body.arrivedAtMillis());
            heldArray.put(item);
        }
        root.put("held", heldArray);
        if (!myProfile.isEmpty()) {
            root.put("myProfile", myProfile);
            root.put("myProfileAt", myProfileAtMillis);
        }

        JSONArray seenArray = new JSONArray();
        for (String id : seenEnvelopeIds) {
            seenArray.put(id);
        }
        root.put("seen", seenArray);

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

        JSONObject keyObject = new JSONObject();
        for (Map.Entry<String, RoomKeyBox> entry : roomKeys.entrySet()) {
            JSONObject item = new JSONObject();
            item.put("stamp", entry.getValue().stamp);
            JSONArray generationArray = new JSONArray();
            for (int epoch = 0; epoch <= entry.getValue().ring.currentEpoch(); epoch++) {
                RoomKey generation = entry.getValue().ring.keyFor(epoch);
                if (generation == null) {
                    continue;
                }
                JSONObject generationItem = new JSONObject();
                generationItem.put("epoch", generation.epoch());
                generationItem.put("key", generation.encodedKey());
                generationArray.put(generationItem);
            }
            item.put("keys", generationArray);
            keyObject.put(entry.getKey(), item);
        }
        root.put("roomKeys", keyObject);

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
            return root.toString(2);
        } catch (JSONException failure) {
            throw new IllegalStateException("Sidle could not build the backup", failure);
        }
    }

    /**
     * Merges a backup into this phone's store and leaves everything already here alone.
     *
     * <p>Restoring is a union, not a replacement: a message that is already stored keeps the state
     * it has (including its receipts), a room that exists keeps its current name and roster, and a
     * profile keeps the public key this phone learned by itself. Restore therefore can never make a
     * phone forget a key, and restoring the same file twice changes nothing.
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
            int addedKeys = 0;
            JSONArray profileArray = root.optJSONArray("profiles");
            if (profileArray != null) {
                for (int i = 0; i < profileArray.length(); i++) {
                    PeerProfile profile = restoreProfile(profileArray.getJSONObject(i));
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
            addedKeys = mergeRoomKeys(root.optJSONObject("roomKeys"));
            sortMessages();
            trimMessages();
            save();
            return addedMessages + " messages, " + addedRooms + " rooms, " + addedProfiles
                    + " peers, " + addedKeys + " room keys restored";
        } catch (JSONException malformed) {
            throw new IllegalStateException("That file is not a Sidle backup", malformed);
        }
    }

    /**
     * Merges the room keys of a backup into the ones this phone holds, keeping every generation either
     * side has. A restore that dropped a generation would leave messages this phone can no longer
     * open, so the union is not a convenience here — it is the only correct answer. Older backups carry
     * no keys at all, and importing one simply adds none.
     */
    private int mergeRoomKeys(JSONObject keyObject) {
        if (keyObject == null) {
            return 0;
        }
        int added = 0;
        Iterator<String> roomIds = keyObject.keys();
        while (roomIds.hasNext()) {
            String roomId = roomIds.next();
            JSONObject item = keyObject.optJSONObject(roomId);
            if (item == null) {
                continue;
            }
            RoomKeyBox existing = roomKeys.get(roomId);
            ArrayList<RoomKey> generations = new ArrayList<RoomKey>();
            if (existing != null) {
                for (int epoch = 0; epoch <= existing.ring.currentEpoch(); epoch++) {
                    RoomKey held = existing.ring.keyFor(epoch);
                    if (held != null) {
                        generations.add(held);
                    }
                }
            }
            JSONArray generationArray = item.optJSONArray("keys");
            if (generationArray != null) {
                for (int i = 0; i < generationArray.length(); i++) {
                    JSONObject entry = generationArray.optJSONObject(i);
                    if (entry == null) {
                        continue;
                    }
                    RoomKey imported;
                    try {
                        imported = RoomKey.decode(entry.optInt("epoch", 0), entry.getString("key"));
                    } catch (IllegalArgumentException corrupt) {
                        continue;
                    } catch (JSONException corrupt) {
                        continue;
                    }
                    boolean known = false;
                    for (RoomKey generation : generations) {
                        if (generation.epoch() == imported.epoch()
                                && generation.keyId().equals(imported.keyId())) {
                            known = true;
                            break;
                        }
                    }
                    if (!known) {
                        generations.add(imported);
                        added++;
                    }
                }
            }
            String stamp = existing == null ? item.optString("stamp", "") : existing.stamp;
            if (!generations.isEmpty()) {
                roomKeys.put(roomId, new RoomKeyBox(RoomKeyRing.restore(generations), stamp));
            }
        }
        return added;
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
        return new PeerProfile(id, key, peerInterests, item.optLong("obs"), item.optLong("seen"),
                item.optInt("bucket", 2), item.optBoolean("direct", false),
                item.optString("name", ""), item.optString("photo", ""),
                item.optLong("pat", 0L), item.optBoolean("ver", false));
    }

    private static MessageRecord restoreMessage(JSONObject item) throws JSONException {
        ArrayList<String> audience = new ArrayList<String>();
        JSONArray audienceArray = item.optJSONArray("aud");
        if (audienceArray != null) {
            for (int j = 0; j < audienceArray.length(); j++) {
                audience.add(audienceArray.getString(j));
            }
        }
        ArrayList<MessageRecord.Part> parts = new ArrayList<MessageRecord.Part>();
        JSONArray partArray = item.optJSONArray("parts");
        if (partArray != null) {
            for (int j = 0; j < partArray.length(); j++) {
                JSONObject part = partArray.getJSONObject(j);
                parts.add(new MessageRecord.Part(part.getString("w"), part.getString("m"),
                        part.optLong("r", 0L)));
            }
        }
        return new MessageRecord(item.getString("id"), item.getString("peer"),
                item.getString("dir"), item.getString("text"), item.getLong("at"),
                item.getString("state"), item.optString("room", ""), audience, parts);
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
        // Blobs written before the two kinds were told apart carry no kind at all; the core restores
        // those as private chats and turns any that hold three or more joined people into rooms.
        return RoomRecord.restore(item.getString("id"), item.optString("name", "Room"),
                item.optString("kind", GroupChat.Kind.PRIVATE.name()),
                item.optLong("at"), item.optLong("named", item.optLong("at")),
                item.optString("by", ""), members);
    }

    /**
     * What came out of one envelope. Exactly one of {@link #message} and {@link #frame} is set, and
     * both are null when nothing new arrived.
     */
    public static final class Received {
        public static final int DUPLICATE = 0;
        public static final int RELAYED = 1;
        public static final int MESSAGE = 2;
        public static final int FRAME = 3;
        public static final int BLOCKED = 4;
        /** A room key generation, wrapped for this phone. */
        public static final int KEY = 5;
        /** A sealed room message this phone holds no generation for: read nothing, stored nothing. */
        public static final int UNKEYED = 6;
        /** A signed statement of a peer's own name: checked by the controller, not by storage. */
        public static final int PROFILE = 7;
        /** A photo request, or one piece of a photo: still on the wire form, for the controller to act on. */
        public static final int PHOTO = 9;

        public final int kind;
        public final String senderId;
        public final MessageRecord message;
        public final RoomFrame frame;
        public final RoomKeyFrame keyFrame;
        /** Set for {@link #UNKEYED}: the room whose key is missing. */
        public final String unreadableRoom;
        /** Set for {@link #PROFILE}: the frame text, with its signature still attached. */
        public final String profileText;
        /** Set for {@link #PHOTO}: a request or a piece, still encoded as it travelled. */
        public final String photoText;

        private Received(int kind, String senderId, MessageRecord message, RoomFrame frame,
                RoomKeyFrame keyFrame, String unreadableRoom, String profileText) {
            this(kind, senderId, message, frame, keyFrame, unreadableRoom, profileText, null);
        }

        private Received(int kind, String senderId, MessageRecord message, RoomFrame frame,
                RoomKeyFrame keyFrame, String unreadableRoom, String profileText, String photoText) {
            this.kind = kind;
            this.senderId = senderId;
            this.message = message;
            this.frame = frame;
            this.keyFrame = keyFrame;
            this.unreadableRoom = unreadableRoom;
            this.profileText = profileText;
            this.photoText = photoText;
        }

        static Received duplicate(String senderId) {
            return new Received(DUPLICATE, senderId, null, null, null, null, null);
        }

        static Received relayed(String senderId) {
            return new Received(RELAYED, senderId, null, null, null, null, null);
        }

        static Received message(String senderId, MessageRecord message) {
            return new Received(MESSAGE, senderId, message, null, null, null, null);
        }

        static Received blocked(String senderId) {
            return new Received(BLOCKED, senderId, null, null, null, null, null);
        }

        static Received frame(String senderId, RoomFrame frame) {
            return new Received(FRAME, senderId, null, frame, null, null, null);
        }

        static Received key(String senderId, RoomKeyFrame keyFrame) {
            return new Received(KEY, senderId, null, null, keyFrame, null, null);
        }

        static Received profile(String senderId, String profileText) {
            return new Received(PROFILE, senderId, null, null, null, null, profileText);
        }

        static Received unkeyed(String senderId, String roomId) {
            return new Received(UNKEYED, senderId, null, null, null, roomId, null);
        }

        static Received photo(String senderId, String photoText) {
            return new Received(PHOTO, senderId, null, null, null, null, null, photoText);
        }

        /** True when this envelope carried something new and addressed to this phone. */
        public boolean isNew() {
            return kind == MESSAGE || kind == FRAME || kind == KEY || kind == PROFILE
                    || kind == PHOTO;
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

    /** A room's generations and the membership stamp its newest one was built for. */
    private static final class RoomKeyBox {
        private final RoomKeyRing ring;
        private final String stamp;

        RoomKeyBox(RoomKeyRing ring, String stamp) {
            this.ring = ring;
            this.stamp = stamp;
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
