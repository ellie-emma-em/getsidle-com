package com.sidle.protocol.core;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

/**
 * A name a phone claims for itself, signed with the same key that signs its messages.
 *
 * <p>A mesh has no accounts, so the only thing that can make "Ruth" mean one particular phone is
 * arithmetic: the claim carries the identity hash it belongs to, the name and the instant it was set,
 * and a signature over all of it made by the key inside that hash. A phone that does not hold the private
 * key cannot produce a profile for somebody else's hash, and cannot move a name to a different hash
 * either, because the hash is part of what was signed.
 *
 * <p>The claim is deliberately not a certificate: it says "this key calls itself Ruth today". It says
 * nothing about whether that is the Ruth you met last week. That question is answered by the hash being
 * the same as before, which is what the phone shows next to the name, and by nothing else.
 *
 * <p>Core keeps the bytes and the rules; signing and checking are injected, because they are the one part
 * that needs a platform. {@link Signer} wraps the private key in the caller's hands, {@link Checker} wraps
 * the public key the caller already has for that peer. A profile that fails its check is not a profile:
 * the caller must discard it rather than display a name nobody vouched for.
 *
 * <p>What the frame cannot carry: a picture. The photo digest is here so a portrait can be announced and
 * bound to the same signature later, but the image pipeline itself does not exist yet, and a digest with
 * nothing behind it is honest only while it stays empty.
 */
public final class Profile {

    /** Cannot occur in typed text, so a profile can never be mistaken for a message. */
    public static final String MARKER = "\u0001PR1|";

    /** Hash, name, instant, digest and signature all fit comfortably inside this. */
    public static final int MAX_FRAME_CHARS = 512;

    /** A name long enough to recognise somebody, short enough to fit in a list row. */
    public static final int MAX_NAME_CHARS = 32;

    private final String identityHash;
    private final String name;
    private final long updatedAtMillis;
    private final String photoDigest;
    private final byte[] signature;

    private Profile(String identityHash, String name, long updatedAtMillis, String photoDigest,
            byte[] signature) {
        this.identityHash = identityHash;
        this.name = name;
        this.updatedAtMillis = updatedAtMillis;
        this.photoDigest = photoDigest == null ? "" : photoDigest;
        this.signature = signature.clone();
    }

    /** Signing, as the platform does it. The core never sees a private key. */
    public interface Signer {
        byte[] sign(byte[] payload) throws Exception;
    }

    /** Checking against the public key the caller already holds for that peer. */
    public interface Checker {
        boolean verify(byte[] payload, byte[] signature) throws Exception;
    }

    /**
     * Signs one claim. The name is normalised first, so what is signed is exactly what will be shown and
     * exactly what can be read back off the wire.
     */
    public static Profile sign(String identityHash, String name, long updatedAtMillis,
            String photoDigest, Signer signer) throws Exception {
        String normalisedName = requireName(name);
        requireIdentityHash(identityHash);
        requireInstant(updatedAtMillis);
        String digest = requireDigest(photoDigest);
        byte[] payload = payload(identityHash, normalisedName, updatedAtMillis, digest);
        byte[] signature = signer.sign(payload);
        if (signature == null || signature.length == 0 || signature.length > 256) {
            throw new IllegalArgumentException("A profile signature is between 1 and 256 bytes");
        }
        return new Profile(identityHash, normalisedName, updatedAtMillis, digest, signature);
    }

    public String identityHash() {
        return identityHash;
    }

    public String name() {
        return name;
    }

    public long updatedAtMillis() {
        return updatedAtMillis;
    }

    /** The digest of the portrait this profile announced, or an empty string when it announced none. */
    public String photoDigest() {
        return photoDigest;
    }

    public boolean hasPhoto() {
        return !photoDigest.isEmpty();
    }

    public byte[] signature() {
        return signature.clone();
    }

    /** Exactly the bytes that were signed: the claim, never the signature. */
    public byte[] payload() {
        return payload(identityHash, name, updatedAtMillis, photoDigest);
    }

    /**
     * True when this claim is newer than the one already known. Instants decide, because two phones can
     * rename at once and the later intent should win; an equal instant does not, so a replay of the name
     * in force changes nothing.
     */
    public boolean supersedes(Profile existing) {
        return existing == null || (identityHash.equals(existing.identityHash)
                && updatedAtMillis > existing.updatedAtMillis);
    }

    /**
     * Returns this profile only if the signature checks out, and refuses otherwise. There is no "probably
     * verified": a name nobody can vouch for is displayed as a hash instead.
     */
    public Profile requireSigned(Checker checker) throws Exception {
        if (checker == null) {
            throw new NullPointerException("A checker is required");
        }
        if (!checker.verify(payload(), signature)) {
            throw new IllegalArgumentException("Profile signature does not match its claim");
        }
        return this;
    }

    public String encode() {
        StringBuilder frame = new StringBuilder(MAX_FRAME_CHARS);
        frame.append(MARKER).append(identityHash).append('|').append(name).append('|')
                .append(updatedAtMillis).append('|')
                .append(photoDigest.isEmpty() ? "-" : photoDigest).append('|')
                .append(Base64.getUrlEncoder().withoutPadding().encodeToString(signature));
        return frame.toString();
    }

    /** True when this text is a profile frame rather than something a person typed. */
    public static boolean looksLikeProfileFrame(String text) {
        return text != null && text.startsWith(MARKER);
    }

    /**
     * Reads a claim back. Everything except the signature is validated here; whether the signature is
     * *genuine* is {@link #requireSigned(Checker)}'s job, because that needs the peer's key and this class
     * has none.
     */
    public static Profile decode(String text) {
        if (text == null) {
            throw new NullPointerException("Frame must not be null");
        }
        if (text.length() > MAX_FRAME_CHARS) {
            throw new IllegalArgumentException("Profile frame is too long");
        }
        if (!text.startsWith(MARKER)) {
            throw new IllegalArgumentException("Not a profile frame");
        }
        String body = text.substring(MARKER.length());
        int first = body.indexOf('|');
        int second = first < 0 ? -1 : body.indexOf('|', first + 1);
        int third = second < 0 ? -1 : body.indexOf('|', second + 1);
        int fourth = third < 0 ? -1 : body.indexOf('|', third + 1);
        if (first < 0 || second < 0 || third < 0 || fourth < 0) {
            throw new IllegalArgumentException("A profile frame needs 5 fields");
        }
        if (body.indexOf('|', fourth + 1) >= 0) {
            throw new IllegalArgumentException("A name may not contain a separator");
        }
        String hash = body.substring(0, first);
        String name = body.substring(first + 1, second);
        String instant = body.substring(second + 1, third);
        String digest = body.substring(third + 1, fourth);
        String encoded = body.substring(fourth + 1);
        requireIdentityHash(hash);
        String normalisedName = requireName(name);
        long updatedAt;
        try {
            updatedAt = Long.parseLong(instant);
        } catch (NumberFormatException invalid) {
            throw new IllegalArgumentException("A profile instant is a number", invalid);
        }
        requireInstant(updatedAt);
        String photo = "-".equals(digest) ? "" : requireDigest(digest);
        byte[] signature;
        try {
            signature = Base64.getUrlDecoder().decode(encoded.getBytes(StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException notBase64) {
            throw new IllegalArgumentException("A profile signature is not base64url", notBase64);
        }
        if (signature.length == 0 || signature.length > 256) {
            throw new IllegalArgumentException("A profile signature is between 1 and 256 bytes");
        }
        return new Profile(hash, normalisedName, updatedAt, photo, signature);
    }

    private static byte[] payload(String identityHash, String name, long updatedAtMillis,
            String photoDigest) {
        return ("Sidle profile v1|" + identityHash + "|" + name + "|" + updatedAtMillis + "|"
                + photoDigest).getBytes(StandardCharsets.UTF_8);
    }

    /**
     * The name exactly as it will be published, or a refusal with the reason.
     *
     * <p>The same rule governs a name arriving from a peer and a name being typed into this phone, so a
     * person cannot choose something that another phone would then have to reject.
     */
    public static String cleanName(String value) {
        return requireName(value);
    }

    /** Trims, then refuses anything a list row or a log line could not show honestly. */
    static String requireName(String value) {
        if (value == null) {
            throw new NullPointerException("A profile needs a name");
        }
        String trimmed = value.trim();
        if (trimmed.isEmpty()) {
            throw new IllegalArgumentException("A name cannot be empty");
        }
        if (trimmed.length() > MAX_NAME_CHARS) {
            throw new IllegalArgumentException("A name is at most " + MAX_NAME_CHARS + " characters");
        }
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c < 0x20 || c == 0x7f) {
                throw new IllegalArgumentException("A name cannot contain control characters");
            }
            if (c == '|') {
                throw new IllegalArgumentException("A name cannot contain the frame separator");
            }
        }
        return trimmed;
    }

    private static void requireIdentityHash(String value) {
        if (value == null || value.length() != 64) {
            throw new IllegalArgumentException("An identity hash is 64 hex characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException("An identity hash is lowercase hex");
            }
        }
    }

    private static void requireInstant(long value) {
        if (value < 0L) {
            throw new IllegalArgumentException("A profile instant is never negative");
        }
    }

    /** Empty means "no portrait", and anything else has to be a SHA-256 in lowercase hex. */
    private static String requireDigest(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        if (value.length() != 64) {
            throw new IllegalArgumentException("A photo digest is 64 hex characters");
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            boolean hex = (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f');
            if (!hex) {
                throw new IllegalArgumentException("A photo digest is lowercase hex");
            }
        }
        return value;
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof Profile)) {
            return false;
        }
        Profile that = (Profile) other;
        return updatedAtMillis == that.updatedAtMillis && identityHash.equals(that.identityHash)
                && name.equals(that.name) && photoDigest.equals(that.photoDigest)
                && java.util.Arrays.equals(signature, that.signature);
    }

    @Override
    public int hashCode() {
        int result = identityHash.hashCode();
        result = 31 * result + name.hashCode();
        result = 31 * result + (int) (updatedAtMillis ^ (updatedAtMillis >>> 32));
        return result;
    }

    /** Never prints a signature. */
    @Override
    public String toString() {
        return "Profile(" + name + ", " + identityHash.substring(0, 8) + ", at " + updatedAtMillis
                + (hasPhoto() ? ", portrait" : "") + ")";
    }
}
