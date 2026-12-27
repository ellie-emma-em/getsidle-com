package com.sidle.protocol.core;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

/** The encrypted inner payload of a two-person private-chat body. */
public final class PrivateMessage {
    public static final int MAX_TEXT_BYTES = 8 * 1024;
    private static final String PREFIX = "M|1|";

    private final String roomId;
    private final String text;

    private PrivateMessage(String roomId, String text) {
        this.roomId = roomId;
        this.text = text;
    }

    public String roomId() {
        return roomId;
    }

    public String text() {
        return text;
    }

    public static boolean looksLike(String plaintext) {
        return plaintext != null && plaintext.startsWith(PREFIX);
    }

    public static String encode(String roomId, String text) {
        GroupId.of(roomId);
        if (text == null || text.trim().isEmpty()) {
            throw new IllegalArgumentException("Private message is empty");
        }
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        if (body.length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("Private message is too large");
        }
        return PREFIX + roomId + "|" + Base64.getUrlEncoder().withoutPadding().encodeToString(body);
    }

    public static PrivateMessage decode(String plaintext) {
        if (!looksLike(plaintext)) {
            throw new IllegalArgumentException("Not a private message");
        }
        String[] fields = plaintext.split("\\|", -1);
        if (fields.length != 4 || !"M".equals(fields[0]) || !"1".equals(fields[1])) {
            throw new IllegalArgumentException("Private message field count");
        }
        GroupId.of(fields[2]);
        byte[] body;
        try {
            body = Base64.getUrlDecoder().decode(fields[3]);
        } catch (IllegalArgumentException malformed) {
            throw new IllegalArgumentException("Private message body encoding", malformed);
        }
        if (body.length == 0 || body.length > MAX_TEXT_BYTES) {
            throw new IllegalArgumentException("Private message body size");
        }
        if (!Base64.getUrlEncoder().withoutPadding().encodeToString(body).equals(fields[3])) {
            throw new IllegalArgumentException("Private message body is not canonical Base64url");
        }
        try {
            String text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(body)).toString();
            if (text.trim().isEmpty()) {
                throw new IllegalArgumentException("Private message is empty");
            }
            return new PrivateMessage(fields[2], text);
        } catch (CharacterCodingException malformed) {
            throw new IllegalArgumentException("Private message is not UTF-8", malformed);
        }
    }
}
