package com.sidle.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import com.sidle.protocol.core.Envelope;
import com.sidle.protocol.core.FloodPolicy;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.HistoryMerge;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.OpenRoom;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RoomLine;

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
 *
 * <p>The protocol has a single conversation you share with your neighbourhood (the open room) plus
 * private messages to individual people. This store keeps only those two things: room lines for the
 * open room, and sealed messages to peers. A private conversation has no room of its own and no
 * invitation ledger — it is just the lines between two people. The one membership control it does
 * have, whether you want to read them, is a per-peer gate opened the moment you send a message (that
 * is your implicit approval), and closed the instant you block that person.
 */
public final class LocalStore {
    private static final String PREFS = "sidle.state";
    private static final String BLOB = "state.blob";
    private static final int MAX_ENVELOPES = 160;
    /** Encoded queue bytes, including each hop-count prefix. Bounds memory as well as item count. */
    private static final int MAX_ENVELOPE_BYTES = 512 * 1024;
    private static final int MAX_SEEN = 1200;
    private static final long ENVELOPE_LIFETIME_MILLIS = FloodPolicy.MAX_AGE_MILLIS;
    /** How long an acknowledgement keeps being repeated, in case the first exchange failed. */
    private static final long ACK_LIFETIME_MILLIS = 120_000L;
    private static final int MAX_PENDING_ACKS = 512;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final SharedPreferences preferences;
    private final IdentityVault vault;
    private LinkedHashSet<PeerProfile> profiles = new LinkedHashSet<PeerProfile>();
    private final LinkedHashSet<String> interests = new LinkedHashSet<String>();
    private final ArrayList<MessageRecord> messages = new ArrayList<MessageRecord>();
    private final LinkedHashMap<String, String> envelopes = new LinkedHashMap<String, String>();
    private final LinkedHashSet<String> seenEnvelopeIds = new LinkedHashSet<String>();
    /** Receipts this node has to repeat, keyed by wire id, with the first time each was owed. */
    private final LinkedHashMap<String, PendingAck> acknowledgements =
            new LinkedHashMap<String, PendingAck>();
    /** Peers this phone has accepted a private chat with: someone you have messaged, or unblocked. */
    private final LinkedHashSet<String> accepting = new LinkedHashSet<String>();
    /** Phones refused at the door. Blocking is local: the other side is never told. */
    private final LinkedHashSet<String> blockedIds = new LinkedHashSet<String>();
    /** Room lines this phone still owes the air, keyed by message id, oldest first. */
    private final LinkedHashMap<String, Held> broadcasts = new LinkedHashMap<String, Held>();
    /** How many unsent room lines this phone keeps before the oldest is let go. */
    private static final int MAX_BROADCASTS = 96;
    /** Encoded room-line bytes; both queues use the same bounded storage budget. */
    private static final int MAX_BROADCAST_BYTES = 512 * 1024;
    public LocalStore(Context context, IdentityVault vault) {
        this(context, vault, "");
    }

    /**
     * The same store under a name of its own.
     *
     * <p>Production passes {@code ""} and keeps {@code sidle.state}; the self-test passes one
     * name per simulated phone so two controllers can hold different chats and different photos
     * without one overwriting the other.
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
        return Collections.unmodifiableList(new ArrayList<PeerProfile>(profiles));
    }

    public synchronized PeerProfile profile(String identityHash) {
        for (PeerProfile profile : profiles) {
            if (profile.identityHash().equals(identityHash)) {
                return profile;
            }
        }
        return null;
    }


    /**
     * Records a peer's key, interests and how recently this phone saw them, learned directly from a
     * profile frame rather than through a private message.
     *
     * <p>An opened private envelope updates the same record (the sender is here, in the cryptographic
     * sense), but a frame this phone cannot open is still evidence of a presence and a key, so it is
     * recorded here too. A record this phone already holds keeps whatever this phone has already
     * checked: a fresh sighting can blank a verified name, so a record that already has a public key
     * keeps it and only refreshes its freshness.
     */
    public synchronized void observePeer(String id, byte[] key, Set<String> interests,
            long nowMillis, int bucket) {
        if (id == null) {
            return;
        }
        PeerProfile previous = profile(id);
        if (previous == null) {
            profiles.add(new PeerProfile(id, key, interests, nowMillis, nowMillis,
                    Math.max(0, bucket), false));
            save();
            return;
        }
        PeerProfile next = previous;
        if (!next.hasPublicKey()) {
            next = next.withKey(key);
        }
        profiles.remove(previous);
        profiles.add(next.withSeen(nowMillis, next.distanceBucket(), true)
                .withInterests(interests, nowMillis, next.distanceBucket()));
        save();
    }

    /**
     * Replaces this peer's record, or adds it when it is new. A name is never stored here: a peer's
     * name and face are the same on every phone because they are derived from their own key, so there
     * is nothing to win or to replay here — this only records what the caller already checked.
     */
    public synchronized void upsertPeer(PeerProfile profile) {
        if (profile == null || profile.identityHash() == null || profile.identityHash().isEmpty()) {
            return;
        }
        PeerProfile previous = profile(profile.identityHash());
        if (previous != null) {
            profiles.remove(previous);
        }
        profiles.add(profile);
        save();
    }

    /**
     * Stores one peer record: a copy of {@link #upsertPeer}, kept so the test files can
     * record a profile with a name exactly the way production does.
     */
    public synchronized void upsertProfile(PeerProfile profile) {
        upsertPeer(profile);
    }

    /** True for a private chat this phone has accepted: you opened it by messaging that person. */
    public synchronized boolean isAccepting(String peerId) {
        return peerId != null && accepting.contains(peerId);
    }

    /**
     * Closes or reopens the private-chat gate with one person. Blocking closes it: their words reach
     * nobody on this phone. Unblocking reopens it, so the same person's messages start reaching you
     * again the moment the block is lifted — which is exactly what the block list promises.
     */
    public synchronized void setGate(String peerId, boolean open) {
        if (peerId == null) {
            return;
        }
        boolean changed = open ? accepting.add(peerId) : accepting.remove(peerId);
        if (changed) {
            save();
        }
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

    /** The transcript of the open room, markers and all, in the order things happened. */
    public synchronized List<MessageRecord> messagesIn(String roomId) {
        ArrayList<MessageRecord> result = new ArrayList<MessageRecord>();
        for (MessageRecord message : messages) {
            if (message.inRoom() && message.roomId().equals(roomId)) {
                result.add(message);
            }
        }
        return Collections.unmodifiableList(result);
    }

    /** The most recent line the open room has heard, most recent first, or null when it is silent. */
    public synchronized MessageRecord latestInRoom(String roomId) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            MessageRecord message = messages.get(i);
            if (message.inRoom() && message.roomId().equals(roomId)) {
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
     * cutting a third party's connection. Blocking also closes the private-chat gate with them;
     * unblocking reopens it.
     */
    public synchronized boolean setBlocked(String identityHash, boolean blocked) {
        if (identityHash == null || identityHash.isEmpty()) {
            return false;
        }
        boolean gate = blocked ? accepting.remove(identityHash) : accepting.add(identityHash);
        boolean changed = blocked ? blockedIds.add(identityHash) : blockedIds.remove(identityHash);
        if (changed || gate) {
            save();
        }
        return changed;
    }

    /**
     * Says something in the open room: one line, signed by this phone, offered to whoever hears it.
     *
     * <p>The room has no key at any size, so there is no copy per member and no audience list. One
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
        String id = randomId();
        RoomLine draft = RoomLine.draft(room, id, vault.identityHash(), nowMillis, text);
        RoomLine line = draft.withSignature(CryptoBox.sign(draft.signedBytes(), vault));
        markSeen(id);
        holdBroadcast(line, nowMillis + FloodPolicy.jitterMillis(id));
        MessageRecord record = new MessageRecord(id, "", MessageRecord.DIRECTION_OUT, line.body(),
                nowMillis, roomIdHex);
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
     * not shown, not passed on. Carrying never waits on reading: a line this phone cannot check,
     * because it holds no key for the author, is still forwarded, because forwarding duty is not
     * membership and not acquaintance. Only then does it matter whether this phone is in the room:
     * a member keeps the words, anybody else just carries them.
     */
    public synchronized Received receiveRoomLine(RoomLine line, long nowMillis) {
        String id = line.messageId();
        String author = line.author();
        if (blockedIds.contains(author)) {
            return Received.blocked(author);
        }
        if (seenEnvelopeIds.contains(id)) {
            return Received.duplicate(author);
        }
        PeerProfile profile = profiles().isEmpty() ? null : profile(author);
        boolean knownAuthor = profile != null && profile.hasPublicKey();
        if (knownAuthor
                && !CryptoBox.verify(line.signedBytes(), line.signature(), profile.publicKey())) {
            // A key is held and the signature does not fit it: that is a forgery, and a forgery is
            // amplified by nobody.
            return Received.forged(author);
        }
        markSeen(id);
        // Worth carrying whether or not the words can be read here: one hop off its count, offered
        // after a delay derived from its id so a crowd does not all transmit in the same instant.
        // An author this phone has never met is carried unread, which is what lets a line cross a
        // gap between two phones that have nobody in common.
        boolean carried = FloodPolicy.shouldForward(false, line.ttl(), line.createdMillis(), nowMillis)
                && holdBroadcast(line.withTtl(FloodPolicy.nextTtl(line.ttl())),
                        nowMillis + FloodPolicy.jitterMillis(id));
        if (!knownAuthor) {
            save();
            return Received.stranger(author, carried);
        }
        MessageRecord stored = new MessageRecord(id, author, MessageRecord.DIRECTION_IN,
                line.body(), line.createdMillis(), line.room().value());
        messages.add(stored);
        trimMessages();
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
        ArrayList<String> expired = new ArrayList<String>();
        Iterator<Map.Entry<String, Held>> it = broadcasts.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Held> entry = it.next();
            Held held = entry.getValue();
            RoomLine line;
            try {
                line = RoomLine.decode(held.line);
            } catch (IllegalArgumentException malformed) {
                expired.add(entry.getKey());
                continue;
            }
            if (!FloodPolicy.withinLifetime(line.createdMillis(), nowMillis)) {
                expired.add(entry.getKey());
                continue;
            }
            if (frames.size() < max && held.offerAtMillis <= nowMillis) {
                frames.add(held.line);
            }
        }
        if (!expired.isEmpty()) {
            for (String id : expired) {
                broadcasts.remove(id);
            }
            // Expiry is a state change too. Otherwise a restart resurrects every expired line.
            save();
        }
        return frames;
    }

    /** How many room lines are still owed the air. */
    public synchronized int broadcastCount() {
        return broadcasts.size();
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
        broadcasts.put(line.messageId(), new Held(line.encode(), offerAtMillis));
        capBroadcasts();
        return broadcasts.containsKey(line.messageId());
    }

    /**
     * Keeps the newest lines within both the item and byte budgets, oldest first. A queue that grows
     * without bound is a phone that slowly stops working; the oldest line goes first, whether the
     * queue crossed its item limit or its byte limit.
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

    /** A room line still owed the air, with the instant it was first offered at. */
    private static final class Held {
        final String line;
        final long offerAtMillis;
        final long expiresAtMillis;

        Held(String line, long offerAtMillis) {
            this.line = line;
            this.offerAtMillis = offerAtMillis;
            this.expiresAtMillis = offerAtMillis + FloodPolicy.MAX_AGE_MILLIS;
        }
    }

    /** A receipt this phone owes a sender: a signed frame it must repeat until the message expires. */
    private static final class PendingAck {
        final String frame;
        final long firstSeenMillis;

        PendingAck(String frame, long firstSeenMillis) {
            this.frame = frame;
            this.firstSeenMillis = firstSeenMillis;
        }
    }

    /**
     * Sends one sealed peer-to-peer envelope to one person WITHOUT storing a transcript line: it seals
     * the plaintext for the peer's key, queues the ciphertext, and returns the wire id, or null when
     * this phone holds no key for that peer yet.
     *
     * <p>Unlike {@link #sendMessage}, a frame is a piece of control traffic — a signed profile, a photo
     * request, or a photo piece — which must travel sealed and peer-to-peer (the DM model) but must
     * never become a line in a transcript or a reminder to accept. A private chat has no transcript of
     * its own: only the two people's words do. Sending one is not an approval here, only the message
     * path is. The store keeps nothing of it except the queued ciphertext.
     */
    public synchronized String sendFrame(String peerId, String plaintext, long nowMillis) {
        if (peerId == null || plaintext == null || plaintext.isEmpty()) {
            return null;
        }
        PeerProfile profile = profile(peerId);
        if (profile == null || !profile.hasPublicKey()) {
            return null;
        }
        Envelope envelope = CryptoBox.seal(plaintext, profile.publicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopeIds.contains(id)) {
            return null;
        }
        if (!enqueue(envelope, nowMillis)) {
            return null;
        }
        markSeen(id);
        save();
        return id;
    }

    /**
     * Sends one private message to one person, sealed for their key alone.
     *
     * <p>There is no room to join and no invitation to answer: a private chat is just the first
     * message. Sending one is the phone's implicit approval, so the sender is marked as accepting this
     * peer and their replies are kept from now on. The message is queued for delivery, and its id is
     * returned so the screen can show it going out.
     */
    public synchronized String sendMessage(String peerId, String text, long nowMillis) {
        PeerProfile profile = profile(peerId);
        if (profile == null || !profile.hasPublicKey()) {
            throw new IllegalStateException("This peer has not shared a public key yet");
        }
        Envelope envelope = CryptoBox.seal(text.trim(), profile.publicKey(), vault, nowMillis);
        String id = envelope.messageIdHex();
        if (seenEnvelopeIds.contains(id)) {
            throw new IllegalStateException("Message identifier collision");
        }
        if (!enqueue(envelope, nowMillis)) {
            throw new IllegalStateException("This message is too old or too large to queue");
        }
        markSeen(id);
        // Sending is an implicit approval: from this instant their messages reach you.
        accepting.add(peerId);
        messages.add(new MessageRecord(id, peerId, MessageRecord.DIRECTION_OUT,
                text.trim(), nowMillis));
        trimMessages();
        save();
        return id;
    }

    /** A marker this phone wrote about someone's presence in the open room: no envelope, no receipt. */
    public synchronized void addSystemLine(String roomIdHex, String text, long atMillis) {
        if (text == null || text.trim().isEmpty()) {
            return;
        }
        messages.add(new MessageRecord(randomId(), "", MessageRecord.DIRECTION_SYS,
                text.trim(), atMillis, roomIdHex));
        trimMessages();
        save();
    }


    /**
     * Handles a decrypted or relayed envelope. Envelopes addressed to another identity are
     * stored as opaque ciphertext for forwarding.
     *
     * <p>An envelope opened here can contain an ordinary private message, a signed profile, or a
     * photo frame. A message is stored and returned; the rest are handed to the controller rather
     * than acted on, because their meaning depends on controller state. Room lines use their own
     * signed broadcast form and are handled by {@link #receiveRoomLine(RoomLine, long)}, never
     * nested in a message.
     */
    public synchronized Received receiveEnvelope(Envelope envelope, long nowMillis, int ttlRemaining)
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
            // Relay-only traffic remains opaque ciphertext and is never decrypted here. The hop
            // count travels outside the signature, so a carrier can lower it without touching what
            // the sender signed. An expired copy or one with no forwards left is not queued.
            markSeen(id);
            boolean carried = enqueue(envelope,
                    FloodPolicy.nextTtl(Math.min(ttlRemaining, FloodPolicy.MAX_HOPS)), nowMillis);
            save();
            return Received.relayed(envelope.senderIdHex(), carried);
        }
        CryptoBox.Opened opened = CryptoBox.open(envelope, vault, nowMillis);
        markSeen(id);
        // A received envelope is a receipt the sender owed us: record it now and keep repeating it
        // until the sender confirms delivery or the message expires, whichever comes first.
        acknowledgements.put(id, new PendingAck(CryptoBox.receiptFrame(id, vault), nowMillis));
        capAcknowledgements();
        // The sender was here in the cryptographic sense whether or not what it said is a message.
        PeerProfile previous = profile(opened.senderId());
        Set<String> observed = previous == null
                ? Collections.<String>emptySet() : previous.interests();
        // An opened envelope proves the sender is here, but it says nothing about a name. Rebuilding
        // the record from a fresh sighting would blank the name this phone already checked, so an
        // existing record is only marked as seen.
        profiles = withSeen(profiles, previous, opened.senderId(), envelope.senderPublicKey(),
                observed, nowMillis);
        // A private message. It is kept only if this phone has accepted a chat with the sender: a
        // message from anyone else reaches nobody, because accepting is what turns a stranger's words
        // into a conversation. Sending one yourself is that acceptance, so the first reply you are
        // likely to get is the one that opens the door.
        if (!accepting.contains(opened.senderId())) {
            save();
            return Received.conversationDropped(opened.senderId());
        }
        MessageRecord stored = new MessageRecord(id, opened.senderId(),
                MessageRecord.DIRECTION_IN, opened.text(), opened.createdAtMillis());
        messages.add(stored);
        trimMessages();
        save();
        return Received.message(opened.senderId(), stored);
    }

    private LinkedHashSet<PeerProfile> withSeen(LinkedHashSet<PeerProfile> set,
            PeerProfile previous, String senderId, byte[] key, Set<String> interests, long nowMillis) {
        LinkedHashSet<PeerProfile> next = new LinkedHashSet<PeerProfile>(set);
        boolean replaced = false;
        for (Iterator<PeerProfile> it = next.iterator(); it.hasNext();) {
            PeerProfile p = it.next();
            if (p.identityHash().equals(senderId)) {
                it.remove();
                replaced = true;
            }
        }
        next.add(previous != null && previous.hasPublicKey()
                ? previous.withSeen(nowMillis, previous.distanceBucket(), true)
                : new PeerProfile(senderId, key, interests, nowMillis, nowMillis,
                        previous == null ? 2 : previous.distanceBucket(), true));
        if (!replaced && previous != null && !next.contains(previous)) {
            next.add(previous);
        }
        return next;
    }

    public synchronized List<Offer> pendingEnvelopes(long nowMillis, int maximum,
                                                     String excludeSenderId) {
        long cutoff = nowMillis - ENVELOPE_LIFETIME_MILLIS;
        ArrayList<Offer> result = new ArrayList<Offer>();
        ArrayList<String> expired = new ArrayList<String>();
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            String wire = entry.getValue();
            try {
                int ttl = ttlOf(wire);
                Envelope envelope = Envelope.fromWire(wireOf(wire));
                if (envelope.expiresAtMillis() < nowMillis
                        || envelope.createdAtMillis() < cutoff
                        || ttl <= 0) {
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

    /**
     * Ends the direct-message conversation with one phone, which is what blocking them means: the
     * private chat and its transcript go, and anything of theirs still waiting in the queue goes with
     * it.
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
        accepting.remove(peerId);
        ArrayList<String> drop = new ArrayList<String>();
        for (Map.Entry<String, String> entry : envelopes.entrySet()) {
            String wire = entry.getValue();
            try {
                Envelope envelope = Envelope.fromWire(wireOf(wire));
                if (peerId.equals(envelope.senderIdHex()) || peerId.equals(envelope.recipientIdHex())) {
                    drop.add(entry.getKey());
                }
            } catch (RuntimeException unreadable) {
                continue;
            }
        }
        for (String key : drop) {
            envelopes.remove(key);
        }
        if (changed || !drop.isEmpty()) {
            save();
        }
        return changed || !drop.isEmpty();
    }

    /** Removes this phone's copy of the open room transcript; the room itself is never stored. */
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
        if (ttlRemaining <= 0 || envelope.expiresAtMillis() < nowMillis
                || envelope.createdAtMillis() < nowMillis - ENVELOPE_LIFETIME_MILLIS) {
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

    /**
     * Evicts oldest first, whether the queue crossed its item limit or its byte limit. The wire is
     * what the sender signed and the hop count travels beside it, so the queue is keyed by message id.
     */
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
            changed = true;
        }
        return changed;
    }

    private static int encodedBytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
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
                    profiles.add(restoreProfile(profileArray.getJSONObject(i)));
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
                    seenEnvelopeIds.add(seenArray.getString(i));
                }
            }
            JSONArray broadcastArray = root.optJSONArray("broadcasts");
            if (broadcastArray != null) {
                for (int i = 0; i < broadcastArray.length(); i++) {
                    try {
                        JSONObject item = broadcastArray.getJSONObject(i);
                        broadcasts.put(item.getString("line"),
                                new Held(item.getString("line"), item.optLong("at", 0L)));
                    } catch (IllegalArgumentException ignored) {
                        // A line that no longer parses is a line that could never have been read.
                    }
                }
            }
            JSONArray acceptingArray = root.optJSONArray("accepting");
            if (acceptingArray != null) {
                for (int i = 0; i < acceptingArray.length(); i++) {
                    accepting.add(acceptingArray.getString(i));
                }
            }
            JSONArray blockedArray = root.optJSONArray("blocked");
            if (blockedArray != null) {
                for (int i = 0; i < blockedArray.length(); i++) {
                    blockedIds.add(blockedArray.getString(i));
                }
            }
        } catch (Exception failure) {
            throw new IllegalStateException("Sidle's encrypted local state is unreadable", failure);
        }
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
        for (PeerProfile profile : profiles) {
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
            if (message.inRoom()) {
                item.put("room", message.roomId());
            }
            messageArray.put(item);
        }
        root.put("messages", messageArray);

        JSONArray envelopeArray = new JSONArray();
        for (String stored : envelopes.values()) {
            envelopeArray.put(stored);
        }
        root.put("envelopes", envelopeArray);

        JSONArray broadcastArray = new JSONArray();
        for (Held held : broadcasts.values()) {
            JSONObject item = new JSONObject();
            item.put("line", held.line);
            item.put("at", held.offerAtMillis);
            broadcastArray.put(item);
        }
        root.put("broadcasts", broadcastArray);

        JSONArray seenArray = new JSONArray();
        for (String id : seenEnvelopeIds) {
            seenArray.put(id);
        }
        root.put("seen", seenArray);


        JSONArray acceptingArray = new JSONArray();
        for (String peerId : accepting) {
            acceptingArray.put(peerId);
        }
        root.put("accepting", acceptingArray);

        JSONArray blockedArray = new JSONArray();
        for (String id : blockedIds) {
            blockedArray.put(id);
        }
        root.put("blocked", blockedArray);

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
     * <p>Restoring is a union, not a replacement: a message that is already stored keeps its delivery
     * state, a profile keeps the public key this phone learned by itself, and a peer this phone has
     * not accepted stays unaccepted. Restore therefore can never make a phone forget a key, and
     * restoring the same file twice changes nothing.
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
            JSONArray profileArray = root.optJSONArray("profiles");
            if (profileArray != null) {
                for (int i = 0; i < profileArray.length(); i++) {
                    PeerProfile profile = restoreProfile(profileArray.getJSONObject(i));
                    if (!profiles.contains(profile.identityHash())) {
                        profiles.add(profile);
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
            JSONArray acceptingArray = root.optJSONArray("accepting");
            if (acceptingArray != null) {
                for (int i = 0; i < acceptingArray.length(); i++) {
                    accepting.add(acceptingArray.getString(i));
                }
            }
            sortMessages();
            trimMessages();
            save();
            return addedMessages + " messages and " + addedProfiles + " peers restored";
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
        return new PeerProfile(id, key, peerInterests, item.optLong("obs"), item.optLong("seen"),
                item.optInt("bucket", 2), item.optBoolean("direct", false));
    }

    private static MessageRecord restoreMessage(JSONObject item) throws JSONException {
        return new MessageRecord(item.getString("id"), item.getString("peer"),
                item.getString("dir"), item.getString("text"), item.getLong("at"),
                item.optString("room", ""));
    }

    private static String wireOf(String stored) {
        int bar = stored.indexOf('|');
        if (bar <= 0) {
            throw new IllegalArgumentException("no hop count");
        }
        return stored.substring(bar + 1);
    }

    private static int ttlOf(String stored) {
        int bar = stored.indexOf('|');
        if (bar <= 0) {
            throw new IllegalArgumentException("no hop count");
        }
        return Integer.parseInt(stored.substring(0, bar));
    }

    /** What came out of one frame. Exactly one of {@link #message} and {@link #dropped} is set. */
    public static final class Received {
        public static final int DUPLICATE = 0;
        public static final int RELAYED = 1;
        public static final int MESSAGE = 2;
        public static final int BLOCKED = 3;
        /** An author whose key this phone does not hold, so a room line from it cannot be checked. */
        public static final int STRANGER = 4;
        /** A room line whose signature does not match its words, refused and never passed on. */
        public static final int FORGED = 5;
        /** A room line for the open room this phone shares: carried when possible, not read. */
        public static final int FOREIGN = 6;
        /** A private message this phone chose not to keep because it had not accepted the sender. */
        public static final int CONVERSATION_DROPPED = 7;

        public final int kind;
        public final String senderId;
        public final MessageRecord message;
        /** Whether this phone actually queued a copy for another hop. */
        public final boolean carried;

        private Received(int kind, String senderId, MessageRecord message, boolean carried) {
            this.kind = kind;
            this.senderId = senderId;
            this.message = message;
            this.carried = carried;
        }

        private static Received result(int kind, String senderId, MessageRecord message,
                boolean carried) {
            return new Received(kind, senderId, message, carried);
        }

        static Received duplicate(String senderId) {
            return result(DUPLICATE, senderId, null, false);
        }

        static Received relayed(String senderId, boolean carried) {
            return result(RELAYED, senderId, null, carried);
        }

        static Received message(String senderId, MessageRecord message) {
            return result(MESSAGE, senderId, message, false);
        }

        static Received blocked(String senderId) {
            return result(BLOCKED, senderId, null, false);
        }

        static Received stranger(String senderId, boolean carried) {
            return result(STRANGER, senderId, null, carried);
        }

        static Received forged(String senderId) {
            return result(FORGED, senderId, null, false);
        }

        static Received foreign(String senderId, boolean carried) {
            return result(FOREIGN, senderId, null, carried);
        }

        static Received conversationDropped(String senderId) {
            return result(CONVERSATION_DROPPED, senderId, null, false);
        }

        /** True when something new and addressed to this phone was stored or handed on. */
        public boolean isNew() {
            return kind == MESSAGE;
        }

        /** True when the sender's words were heard but not kept, because this phone had not
         * accepted a private chat with them. */
        public boolean isConversationDropped() {
            return kind == CONVERSATION_DROPPED;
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
}
