package com.sidle.protocol.core;

import java.nio.charset.Charset;
import java.util.Base64;
import java.util.regex.Pattern;

/**
 * What actually travels when someone speaks to a room: one line, signed by its author, readable
 * by anyone who can hear it.
 *
 * <p>A room has no key at any size, so a room's words cannot be wrapped per member. One line is
 * sent, and every phone that hears it decides for itself whether to keep it, ignore it, or pass
 * it on. The author's signature is what makes that safe: a relay can drop the line but cannot
 * change a character of it, and a phone that is not in the room can still carry it.
 *
 * <p>Two fields are outside the signature on purpose. The hop count belongs to the carrier
 * rather than to the author — every relay must be able to change it, so signing it would only
 * make relays fail. Everything a reader is asked to believe — the room, the message id, the
 * author, the instant and the words — is inside the signed bytes.
 *
 * <p>The format is a line rather than JSON: the core has no business importing a parser, and a
 * reader can be written in any language in a few lines. A leading control character cannot be
 * typed, so a message that merely looks like one remains an ordinary message. The body is
 * base64url so no separator or newline can ever appear inside it.
 */
public final class RoomLine {
    /** Cannot occur in typed text, so it can never be confused with an ordinary message body. */
    public static final String MARKER = "\u0001RB1|";

    /** The prefix of the bytes the author signs, so a signature cannot be reused elsewhere. */
    public static final String SIGNED_PREFIX = "RB1|";

    public static final int MAX_BODY_CHARS = 4000;

    /** How far a room line may travel, in forwards. A carrier at zero keeps it and stops. */
    public static final int START_TTL = FloodPolicy.MAX_HOPS;

    private static final Charset UTF8 = Charset.forName("UTF-8");
    private static final Charset ASCII = Charset.forName("US-ASCII");
    private static final Pattern MESSAGE_ID = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern IDENTITY = Pattern.compile("[0-9a-f]{64}");
    private static final Pattern SIGNATURE = Pattern.compile("[A-Za-z0-9_-]+");
    private static final Base64.Encoder ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder DECODER = Base64.getUrlDecoder();

    private final int ttl;
    private final GroupId room;
    private final String messageId;
    private final String author;
    private final long createdMillis;
    private final String body;
    private final String signature;

    private RoomLine(int ttl, GroupId room, String messageId, String author, long createdMillis,
                     String body, String signature) {
        this.ttl = ttl;
        this.room = room;
        this.messageId = messageId;
        this.author = author;
        this.createdMillis = createdMillis;
        this.body = body;
        this.signature = signature;
    }

    /** A line before its author has signed it: the words and the identity that will sign them. */
    public static RoomLine draft(GroupId room, String messageId, String author, long createdMillis,
                                 String body) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        if (messageId == null || !MESSAGE_ID.matcher(messageId).matches()) {
            throw new IllegalArgumentException("A room line needs a 32 hex message id");
        }
        if (author == null || !IDENTITY.matcher(author).matches()) {
            throw new IllegalArgumentException("A room line needs a 64 hex author");
        }
        if (createdMillis < 0L) {
            throw new IllegalArgumentException("A room line needs an instant");
        }
        String trimmed = body == null ? "" : body.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("A room message needs a body");
        }
        if (trimmed.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("A room message is at most " + MAX_BODY_CHARS
                    + " characters");
        }
        return new RoomLine(START_TTL, room, messageId, author, createdMillis, trimmed, "");
    }

    /** The same line with its author's signature attached. */
    public RoomLine withSignature(String base64Signature) {
        if (base64Signature == null || !SIGNATURE.matcher(base64Signature).matches()) {
            throw new IllegalArgumentException("A room line needs a signature");
        }
        return new RoomLine(ttl, room, messageId, author, createdMillis, body, base64Signature);
    }

    /** The same line with a smaller hop count: what a carrier passes on. */
    public RoomLine withTtl(int remaining) {
        if (remaining < 0 || remaining > START_TTL) {
            throw new IllegalArgumentException("A hop count is between zero and " + START_TTL);
        }
        return new RoomLine(remaining, room, messageId, author, createdMillis, body, signature);
    }

    public boolean signed() {
        return !signature.isEmpty();
    }

    /**
     * The bytes the author signs, as text. ASCII by construction, because the body travels as
     * base64url, so two languages cannot disagree about how to turn them into bytes.
     */
    public String signedPayload() {
        return SIGNED_PREFIX + room.value() + '|' + messageId + '|' + author + '|'
                + createdMillis + '|' + encodedBody();
    }

    public byte[] signedBytes() {
        return signedPayload().getBytes(ASCII);
    }

    public int ttl() {
        return ttl;
    }

    public GroupId room() {
        return room;
    }

    public String messageId() {
        return messageId;
    }

    public String author() {
        return author;
    }

    public long createdMillis() {
        return createdMillis;
    }

    public String body() {
        return body;
    }

    public String signature() {
        return signature;
    }

    private String encodedBody() {
        return ENCODER.encodeToString(body.getBytes(UTF8));
    }

    /** True when the text is a room line rather than ordinary plaintext. */
    public static boolean looksLikeRoomLine(String text) {
        return text != null && text.startsWith(MARKER);
    }

    /**
     * The wire form: hop count first so a carrier can read it before anything else, and the body
     * last so nothing after it ever needs escaping.
     */
    public String encode() {
        return MARKER + ttl + '|' + room.value() + '|' + messageId + '|' + author + '|'
                + createdMillis + '|' + signature + '|' + encodedBody();
    }

    public static RoomLine decode(String text) {
        if (!looksLikeRoomLine(text)) {
            throw new IllegalArgumentException("Not a room line");
        }
        String[] fields = text.substring(MARKER.length()).split("\\|", -1);
        if (fields.length != 7) {
            throw new IllegalArgumentException("Room line field count");
        }
        int ttl;
        try {
            ttl = Integer.parseInt(fields[0]);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Room line hop count");
        }
        if (ttl < 0 || ttl > START_TTL) {
            throw new IllegalArgumentException("Room line hop count is out of range");
        }
        GroupId room = GroupId.of(fields[1]);
        if (!MESSAGE_ID.matcher(fields[2]).matches()) {
            throw new IllegalArgumentException("Room line message id");
        }
        if (!IDENTITY.matcher(fields[3]).matches()) {
            throw new IllegalArgumentException("Room line author");
        }
        long created;
        try {
            created = Long.parseLong(fields[4]);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("Room line instant");
        }
        if (created < 0L) {
            throw new IllegalArgumentException("Room line instant");
        }
        if (!SIGNATURE.matcher(fields[5]).matches()) {
            throw new IllegalArgumentException("Room line signature");
        }
        String body;
        try {
            body = new String(DECODER.decode(fields[6]), UTF8);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("Room line body is not base64url");
        }
        String trimmed = body.trim();
        if (trimmed.isEmpty() || trimmed.length() > MAX_BODY_CHARS) {
            throw new IllegalArgumentException("Room line body length");
        }
        return new RoomLine(ttl, room, fields[2], fields[3], created, trimmed, fields[5]);
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof RoomLine)) {
            return false;
        }
        RoomLine that = (RoomLine) other;
        return encode().equals(that.encode());
    }

    @Override
    public int hashCode() {
        return encode().hashCode();
    }

    @Override
    public String toString() {
        return "RoomLine(room=" + room.value().substring(0, 8) + ", id=" + messageId
                + ", ttl=" + ttl + ")";
    }
}
