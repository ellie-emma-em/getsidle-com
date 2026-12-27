package com.sidle.protocol.core;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * One room or private chat as this phone knows it.
 *
 * <p>Both kinds are recorded the same way because both are a ledger of who agreed to what; the
 * difference between them is carried by {@link GroupChat#kind()} and decided by the core, never by
 * whoever is reading the file. A record that lost its kind would quietly turn a room of five into a
 * sealed conversation of five, which is why the kind is written down and restored.
 *
 * <p>The rules live in {@link GroupChat}, which is portable and tested; this type adds only what
 * storage and the screens need — when the room was founded, when its name last changed, and who
 * invited us if the invitation is still unanswered. Keeping the rules in the core and the bookkeeping
 * here means a screen can never invent a membership state the core would refuse.
 *
 * <p>Immutable: every change returns a new record, so a half-applied membership change is not a state
 * the UI can observe.
 */
public final class RoomRecord {
    private final GroupChat chat;
    private final long createdAtMillis;
    private final long namedAtMillis;
    private final String invitedBy;

    public RoomRecord(GroupChat chat, long createdAtMillis, long namedAtMillis, String invitedBy) {
        if (chat == null) {
            throw new NullPointerException("A room record needs a room");
        }
        this.chat = chat;
        this.createdAtMillis = createdAtMillis;
        this.namedAtMillis = namedAtMillis;
        this.invitedBy = invitedBy == null ? "" : invitedBy;
    }

    public String id() {
        return chat.id().value();
    }

    /** The name people see. The open room's name is fixed by the protocol, and so is this one's. */
    public String title() {
        return chat.name();
    }

    public GroupChat chat() {
        return chat;
    }

    public GroupId groupId() {
        return chat.id();
    }

    public long createdAtMillis() {
        return createdAtMillis;
    }

    /** When the current name was set, so two members renaming at once converge on the later one. */
    public long namedAtMillis() {
        return namedAtMillis;
    }

    /** The identity that invited us, while the invitation is unanswered; empty otherwise. */
    public String invitedBy() {
        return invitedBy;
    }

    public boolean isMember(String identityHash) {
        return chat.isMember(Identity.fromIdentityHash(identityHash));
    }

    public boolean isInvited(String identityHash) {
        return chat.isInvited(Identity.fromIdentityHash(identityHash));
    }

    public boolean isDeparted(String identityHash) {
        return chat.membershipOf(Identity.fromIdentityHash(identityHash))
                == GroupChat.Membership.LEFT;
    }

    /** True while this phone has an invitation it has neither accepted nor declined. */
    public boolean awaitingAnswer(String selfId) {
        return chat.isInvited(Identity.fromIdentityHash(selfId));
    }

    /** Everyone accepted, including this phone. The open room's list is the range, not this. */
    public List<String> joinedIds() {
        return hashes(chat.joined());
    }

    /** Everyone sitting on an unanswered invitation, including this phone when we are the invitee. */
    public List<String> invitedIds() {
        return hashes(chat.invited());
    }

    /** Everyone who left or was removed. They remain part of the room's remembered society. */
    public List<String> departedIds() {
        return hashes(chat.departed());
    }

    public RoomRecord withChat(GroupChat next, long newNamedAtMillis) {
        return new RoomRecord(next, createdAtMillis, newNamedAtMillis, invitedBy);
    }

    public RoomRecord withInviter(String inviterId) {
        return new RoomRecord(chat, createdAtMillis, namedAtMillis, inviterId);
    }

    /** Rebuilds a private chat from stored parts, for blobs written before rooms had a kind. */
    /**
     * Rebuilds a record from stored parts, which is only ever done through the core's rules.
     *
     * <p>The kind is read back, never assumed and never inferred from a head count: a room of two is
     * a room, and only a private chat is sealed. A blob with no kind, or a kind nobody wrote, is not
     * a conversation this version can stand behind.
     */
    public static RoomRecord restore(String roomId, String name, String kindName,
            long createdAtMillis, long namedAtMillis, String invitedBy,
            Map<Identity, GroupChat.Membership> members) {
        GroupChat chat = GroupChat.restore(GroupId.of(roomId), GroupChat.Kind.valueOf(kindName),
                name, members);
        return new RoomRecord(chat, createdAtMillis, namedAtMillis, invitedBy);
    }

    private static List<String> hashes(List<Identity> members) {
        ArrayList<String> ids = new ArrayList<String>(members.size());
        for (Identity member : members) {
            ids.add(member.identityHash());
        }
        return ids;
    }

    @Override
    public String toString() {
        return "Room(" + title() + ", " + chat.joinedCount() + " joined)";
    }
}
