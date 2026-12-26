package com.sidle.protocol.core;

/**
 * The one rule that decides whether content travels in the clear.
 *
 * <p>It exists so the answer is never a judgement call at a call site:
 *
 * <ul>
 *   <li>{@link #OPEN} — the default room. Everyone in range is in it by being in range, so its
 *       conversation is public by design: readable, quotable, and sealed against nobody.
 *   <li>{@link #SEALED} — everything else: a private room of {@code n} invited members, a direct
 *       message, a profile or photo handed over on request. Only the participants hold the key, and
 *       the phones that carry the frames forward for signal boosting hold ciphertext.
 * </ul>
 *
 * <p>The category is a property of the <em>conversation</em>, not of the transport: the same mesh,
 * the same exchange and the same relays carry both, and a relay cannot tell them apart from the
 * payload it forwards. Sealing is done by the encryption adapter ({@code extension.Encryption}); this
 * type only says which of the two a given room is, so no screen or adapter has to remember.
 */
public enum EncryptionDomain {
    /** The open room: intentionally readable by everyone in range. */
    OPEN,
    /** Private rooms and every request/response between named people. */
    SEALED;

    /** The domain a room lives in. */
    public static EncryptionDomain forRoom(GroupChat room) {
        if (room == null) {
            throw new NullPointerException("Room must not be null");
        }
        return room.isOpen() ? OPEN : SEALED;
    }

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

    /** True when content may be sent as-is, i.e. only the open room. */
    public boolean isPlaintext() {
        return this == OPEN;
    }
}
