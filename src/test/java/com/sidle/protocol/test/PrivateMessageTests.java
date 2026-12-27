package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.PrivateMessage;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;

/** Core wire-codec tests for sealed private-chat inner payloads. */
public final class PrivateMessageTests {
    private static final String ROOM_A = "0123456789abcdef0123456789abcdef";
    private static final String ROOM_B = "fedcba9876543210fedcba9876543210";
    private static final String ASCII_BODY = "SGVsbG8sIHdvcmxkIQ";
    private static final String UTF8_BODY = "aMOpbGxvIOS4lueVjCDwn5GL8J-PvQ";

    private PrivateMessageTests() {
    }

    public static void register() {
        asciiGoldenFixtureRoundTrips();
        utf8GoldenFixtureRoundTripsWithoutLoss();
        nonemptyTextAndEdgesArePreserved();
        looksLikeRecognizesOnlyTheCurrentPrefix();
        encodeRejectsNullEmptyAndWhitespaceOnlyText();
        decodeRejectsEmptyWhitespaceAndMalformedBodies();
        decodeRejectsMalformedUtf8InsteadOfReplacingIt();
        encodeEnforcesTheEightKibibyteUtf8Limit();
        decodeEnforcesTheEightKibibyteUtf8Limit();
        wrongRoomIdsAreRejectedAtEncodeAndDecode();
        aDifferentValidRoomIdIsReturnedForTheCallerToCheck();
    }

    private static void asciiGoldenFixtureRoundTrips() {
        test("private message ASCII golden fixture is M|1|room|base64url(body)", () -> {
            String expected = "M|1|" + ROOM_A + "|" + ASCII_BODY;
            String encoded = PrivateMessage.encode(ROOM_A, "Hello, world!");
            assertEquals(expected, encoded);
            assertFalse(encoded.endsWith("="), "the wire body is unpadded base64url");
            PrivateMessage decoded = PrivateMessage.decode(expected);
            assertEquals(ROOM_A, decoded.roomId());
            assertEquals("Hello, world!", decoded.text());
            assertEquals(expected, PrivateMessage.encode(decoded.roomId(), decoded.text()));
            assertTrue(PrivateMessage.looksLike(expected));
        });
    }

    private static void utf8GoldenFixtureRoundTripsWithoutLoss() {
        test("private message UTF-8 golden fixture preserves accents, CJK and emoji", () -> {
            String text = "héllo 世界 👋🏽";
            assertEquals(Integer.valueOf(22),
                    Integer.valueOf(text.getBytes(StandardCharsets.UTF_8).length));
            String expected = "M|1|" + ROOM_A + "|" + UTF8_BODY;
            assertEquals(expected, PrivateMessage.encode(ROOM_A, text));
            PrivateMessage decoded = PrivateMessage.decode(expected);
            assertEquals(text, decoded.text());
            assertEquals(ROOM_A, decoded.roomId());
            assertArrayEquals(text.getBytes(StandardCharsets.UTF_8),
                    Base64.getUrlDecoder().decode(UTF8_BODY), "UTF-8 golden bytes");
        });
    }

    private static void nonemptyTextAndEdgesArePreserved() {
        test("private message codec preserves meaningful whitespace, newlines and pipe characters", () -> {
            String text = "  keep my edges \n";
            String encoded = PrivateMessage.encode(ROOM_A, text);
            assertEquals("M|1|" + ROOM_A + "|ICBrZWVwIG15IGVkZ2VzIAo", encoded);
            assertEquals(text, PrivateMessage.decode(encoded).text());
            assertEquals("a|b\nc", PrivateMessage.decode(
                    PrivateMessage.encode(ROOM_A, "a|b\nc")).text());
        });
    }

    private static void looksLikeRecognizesOnlyTheCurrentPrefix() {
        test("looksLike recognizes only the exact M|1| prefix", () -> {
            assertTrue(PrivateMessage.looksLike("M|1|" + ROOM_A + "|aGk"));
            assertFalse(PrivateMessage.looksLike(null));
            assertFalse(PrivateMessage.looksLike(""));
            assertFalse(PrivateMessage.looksLike("hello"));
            assertFalse(PrivateMessage.looksLike("M|2|" + ROOM_A + "|aGk"));
            assertFalse(PrivateMessage.looksLike("m|1|" + ROOM_A + "|aGk"));
            assertFalse(PrivateMessage.looksLike("X|M|1|" + ROOM_A + "|aGk"));
        });
    }

    private static void encodeRejectsNullEmptyAndWhitespaceOnlyText() {
        test("private message encode rejects null, empty and whitespace-only text", () -> {
            for (String text : new String[] {null, "", " ", "\t\r\n", "    "}) {
                assertThrows(IllegalArgumentException.class, () -> PrivateMessage.encode(ROOM_A, text));
            }
        });
    }

    private static void decodeRejectsEmptyWhitespaceAndMalformedBodies() {
        test("private message decode rejects empty, whitespace and malformed wire bodies", () -> {
            assertRejected(null);
            assertRejected("hello");
            assertRejected("M|2|" + ROOM_A + "|aGk");
            assertRejected("M|1|" + ROOM_A);
            assertRejected("M|1|" + ROOM_A + "|aGk|extra");
            assertRejected("M|1|" + ROOM_A + "|");
            assertRejected("M|1|" + ROOM_A + "|***");
            assertRejected(wireFor(ROOM_A, new byte[0]));
            assertRejected(wireForText(ROOM_A, " \t\r\n"));
        });
    }

    private static void decodeRejectsMalformedUtf8InsteadOfReplacingIt() {
        test("private message decode rejects malformed and truncated UTF-8", () -> {
            assertRejected(wireFor(ROOM_A, new byte[] {(byte) 0x80}));
            assertRejected(wireFor(ROOM_A, new byte[] {(byte) 0xc3, 0x28}));
            assertRejected(wireFor(ROOM_A, new byte[] {(byte) 0xf0, (byte) 0x9f, (byte) 0x99}));
            assertRejected(wireFor(ROOM_A, new byte[] {(byte) 0xed, (byte) 0xa0, (byte) 0x80}));
        });
    }

    private static void encodeEnforcesTheEightKibibyteUtf8Limit() {
        test("private message encode accepts exactly 8 KiB of UTF-8 and rejects one byte more", () -> {
            String asciiLimit = repeat("x", PrivateMessage.MAX_TEXT_BYTES);
            assertEquals(Integer.valueOf(PrivateMessage.MAX_TEXT_BYTES),
                    Integer.valueOf(asciiLimit.getBytes(StandardCharsets.UTF_8).length));
            assertEquals(asciiLimit, PrivateMessage.decode(
                    PrivateMessage.encode(ROOM_A, asciiLimit)).text());
            assertThrows(IllegalArgumentException.class,
                    () -> PrivateMessage.encode(ROOM_A, asciiLimit + "x"));

            String multibyteLimit = repeat("é", PrivateMessage.MAX_TEXT_BYTES / 2);
            assertEquals(Integer.valueOf(PrivateMessage.MAX_TEXT_BYTES),
                    Integer.valueOf(multibyteLimit.getBytes(StandardCharsets.UTF_8).length));
            assertEquals(multibyteLimit, PrivateMessage.decode(
                    PrivateMessage.encode(ROOM_A, multibyteLimit)).text());
            String oneByteOver = multibyteLimit + "x";
            assertEquals(Integer.valueOf(PrivateMessage.MAX_TEXT_BYTES + 1),
                    Integer.valueOf(oneByteOver.getBytes(StandardCharsets.UTF_8).length));
            assertThrows(IllegalArgumentException.class,
                    () -> PrivateMessage.encode(ROOM_A, oneByteOver));
        });
    }

    private static void decodeEnforcesTheEightKibibyteUtf8Limit() {
        test("private message decode independently enforces the 8 KiB UTF-8 body limit", () -> {
            String multibyteLimit = repeat("é", PrivateMessage.MAX_TEXT_BYTES / 2);
            String atLimit = wireForText(ROOM_A, multibyteLimit);
            assertEquals(multibyteLimit, PrivateMessage.decode(atLimit).text());
            assertRejected(wireForText(ROOM_A, multibyteLimit + "x"));
            assertRejected(wireFor(ROOM_A, new byte[PrivateMessage.MAX_TEXT_BYTES + 1]));
        });
    }

    private static void wrongRoomIdsAreRejectedAtEncodeAndDecode() {
        test("private message codec rejects wrong-length, uppercase and nonhex room ids", () -> {
            String[] invalid = {
                    "", ROOM_A.substring(1), ROOM_A + "0", ROOM_A.toUpperCase(Locale.ROOT),
                    repeat("g", 32), "not-a-room", ROOM_A + "|extra"
            };
            for (String roomId : invalid) {
                assertThrows(IllegalArgumentException.class,
                        () -> PrivateMessage.encode(roomId, "hello"));
                assertRejected("M|1|" + roomId + "|aGVsbG8");
            }
            assertThrows(NullPointerException.class, () -> PrivateMessage.encode(null, "hello"));
        });
    }

    private static void aDifferentValidRoomIdIsReturnedForTheCallerToCheck() {
        test("a different valid room id is preserved so the receiver can reject cross-room delivery", () -> {
            PrivateMessage decoded = PrivateMessage.decode(PrivateMessage.encode(ROOM_B, "hello"));
            assertEquals(ROOM_B, decoded.roomId());
            assertFalse(ROOM_A.equals(decoded.roomId()),
                    "the codec must not silently substitute another room id");
            assertEquals("hello", decoded.text());
        });
    }

    private static String wireForText(String roomId, String text) {
        return wireFor(roomId, text.getBytes(StandardCharsets.UTF_8));
    }

    private static String wireFor(String roomId, byte[] body) {
        return "M|1|" + roomId + "|"
                + Base64.getUrlEncoder().withoutPadding().encodeToString(body);
    }

    private static void assertRejected(String wire) {
        assertThrows(IllegalArgumentException.class, () -> PrivateMessage.decode(wire));
    }

    private static void assertArrayEquals(byte[] expected, byte[] actual, String what) {
        assertTrue(java.util.Arrays.equals(expected, actual), what + " differ");
    }

    private static String repeat(String value, int count) {
        StringBuilder result = new StringBuilder(value.length() * count);
        for (int i = 0; i < count; i++) {
            result.append(value);
        }
        return result.toString();
    }
}
