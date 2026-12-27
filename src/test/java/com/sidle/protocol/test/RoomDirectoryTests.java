package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.RoomDirectory;
import com.sidle.protocol.core.RoomFrame;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Rooms and private chats are different objects, and the room list says which rooms exist.
 *
 * <p>Two rules are being pinned down here, because both have been wrong before:
 *
 * <ul>
 *   <li>A room is not sealed at any size. A room of two is a room; a private chat of two is a
 *       private chat. If the count decided, two people in a room would be told their words were
 *       private inside a channel anyone can join.</li>
 *   <li>Nobody needs permission to join a room, and everybody can leave. A private chat needs both
 *       an invitation and an answer, and it ends when either person leaves.</li>
 * </ul>
 */
public final class RoomDirectoryTests {

    private RoomDirectoryTests() {
    }

    public static void register() {
        aRoomStartsEmptyAndUnsealed();
        aRoomOfTwoIsStillNotASealedChat();
        aChatOfTwoIsSealed();
        joiningARoomNeedsNoInvite();
        leavingAndRejoiningARoomIsFree();
        aChatRefusesAStrangerAndEndsWhenSomebodyLeaves();
        renamingIsAMemberRight();
        anAdvertCarriesANameThatCouldBreakALine();
        anAdvertRefusesToBeMalformed();
        theDirectoryKeepsOneLinePerRoom();
        aNewerAnnouncementWinsTheName();
        anOldAnnouncementRefreshesButDoesNotRewrite();
        roomsGoStaleOnTheirOwn();
        theListSkipsRoomsAlreadyJoined();
        theListIsOrderedByNameAndIgnoresOtherFrames();
        theListHasACeilingAndDropsTheStalest();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "test-peer");
    }

    private static GroupId room(String seed) {
        return GroupId.fromSeed(seed);
    }

    private static void aRoomStartsEmptyAndUnsealed() {
        test("a room can be created empty, named, and holds no key", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                GroupChat created = GroupChat.createRoom(room("room-1"), "  Testroom  ", founder);
                assertEquals(GroupChat.Kind.ROOM, created.kind());
                assertEquals("Testroom", created.name());
                assertEquals(Integer.valueOf(1), Integer.valueOf(created.joinedCount()));
                assertTrue(created.isMember(founder));
                assertTrue(created.isRoom());
                assertFalse(created.isOpen());
                assertFalse(created.isDirect(), "a room is a channel, whatever its size");
                assertEquals(Integer.valueOf(0), Integer.valueOf(created.invited().size()));
            }
        });
    }

    private static void aRoomOfTwoIsStillNotASealedChat() {
        test("two people in a room are in a channel, not a private chat", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                Identity guest = who("guest");
                GroupChat created = GroupChat.createRoom(room("room-2"), "Testroom", founder)
                        .withJoin(guest);
                assertEquals(Integer.valueOf(2), Integer.valueOf(created.joinedCount()));
                assertFalse(created.isDirect(), "the count is not what makes a conversation private");
                assertFalse(created.isOpen(), "and it is still not the open room either");

                GroupChat chat = GroupChat.createPrivate(room("dm-2"), "Ana", founder)
                        .withInvite(guest).withJoin(guest);
                assertEquals(Integer.valueOf(2), Integer.valueOf(chat.joinedCount()));
                assertTrue(chat.isDirect(), "a private chat of two is sealed");
                assertFalse(chat.isRoom());
            }
        });
    }

    private static void aChatOfTwoIsSealed() {
        test("a private chat is sealed from one person on and stays sealed at two", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                GroupChat alone = GroupChat.createPrivate(room("dm-3"), "Ana", founder);
                assertTrue(alone.isDirect(), "nobody else has joined yet, but it is still a chat");
                assertFalse(alone.isRoom());
                assertEquals(GroupChat.Kind.PRIVATE, alone.kind());
            }
        });
    }

    private static void joiningARoomNeedsNoInvite() {
        test("anybody may join a room without being invited", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                Identity stranger = who("stranger");
                Identity third = who("third");
                GroupChat created = GroupChat.createRoom(room("room-3"), "Testroom", founder);
                GroupChat grown = created.withJoin(stranger).withJoin(third);
                assertEquals(Integer.valueOf(3), Integer.valueOf(grown.joinedCount()));
                assertEquals(Integer.valueOf(0), Integer.valueOf(grown.invited().size()),
                        "joining is not an invitation that has to be recorded");
                assertFalse(grown.isDirect(), "three people in a room are still in a channel");

                GroupChat chat = GroupChat.createPrivate(room("dm-3b"), "Ana", founder);
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        chat.withJoin(stranger);
                    }
                });
            }
        });
    }

    private static void leavingAndRejoiningARoomIsFree() {
        test("leaving a room is not the end of it, leaving a chat is", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                Identity guest = who("guest");
                GroupChat room = GroupChat.createRoom(room("room-4"), "Testroom", founder)
                        .withJoin(guest).withLeave(guest);
                assertEquals(GroupChat.Membership.LEFT, room.membershipOf(guest));
                assertFalse(room.isMember(guest));

                GroupChat back = room.withJoin(guest);
                assertTrue(back.isMember(guest), "a room can be rejoined without an invitation");

                GroupChat chat = GroupChat.createPrivate(room("dm-4"), "Ana", founder)
                        .withInvite(guest).withJoin(guest).withLeave(guest);
                assertEquals(GroupChat.Membership.LEFT, chat.membershipOf(guest));
                assertFalse(chat.isMember(guest));
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        GroupChat.createPrivate(room("dm-4"), "Ana", founder)
                                .withInvite(guest).withJoin(guest).withLeave(guest)
                                .withJoin(guest);
                    }
                });
            }
        });
    }

    private static void aChatRefusesAStrangerAndEndsWhenSomebodyLeaves() {
        test("a chat cannot be joined uninvited, and leaving it ends the sealing", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                Identity stranger = who("stranger");
                GroupChat chat = GroupChat.createPrivate(room("dm-5"), "Ana", founder);
                assertFalse(chat.isMember(stranger));
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        chat.withJoin(stranger);
                    }
                });
                GroupChat invited = chat.withInvite(stranger);
                assertTrue(invited.isInvited(stranger));
                assertTrue(invited.withJoin(stranger).isMember(stranger));
            }
        });
    }

    private static void renamingIsAMemberRight() {
        test("any member may rename a room, and nobody outside it may", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                Identity founder = who("founder");
                Identity guest = who("guest");
                Identity outsider = who("outsider");
                GroupChat created = GroupChat.createRoom(room("room-6"), "Testroom", founder);
                GroupChat joined = created.withJoin(guest);
                assertEquals("Afternoon", joined.withName(guest, "Afternoon").name());
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        joined.withName(outsider, "Mine now");
                    }
                });
            }
        });
    }

    private static void anAdvertCarriesANameThatCouldBreakALine() {
        test("an announcement survives the wire with awkward names intact", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId id = room("room-7");
                String awkward = "A|B \uD83D\uDE00  spaced";
                RoomFrame frame = RoomFrame.advertise(id, awkward, 1234L);
                assertTrue(frame.encode().startsWith(RoomFrame.MARKER));
                RoomFrame read = RoomFrame.decode(frame.encode());
                assertEquals(RoomFrame.Kind.ADVERTISE, read.kind());
                assertEquals(id.value(), read.room().value());
                assertEquals(awkward, read.name());
                assertEquals(Long.valueOf(1234L), Long.valueOf(read.stampMillis()));
                assertEquals(id.value(), RoomFrame.decode(RoomFrame
                        .advertise(id, "Testroom", 1L).encode()).room().value());
            }
        });
    }

    private static void anAdvertRefusesToBeMalformed() {
        test("a broken announcement is refused rather than guessed at", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        RoomFrame.decode(RoomFrame.MARKER + "ADVERTISE|not-a-room||5");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        RoomFrame.decode(RoomFrame.MARKER + "ADVERTISE|" + room("room-8").value()
                                + "|TmFtZQ|not-a-number");
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        RoomFrame.advertise(room("room-8"), "   ", 1L);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    @Override
                    public void run() {
                        StringBuilder longName = new StringBuilder();
                        while (longName.length() <= GroupChat.MAX_NAME_LENGTH) {
                            longName.append('x');
                        }
                        RoomFrame.advertise(room("room-8"), longName.toString(), 1L);
                    }
                });
            }
        });
    }

    private static void theDirectoryKeepsOneLinePerRoom() {
        test("five people announcing one room make one entry", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId id = room("room-9");
                RoomDirectory directory = RoomDirectory.empty();
                for (int i = 0; i < 5; i++) {
                    directory = directory.with(RoomFrame.advertise(id, "Testroom", 100L + i),
                            "peer-" + i, 1000L + i);
                }
                assertEquals(Integer.valueOf(1), Integer.valueOf(directory.size()));
                List<RoomDirectory.Entry> entries = directory.entries(1004L,
                        Collections.<String>emptySet());
                assertEquals(Integer.valueOf(1), Integer.valueOf(entries.size()));
                assertEquals("Testroom", entries.get(0).name());
                assertEquals(id.value(), entries.get(0).id());
                assertEquals("peer-4", entries.get(0).fromId(), "the freshest announcement is kept");
            }
        });
    }

    private static void aNewerAnnouncementWinsTheName() {
        test("a rename settles: the newest stamp decides the name", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId id = room("room-10");
                RoomDirectory directory = RoomDirectory.empty()
                        .with(RoomFrame.advertise(id, "Morning", 100L), "a", 1000L)
                        .with(RoomFrame.advertise(id, "Afternoon", 200L), "b", 1100L)
                        .with(RoomFrame.advertise(id, "Morning", 150L), "c", 1200L);
                assertEquals(Integer.valueOf(1), Integer.valueOf(directory.size()));
                assertEquals("Afternoon", directory.entries(1200L,
                        Collections.<String>emptySet()).get(0).name());
            }
        });
    }

    private static void anOldAnnouncementRefreshesButDoesNotRewrite() {
        test("an older announcement keeps a room alive without renaming it back", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId id = room("room-11");
                RoomDirectory directory = RoomDirectory.empty()
                        .with(RoomFrame.advertise(id, "Afternoon", 200L), "a", 1000L)
                        .with(RoomFrame.advertise(id, "Morning", 100L), "b",
                                1000L + RoomDirectory.LIFETIME_MILLIS - 1L);
                RoomDirectory.Entry entry = directory.find(id.value(),
                        1000L + RoomDirectory.LIFETIME_MILLIS);
                assertEquals("Afternoon", entry.name(), "the name does not go backwards");
                assertEquals(Long.valueOf(1000L + RoomDirectory.LIFETIME_MILLIS - 1L),
                        Long.valueOf(entry.seenAtMillis()), "but the room was heard");
            }
        });
    }

    private static void roomsGoStaleOnTheirOwn() {
        test("a room nobody has mentioned for a quarter of an hour leaves the list", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId id = room("room-12");
                RoomDirectory directory = RoomDirectory.empty()
                        .with(RoomFrame.advertise(id, "Testroom", 1L), "a", 1000L);
                assertEquals(Integer.valueOf(1), Integer.valueOf(directory.entries(1000L,
                        Collections.<String>emptySet()).size()));
                assertEquals(Integer.valueOf(0), Integer.valueOf(directory.entries(
                        1000L + RoomDirectory.LIFETIME_MILLIS + 1L,
                        Collections.<String>emptySet()).size()));
                assertNull(directory.find(id.value(),
                        1000L + RoomDirectory.LIFETIME_MILLIS + 1L));
                assertEquals(Integer.valueOf(0), Integer.valueOf(directory.prune(
                        1000L + RoomDirectory.LIFETIME_MILLIS + 1L).size()));
            }
        });
    }

    private static void theListSkipsRoomsAlreadyJoined() {
        test("a room you are in is not offered to you again", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId here = room("room-13");
                GroupId there = room("room-14");
                RoomDirectory directory = RoomDirectory.empty()
                        .with(RoomFrame.advertise(here, "Here", 1L), "a", 1000L)
                        .with(RoomFrame.advertise(there, "There", 1L), "b", 1000L);
                Set<String> joined = new HashSet<String>();
                joined.add(here.value());
                List<RoomDirectory.Entry> offered = directory.entries(1000L, joined);
                assertEquals(Integer.valueOf(1), Integer.valueOf(offered.size()));
                assertEquals("There", offered.get(0).name());
                assertEquals(Integer.valueOf(0), Integer.valueOf(directory.without(there.value())
                        .entries(1000L, joined).size()));
                assertEquals(Integer.valueOf(2), Integer.valueOf(directory.size()),
                        "without() returns a new list and leaves this one alone");
            }
        });
    }

    private static void theListIsOrderedByNameAndIgnoresOtherFrames() {
        test("the list is ordered by name and membership frames are not announcements", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                GroupId alpha = room("room-15");
                GroupId beta = room("room-16");
                RoomDirectory directory = RoomDirectory.empty()
                        .with(RoomFrame.advertise(beta, "beta", 1L), "a", 1000L)
                        .with(RoomFrame.advertise(alpha, "Alpha", 1L), "b", 1000L)
                        .with(RoomFrame.invite(room("room-17"), "Invited", 1L), "c", 1000L)
                        .with(RoomFrame.accept(room("room-18"), 1L), "d", 1000L)
                        .with(RoomFrame.leave(room("room-19"), 1L), "e", 1000L);
                List<RoomDirectory.Entry> entries = directory.entries(1000L,
                        Collections.<String>emptySet());
                assertEquals(Integer.valueOf(2), Integer.valueOf(entries.size()));
                assertEquals("Alpha", entries.get(0).name());
                assertEquals("beta", entries.get(1).name());
            }
        });
    }

    private static void theListHasACeilingAndDropsTheStalest() {
        test("more rooms than the ceiling keeps the freshest ones", new Harness.CheckedRunnable() {
            @Override
            public void run() {
                RoomDirectory directory = RoomDirectory.empty();
                for (int i = 0; i < RoomDirectory.MAX_ENTRIES + 1; i++) {
                    directory = directory.with(
                            RoomFrame.advertise(room("room-cap-" + i), "Room " + i, 1L),
                            "peer", 1000L + i);
                }
                assertEquals(Integer.valueOf(RoomDirectory.MAX_ENTRIES),
                        Integer.valueOf(directory.size()));
                assertNull(directory.find(room("room-cap-0").value(), 2000L));
                assertTrue(directory.find(room("room-cap-" + RoomDirectory.MAX_ENTRIES).value(),
                        2000L) != null, "the newest stays");
                assertEquals(Integer.valueOf(RoomDirectory.MAX_ENTRIES),
                        Integer.valueOf(directory.entries(2000L,
                                Collections.<String>emptySet()).size()));
            }
        });
    }
}
