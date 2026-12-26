package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * One generation of a room's key, on its way to one member.
 *
 * <p>{@link RoomKey} is the room's shared secret and {@link RoomKeyRing} is what a phone does with the
 * generations it holds, but neither can travel in the open: a key that anybody can read is not a key.
 * So the bytes travel inside an ordinary envelope addressed to one member — the same envelope that
 * carries an invitation — and a relaying phone passes them without being able to open them, exactly as
 * it passes the conversation itself.
 *
 * <p>The frame names the generation three ways, and each naming does different work:
 *
 * <ul>
 *   <li>the <b>room</b> stops a key from being replayed into a different room;</li>
 *   <li>the <b>epoch</b> numbers the generation, so a phone can tell an old key from the current one,
 *       keep history readable, and refuse to go backwards;</li>
 *   <li>the <b>key id</b> is the check that both phones hold the same thing. It is a short digest of the
 *       key and the epoch, so a receiver refuses a frame whose id does not match its bytes — and
 *       because the epoch is inside that digest, the same key cannot be replayed as a different
 *       generation. A rotator that is buggy, out of date, or lying is caught here, rather than
 *       producing a room where half the phones silently cannot read half the messages.</li>
 * </ul>
 *
 * <p>What the frame deliberately does not do: say who may use the key. Membership is decided by
 * {@link RoomFrame} and {@link GroupChat}, and a key frame arriving from a non-member is dropped by the
 * caller. Splitting the two means a stolen key frame cannot by itself enlarge a room.
 *
 * <p>Generations are independent values, not a chain: knowing generation 3 tells you nothing about
 * generation 4, which is what lets a phone hand a newcomer today's key without handing them the
 * past, and lets a revocation mint a key the removed phone has never seen.
 */
public final class RoomKeyFrame {

    /** Cannot occur in typed text, so a key frame can never be mistaken for a message. */
    public static final String MARKER = "\u0001RK1|";

    /** Room id, epoch, key id and a 32-byte key in base64url: comfortably inside this. */
    public static final int MAX_FRAME_CHARS = 256;

    private final GroupId room;
    private final int epoch;
    private final String keyId;
    private final byte[] key;

    private RoomKeyFrame(GroupId room, int epoch, String keyId, byte[] key) {
        this.room = room;
        this.epoch = epoch;
        this.keyId = keyId;
        this.key = key;
    }

    /**
     * Wraps one generation. The id is taken from the key rather than passed in, so a frame can never
     * claim an id its bytes do not produce.
     */
    public static RoomKeyFrame of(GroupId room, RoomKey key) {
        requireRoom(room);
        if (key == null) {
            throw new NullPointerException("Key must not be null");
        }
        return new RoomKeyFrame(room, key.epoch(), key.keyId(), key.key());
    }

    public GroupId room() {
        return room;
    }

    /** Which generation this is. Generation 0 is the room's founding key. */
    public int epoch() {
        return epoch;
    }

    /** The public name of the generation, as {@link RoomKey#keyId()} computes it. */
    public String keyId() {
        return keyId;
    }

    /** The generation itself. Rebuilt from the bytes and verified against the id when decoded. */
    public RoomKey key() {
        return RoomKey.restore(epoch, key);
    }

    public String encode() {
        String encoded = Base64.getUrlEncoder().withoutPadding().encodeToString(key);
        return MARKER + room.value() + "|" + epoch + "|" + keyId + "|" + encoded;
    }

    /** True when this text is a key frame rather than something a person typed. */
    public static boolean looksLikeRoomKeyFrame(String text) {
        return text != null && text.startsWith(MARKER);
    }

    /**
     * Reads a frame back, refusing anything the sender could not have meant. A malformed key frame is
     * not repaired: the cost of guessing is a room whose messages some members cannot open.
     */
    public static RoomKeyFrame decode(String text) {
        if (text == null) {
            throw new NullPointerException("Frame must not be null");
        }
        if (text.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("Room key frame is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a room key frame");
        }
        List<String> fields = split(text.substring(MARKER.length()));
        if (fields.size() != 4) {
            throw new IllegalArgumentException("Room key frame needs 4 fields, found " + fields.size());
        }
        GroupId room = GroupId.of(fields.get(0));
        int epoch = parseEpoch(fields.get(1));
        String keyId = parseKeyId(fields.get(2));
        byte[] bytes = parseKey(fields.get(3));
        RoomKey derived = RoomKey.restore(epoch, bytes);
        if (!derived.keyId().equals(keyId)) {
            throw new IllegalArgumentException("Room key frame does not match its own key id");
        }
        return new RoomKeyFrame(room, epoch, keyId, bytes);
    }

    private static List<String> split(String body) {
        ArrayList<String> fields = new ArrayList<String>(4);
        int start = 0;
        for (int i = 0; i < body.length(); i++) {
            if (body.charAt(i) == '|') {
                fields.add(body.substring(start, i));
                start = i + 1;
            }
        }
        fields.add(body.substring(start));
        return fields;
    }

    private static int parseEpoch(String value) {
        if (value.isEmpty() || value.length() > 9) {
            throw new IllegalArgumentException("Room key frame has no usable epoch");
        }
        int epoch;
        try {
            epoch = Integer.parseInt(value);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Room key frame epoch is not a number", invalid);
        }
        if (epoch < 0) {
            throw new IllegalArgumentException("An epoch is never negative");
        }
        return epoch;
    }

    private static String parseKeyId(String value) {
        if (value.length() != 16) {
            throw new IllegalArgumentException("A room key id is 16 hex characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException("A room key id is lowercase hex");
            }
        }
        return value;
    }

    private static byte[] parseKey(String value) {
        if (value.isEmpty() || value.length() > 4 * RoomKey.KEY_BYTES) {
            throw new IllegalArgumentException("Room key bytes are empty or too long");
        }
        byte[] decoded;
        try {
            decoded = Base64.getUrlDecoder().decode(value.getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException notBase64) {
            throw new IllegalArgumentException("Room key bytes are not base64url", notBase64);
        }
        if (decoded.length != RoomKey.KEY_BYTES) {
            throw new IllegalArgumentException("A room key is " + RoomKey.KEY_BYTES + " bytes");
        }
        return decoded;
    }

    private static void requireRoom(GroupId room) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RoomKeyFrame)) {
            return false;
        }
        RoomKeyFrame that = (RoomKeyFrame) other;
        return epoch == that.epoch && room.equals(that.room) && keyId.equals(that.keyId)
                && key().equals(that.key());
    }

    @Override
    public int hashCode() {
        int result = room.hashCode();
        result = 31 * result + epoch;
        result = 31 * result + keyId.hashCode();
        return result;
    }

    /** Never prints key bytes. */
    @Override
    public String toString() {
        return "RoomKeyFrame(room=" + room.value().substring(0, 8) + ", epoch=" + epoch
                + ", keyId=" + keyId + ")";
    }
}
