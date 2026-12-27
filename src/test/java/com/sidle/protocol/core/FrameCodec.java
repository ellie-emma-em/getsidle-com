package com.sidle.protocol.core;

import java.util.LinkedHashMap;
import java.util.Map;

/** Test and simulation codec for Cell maps and Cell's readable string form. */
public final class FrameCodec {
    private static final String IDENTITY = "identity";
    private static final String OBSERVED_AT = "observedAtMillis";
    private static final String DISTANCE = "distance";
    private static final String RELAY_SENDER = "relaySender";
    private static final String RELAY_NONCE = "relayNonce";

    public Map<String, Object> encode(Cell cell) {
        if (cell == null) {
            throw new NullPointerException("cell");
        }
        LinkedHashMap<String, Object> values = new LinkedHashMap<String, Object>();
        values.put(IDENTITY, cell.identity().identityHash());
        values.put(OBSERVED_AT, Long.valueOf(cell.observedAtMillis()));
        values.put(DISTANCE, cell.distance().distance().name());
        values.put(RELAY_SENDER, cell.relaySender().identityHash());
        values.put(RELAY_NONCE, Long.valueOf(cell.relayNonce()));
        return values;
    }

    public Cell decode(Map<String, Object> values) {
        if (values == null) {
            throw new NullPointerException("values");
        }
        if (values.size() != 5 || !values.containsKey(IDENTITY)
                || !values.containsKey(OBSERVED_AT) || !values.containsKey(DISTANCE)
                || !values.containsKey(RELAY_SENDER) || !values.containsKey(RELAY_NONCE)) {
            throw new IllegalArgumentException("Cell map must contain exactly the five wire fields");
        }
        Identity identity = Identity.fromIdentityHash(stringValue(values.get(IDENTITY), IDENTITY));
        long observedAt = longValue(values.get(OBSERVED_AT), OBSERVED_AT);
        BucketedDistance distance = distanceValue(values.get(DISTANCE));
        Identity relaySender = Identity.fromIdentityHash(
                stringValue(values.get(RELAY_SENDER), RELAY_SENDER));
        long relayNonce = longValue(values.get(RELAY_NONCE), RELAY_NONCE);
        return new Cell(identity, observedAt, distance, relaySender, relayNonce);
    }

    public String encodeToString(Cell cell) {
        if (cell == null) {
            throw new NullPointerException("cell");
        }
        return cell.toString();
    }

    public Cell decode(String wire) {
        if (wire == null) {
            throw new NullPointerException("wire");
        }
        Parser parser = new Parser(wire);
        parser.expect("Cell(identity=");
        String identity = parser.until(',');
        parser.expect(",observedAtMillis=");
        String observedAt = parser.until(',');
        parser.expect(",distance=");
        String distance = parser.until(',');
        parser.expect(",relaySender=");
        String relaySender = parser.until(',');
        parser.expect(",relayNonce=");
        String relayNonce = parser.until(')');
        parser.expect(")");
        if (!parser.isAtEnd()) {
            throw new IllegalArgumentException("Trailing data after Cell wire value");
        }

        LinkedHashMap<String, Object> values = new LinkedHashMap<String, Object>();
        values.put(IDENTITY, identity);
        values.put(OBSERVED_AT, observedAt);
        values.put(DISTANCE, distance);
        values.put(RELAY_SENDER, relaySender);
        values.put(RELAY_NONCE, relayNonce);
        return decode(values);
    }

    public String toWire(Map<String, Object> values) {
        return decode(values).toString();
    }

    public Map<String, Object> decodeToMap(String wire) {
        return encode(decode(wire));
    }

    private static String stringValue(Object value, String field) {
        if (!(value instanceof String)) {
            throw new IllegalArgumentException(field + " must be a string");
        }
        return (String) value;
    }

    private static long longValue(Object value, String field) {
        if (value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long || value instanceof java.math.BigInteger) {
            return ((Number) value).longValue();
        }
        if (value instanceof String) {
            try {
                return Long.parseLong((String) value);
            } catch (NumberFormatException invalid) {
                throw new IllegalArgumentException(field + " must be an integer", invalid);
            }
        }
        throw new IllegalArgumentException(field + " must be an integer");
    }

    private static BucketedDistance distanceValue(Object value) {
        if (value instanceof BucketedDistance) {
            return (BucketedDistance) value;
        }
        if (value instanceof Distance) {
            return new BucketedDistance((Distance) value);
        }
        if (value instanceof Byte || value instanceof Short || value instanceof Integer
                || value instanceof Long) {
            return BucketedDistance.fromBucketIndex(((Number) value).intValue());
        }
        if (value instanceof String) {
            try {
                return new BucketedDistance(Distance.valueOf((String) value));
            } catch (IllegalArgumentException invalid) {
                throw new IllegalArgumentException("Unknown distance bucket", invalid);
            }
        }
        throw new IllegalArgumentException("distance must be a bucket name or index");
    }

    private static final class Parser {
        private final String wire;
        private int cursor;

        private Parser(String wire) {
            this.wire = wire;
        }

        private void expect(String expected) {
            if (!wire.regionMatches(cursor, expected, 0, expected.length())) {
                throw new IllegalArgumentException("Invalid Cell wire value at character " + cursor);
            }
            cursor += expected.length();
        }

        private String until(char delimiter) {
            int end = wire.indexOf(delimiter, cursor);
            if (end < 0) {
                throw new IllegalArgumentException("Unterminated Cell wire field");
            }
            String value = wire.substring(cursor, end);
            cursor = end;
            return value;
        }

        private boolean isAtEnd() {
            return cursor == wire.length();
        }
    }
}
