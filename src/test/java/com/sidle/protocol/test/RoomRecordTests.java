package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.RoomRecord;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The storage side of a room: the rules live in {@link GroupChat}, so what is worth testing here is that
 * the record never adds a rule of its own.
 *
 * <p>Each of the three lists a screen shows — joined, invited, departed — has to come out of the chat's
 * own membership map rather than a second copy kept alongside it, because two copies of a roster are one
 * bug away from disagreeing about whether somebody is in the room. The tests below ask the record the
 * same questions the screens ask, and check the answers against the memberships that were put in.
 */
public final class RoomRecordTests {

    private RoomRecordTests() {
    }

    public static void register() {
        aFreshRoomIsNamedAndHasOneMember();
        membershipQuestionsComeFromTheChatAndNotFromACopy();
        theThreeListsAreTheChatsOwnMembers();
        anInvitationIsAnsweredByTheInvitee();
        aRenameKeepsTheFoundingInstantAndTheInviter();
        anInviterCanBeLearnedWithoutTouchingTheRoster();
        restoreRebuildsTheSameRoomAndKeepsItPrivate();
        aRecordWithoutARoomIsRefused();
    }

    private static void aFreshRoomIsNamedAndHasOneMember() {
        test("a fresh room is named, private, and has one member", new Harness.CheckedRunnable() {
            public void run() {
                RoomRecord room = room();
                assertEquals("Study", room.title());
                assertEquals(room.groupId().value(), room.id());
                assertEquals(GroupId.fromSeed("study room").value(), room.id());
                assertEquals("", room.invitedBy(), "nobody invited us into our own room");
                assertEquals(room.chat().id(), room.groupId());
                assertFalse(room.chat().isOpen(), "a private room is not the open one");
                assertEquals(Integer.valueOf(1), Integer.valueOf(room.joinedIds().size()));
            }
        });
    }

    private static void membershipQuestionsComeFromTheChatAndNotFromACopy() {
        test("joined, invited and departed are answered from the chat alone", new Harness.CheckedRunnable() {
            public void run() {
                Identity host = TestSupport.id("host");
                Identity guest = TestSupport.id("guest");
                Identity gone = TestSupport.id("gone");
                RoomRecord room = room().withChat(
                        GroupChat.createRoom(room().groupId(), room().title(), host)
                                .withInvite(guest).withInvite(gone).withJoin(gone)
                                .withLeave(gone), 200L);
                assertTrue(room.isMember(host.identityHash()));
                assertTrue(room.isInvited(guest.identityHash()));
                assertFalse(room.isMember(guest.identityHash()), "an invitation is not membership");
                assertTrue(room.isDeparted(gone.identityHash()));
                assertFalse(room.isMember(gone.identityHash()), "leaving is not staying");
            }
        });
    }

    private static void theThreeListsAreTheChatsOwnMembers() {
        test("the three lists hold exactly the memberships the chat holds", new Harness.CheckedRunnable() {
            public void run() {
                Identity host = TestSupport.id("host");
                Identity guest = TestSupport.id("guest");
                Identity gone = TestSupport.id("gone");
                RoomRecord room = room().withChat(
                        GroupChat.createRoom(room().groupId(), room().title(), host)
                                .withInvite(guest).withInvite(gone).withJoin(gone)
                                .withLeave(gone), 200L);
                assertEquals(1, room.joinedIds().size());
                assertEquals(host.identityHash(), room.joinedIds().get(0));
                assertEquals(1, room.invitedIds().size());
                assertEquals(guest.identityHash(), room.invitedIds().get(0));
                assertEquals(1, room.departedIds().size());
                assertEquals(gone.identityHash(), room.departedIds().get(0));
            }
        });
    }

    private static void anInvitationIsAnsweredByTheInvitee() {
        test("an invitation is unanswered for the invitee and answered for everybody else", new Harness.CheckedRunnable() {
            public void run() {
                Identity host = TestSupport.id("host");
                Identity guest = TestSupport.id("guest");
                RoomRecord waiting = room().withChat(room().chat().withInvite(guest), 200L)
                        .withInviter(host.identityHash());
                assertTrue(waiting.awaitingAnswer(guest.identityHash()),
                        "the invitee has not accepted yet");
                assertFalse(waiting.awaitingAnswer(host.identityHash()),
                        "the host is not waiting on their own invitation");
                RoomRecord accepted = waiting.withChat(waiting.chat().withJoin(guest), 300L);
                assertFalse(accepted.awaitingAnswer(guest.identityHash()));
                assertTrue(accepted.isMember(guest.identityHash()));
                assertEquals(host.identityHash(), accepted.invitedBy(),
                        "who invited us is worth remembering after we answer");
            }
        });
    }

    private static void aRenameKeepsTheFoundingInstantAndTheInviter() {
        test("a rename keeps the founding instant and the inviter, and moves only the name's clock", new Harness.CheckedRunnable() {
            public void run() {
                Identity host = TestSupport.id("host");
                RoomRecord founded = room().withInviter(host.identityHash());
                RoomRecord renamed = founded.withChat(
                        founded.chat().withName(host, "Reading group"), 900L);
                assertEquals("Reading group", renamed.title());
                assertEquals(Long.valueOf(1_000L), Long.valueOf(renamed.createdAtMillis()),
                        "founding is founding");
                assertEquals(Long.valueOf(900L), Long.valueOf(renamed.namedAtMillis()));
                assertEquals(host.identityHash(), renamed.invitedBy());
                assertEquals(Long.valueOf(1_000L), Long.valueOf(founded.createdAtMillis()));
                assertEquals("Study", founded.title(), "the old record is untouched");
            }
        });
    }

    private static void anInviterCanBeLearnedWithoutTouchingTheRoster() {
        test("an inviter can be recorded without touching the roster or the clocks", new Harness.CheckedRunnable() {
            public void run() {
                RoomRecord room = room();
                RoomRecord attributed = room.withInviter("abcdef0123456789");
                assertEquals("abcdef0123456789", attributed.invitedBy());
                assertEquals(room.joinedIds(), attributed.joinedIds());
                assertEquals(Long.valueOf(room.createdAtMillis()),
                        Long.valueOf(attributed.createdAtMillis()));
                assertEquals(Long.valueOf(room.namedAtMillis()),
                        Long.valueOf(attributed.namedAtMillis()));
                assertEquals("", room.invitedBy(), "the original record is unchanged");
            }
        });
    }

    private static void restoreRebuildsTheSameRoomAndKeepsItPrivate() {
        test("restore rebuilds the same room from stored parts, still private", new Harness.CheckedRunnable() {
            public void run() {
                Identity host = TestSupport.id("host");
                Identity guest = TestSupport.id("guest");
                Map<Identity, GroupChat.Membership> members =
                        new LinkedHashMap<Identity, GroupChat.Membership>();
                members.put(host, GroupChat.Membership.JOINED);
                members.put(guest, GroupChat.Membership.INVITED);
                RoomRecord restored = RoomRecord.restore(GroupId.fromSeed("study room").value(),
                        "Study", GroupChat.Kind.ROOM.name(), 1_000L, 2_000L,
                        host.identityHash(), members);
                assertEquals("Study", restored.title());
                assertEquals(GroupId.fromSeed("study room").value(), restored.id());
                assertFalse(restored.chat().isOpen(), "a restored room is a named room, never the open room");
                assertTrue(restored.chat().isRoom(), "the kind came back from storage, not from a count");
                assertEquals(Integer.valueOf(1), Integer.valueOf(restored.joinedIds().size()));
                assertEquals(Integer.valueOf(1), Integer.valueOf(restored.invitedIds().size()));
                assertEquals(host.identityHash(), restored.invitedBy());
            }
        });
    }

    private static void aRecordWithoutARoomIsRefused() {
        test("a record without a room is refused", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(NullPointerException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        new RoomRecord(null, 1L, 1L, "");
                    }
                });
            }
        });
    }

    private static RoomRecord room() {
        Identity host = TestSupport.id("host");
        return new RoomRecord(GroupChat.createPrivate(GroupId.fromSeed("study room"), "Study", host),
                1_000L, 1_000L, "");
    }
}
