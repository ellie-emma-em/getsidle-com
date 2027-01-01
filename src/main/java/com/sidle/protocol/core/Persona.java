package com.sidle.protocol.core;

/**
 * The name and face every phone shows for a person, computed from their id rather than learned from them.
 *
 * <p>The identity key is the one thing a person owns, so a name and a face derived from it are the same on
 * every phone that holds that key, with no announcement, request, approval, exchange or history to disagree
 * about. Two fixed bytes of that key pick the name and the colour, so a person with a matching name and a
 * matching face is very probably the same person, and the pair cannot drift apart for that person.
 *
 * <p>The pair is a courtesy, not a guarantee: two ids can share a name and a face, and nothing here prevents
 * that, so two phones that agree are probably the same phone rather than certainly so. The function is fixed
 * and the two bytes are chosen so this is rare, and a coincidence costs nothing but a moment of doubt.
 *
 * <p>This class is a pure function of the id: {@code Persona.for} takes a fingerprint and returns an immutable
 * snapshot, so a screen that refreshes while a peer speaks can never see half an update.
 */
public final class Persona {
    /** The last two bytes of a fingerprint, the only part this derivation reads. */
    private static final int BYTE_ONE = 62;
    private static final int BYTE_TWO = 63;

    private static final String[] FIRST_NAMES = {
            "Ada", "Alan", "Grace", "Ruth", "Linus", "Katherine", "Mark", "Nadia",
            "Otto", "Priya", "Quinn", "Sam", "Theo", "Uma", "Vera", "Zoe"
    };
    private static final String[] LAST_NAMES = {
            "Carter", "Wolfe", "Okafor", "Haddad", "Vance", "Nakamura", "Reyes", "Silva",
            "Novak", "Adeyemi", "Larsen", "Bianchi", "Ferreira", "Klein", "Mbeki", "Quinn"
    };
    private static final int[] FIRST_COLORS = {
            0x3b5b7d, 0x7d3b5b, 0x5b7d3b, 0x7d6f3b, 0x3b7d6f, 0x6f3b7d, 0x4b6e8f, 0x8f4b6e,
            0x355e7b, 0x6b4226, 0x556b2f, 0x8b4513, 0x2e4057, 0x4a235a, 0x145a32, 0x7b342e
    };

    private final String name;
    private final String face;
    private final String glyph;
    private final int color;

    private Persona(String name, String face, String glyph, int color) {
        this.name = name;
        this.face = face;
        this.glyph = glyph;
        this.color = color;
    }

    /**
     * The name and face for an id, or a refusal when the id is not an id at all.
     *
     * <p>The caller supplies the fingerprint of the id it already holds: a fingerprint is the only thing this
     * class needs, so a name and a face are the same on every phone that holds the same id, with no photo to
     * ask for.
     *
     * @param fingerprint a 64-character lowercase hex fingerprint of a person's id
     * @return a snapshot of the derived name and face
     * @throws IllegalArgumentException when the fingerprint is not 64 lowercase hex characters
     */
    public static Persona forFingerprint(String fingerprint) {
        if (fingerprint == null) {
            throw new NullPointerException("A fingerprint must not be null");
        }
        int length = fingerprint.length();
        if (length != 64 || fingerprint.indexOf(' ') >= 0) {
            throw new IllegalArgumentException(
                    "A fingerprint is 64 lowercase hex characters");
        }
        for (int i = 0; i < length; i++) {
            char c = fingerprint.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException(
                        "A fingerprint is lowercase hex");
            }
        }
        int first = firstIndex(fingerprint.charAt(BYTE_ONE));
        int last = lastIndex(fingerprint.charAt(BYTE_TWO));
        String name = FIRST_NAMES[first] + " " + LAST_NAMES[last];
        String glyph = name.substring(0, 1).toUpperCase();
        int color = FIRST_COLORS[lastIndex(fingerprint.charAt(BYTE_ONE))];
        return new Persona(name, glyph, glyph, color);
    }

    private static int firstIndex(char c) {
        int value = (c - '0') & 0x0f;
        if (value < 0 || value >= FIRST_NAMES.length) {
            throw new IllegalArgumentException(
                    "A fingerprint byte is lowercase hex");
        }
        return value;
    }

    private static int lastIndex(char c) {
        int value = (c - '0') & 0x0f;
        if (value < 0 || value >= LAST_NAMES.length) {
            throw new IllegalArgumentException(
                    "A fingerprint byte is lowercase hex");
        }
        return value;
    }

    /** The full derived name, as every phone will show it. */
    public String name() {
        return name;
    }

    /** The single initial, as a glyph for a photo slot that has no photo yet. */
    public String glyph() {
        return glyph;
    }

    /** The colour of the face, as an RGB hex triple in the {@code #rrggbb} form the display expects. */
    public String color() {
        return String.format("#%06x", color);
    }

    /** True when two fingerprints are the same id, so their names and faces are the same on every phone. */
    public static boolean same(Persona left, Persona right) {
        return left != null && right != null
                && left.name().equals(right.name()) && left.color().equals(right.color());
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Persona)) {
            return false;
        }
        Persona that = (Persona) other;
        return color == that.color && name.equals(that.name)
                && glyph.equals(that.glyph);
    }

    @Override
    public int hashCode() {
        return name.hashCode() ^ color;
    }

    @Override
    public String toString() {
        return "Persona(" + name + ", " + glyph + ", " + color() + ")";
    }
}
