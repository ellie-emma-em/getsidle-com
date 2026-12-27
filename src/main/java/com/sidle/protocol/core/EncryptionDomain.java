package com.sidle.protocol.core;

/**
 * The one rule that decides whether content travels in the clear.
 *
 * <p>It exists so the answer is never a judgement call at a call site:
 *
 * <ul>
 *   <li>{@link #OPEN} — a room. Everyone in range is in it by being in range, or may join it by
 *       hearing about it, so its conversation is public by design: readable, quotable, and sealed
 *       against nobody. A room of two is still a room.
 *   <li>{@link #SEALED} — person to person: a direct message, or a profile or photo handed over
 *       on request. Only the two people hold the key, and the phones that carry the frames
 *       forward hold ciphertext.
 * </ul>
 *
 * <p>The category is a property of the <em>conversation</em>, not of the transport: the same mesh,
 * the same exchange and the same relays carry both, and a relay cannot tell them apart from the
 * payload it forwards. Sealing is done by the encryption adapter ({@code extension.Encryption});
 * this type only says which of the two a given conversation is, so no screen or adapter has to
 * remember.
 */
public enum EncryptionDomain {
    /** A room, at any size: intentionally readable by everyone who hears it. */
    OPEN,
    /** Everything person to person: a direct message, a photo, a profile handed over. */
    SEALED;

    /** The domain a two-person exchange lives in: always sealed, by definition. */
    public static EncryptionDomain forDirectMessage() {
        return SEALED;
    }

    /** The domain an explicit data handover lives in, e.g. a photo sent after being asked for. */
    public static EncryptionDomain forRequestedData() {
        return SEALED;
    }

    public boolean requiresSealing() {
        return this == SEALED;
    }

    /** True when content may be sent as-is, i.e. a room. */
    public boolean isPlaintext() {
        return this == OPEN;
    }
}
