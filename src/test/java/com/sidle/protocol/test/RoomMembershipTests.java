package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.RoomFrame;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Private rooms: the six things that can happen to one, and the rules that decide what they mean.
 *
 * <p>These are the assertions the screens will lean on. If a frame can be forged into a room the
 * invitee never agreed to, or a member who left can walk back in uninvited, or a rename can be
 * performed by somebody who is not in the room, the app is wrong no matter how it looks.
 */
public final class RoomMembershipTests {

    private RoomMembershipTests() {
    }

    public static void register() {
        frameRoundTrips();
        frameRefusals();
        nameHandling();
        privateRoomLifecycle();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "test-peer");
    }

    private static GroupId room(String seed) {
        return GroupId.fromSeed(seed);
    }

    private static void frameRoundTrips() {
        test("every membership frame survives the wire with its room and stamp", new Harness.CheckedRunnable() {
            public void run() {
                GroupId id = room("picnic");
                Identity subject = who("carol");
                RoomFrame[] frames = new RoomFrame[] {
                        RoomFrame.invite(id, "Saturday picnic", 1L),
                        RoomFrame.accept(id, 2L),
                        RoomFrame.decline(id, 3L),
                        RoomFrame.rename(id, "Sunday picnic", 4L),
                        RoomFrame.leave(id, 5L),
                        RoomFrame.revoke(id, subject, 6L),
                        RoomFrame.join(id, subject, 8L)
                };
                for (RoomFrame frame : frames) {
                    RoomFrame decoded = RoomFrame.decode(frame.encode());
                    assertEquals(frame, decoded);
                    assertEquals(id, decoded.room());
                    assertEquals(frame.kind(), decoded.kind());
                    assertEquals(frame.stampMillis(), decoded.stampMillis());
                    assertTrue(RoomFrame.looksLikeRoomFrame(frame.encode()));
                }
            }
        });

        test("an invitation carries the name the invitee will see before agreeing", new Harness.CheckedRunnable() {
            public void run() {
                RoomFrame invite = RoomFrame.invite(room("picnic"), "  Saturday picnic  ", 10L);
                assertEquals("Saturday picnic", invite.name());
                assertEquals("Saturday picnic", RoomFrame.decode(invite.encode()).name());
            }
        });

        test("a revocation names the person being removed, and only that frame names anybody",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity carol = who("carol");
                        RoomFrame revoke = RoomFrame.revoke(room("picnic"), carol, 11L);
                        assertEquals(carol, revoke.subject());
                        assertEquals(carol, RoomFrame.join(room("picnic"), carol, 13L).subject());
                        assertEquals(carol, RoomFrame.decode(revoke.encode()).subject());
                        final RoomFrame leave = RoomFrame.leave(room("picnic"), 12L);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                leave.subject();
                            }
                        });
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                leave.name();
                            }
                        });
                    }
                });

        test("a frame is never mistaken for something a person typed", new Harness.CheckedRunnable() {
            public void run() {
                assertTrue(RoomFrame.looksLikeRoomFrame(
                        RoomFrame.accept(room("picnic"), 1L).encode()));
                assertFalse(RoomFrame.looksLikeRoomFrame("meet at the gate"));
                assertFalse(RoomFrame.looksLikeRoomFrame(""));
                assertFalse(RoomFrame.looksLikeRoomFrame(null));
                assertFalse(RoomFrame.looksLikeRoomFrame("\u0001RM1|" + room("picnic").value()
                        + "|" + who("a").identityHash() + "|meet at the gate"));
            }
        });
    }

    private static void frameRefusals() {
        test("a frame that cannot be understood is refused, not guessed at", new Harness.CheckedRunnable() {
            public void run() {
                final GroupId id = room("picnic");
                // Wrong field count, unknown kind, and a payload where the kind takes none.
                refuse("\u0001RF1|ACCEPT|" + id.value() + "|0");
                refuse("\u0001RF1|PARTY|" + id.value() + "||0");
                refuse("\u0001RF1|ACCEPT|" + id.value() + "|surprise|0");
                // A room id that is not a room id, and a stamp that is not a stamp.
                refuse("\u0001RF1|ACCEPT|not-a-room||0");
                refuse("\u0001RF1|ACCEPT|" + id.value() + "||yesterday");
                refuse("\u0001RF1|ACCEPT|" + id.value() + "||-5");
                // A revocation that names nobody in particular.
                refuse("\u0001RF1|REVOKE|" + id.value() + "|carol|0");
                // An old-version frame must not be read with new rules.
                refuse("\u0001RF2|ACCEPT|" + id.value() + "||0");
                // Oversized frames are dropped before parsing.
                StringBuilder huge = new StringBuilder("\u0001RF1|ACCEPT|");
                huge.append(id.value());
                huge.append("||0");
                while (huge.length() < RoomFrame.MAX_FRAME_CHARS + 1) {
                    huge.append(' ');
                }
                refuse(huge.toString());
            }
        });
    }

    private static void refuse(final String text) {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                RoomFrame.decode(text);
            }
        });
    }

    private static void nameHandling() {
        test("a name with an emoji, a pipe or an edge space still arrives intact", new Harness.CheckedRunnable() {
            public void run() {
                String[] names = {"Пикник ☕", "a|b", "  padded  ", "ünïcode — ok", "x"};
                for (String name : names) {
                    RoomFrame frame = RoomFrame.rename(room("picnic"), name, 7L);
                    assertEquals(name.trim(), RoomFrame.decode(frame.encode()).name());
                    assertFalse(frame.encode().contains("|" + name.trim() + "|"));
                }
            }
        });

        test("a name the room would refuse is refused on the wire too", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        StringBuilder long_ = new StringBuilder();
                        for (int i = 0; i <= GroupChat.MAX_NAME_LENGTH; i++) {
                            long_.append('n');
                        }
                        RoomFrame.rename(room("picnic"), long_.toString(), 1L);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        RoomFrame.rename(room("picnic"), "   ", 1L);
                    }
                });
            }
        });
    }

    private static void privateRoomLifecycle() {
        test("a private room starts with its founder and nobody else", new Harness.CheckedRunnable() {
            public void run() {
                Identity alice = who("alice");
                GroupChat chat = GroupChat.createPrivate(room("picnic"), "Saturday picnic", alice);
                assertEquals(GroupChat.Kind.PRIVATE, chat.kind());
                assertEquals("Saturday picnic", chat.name());
                assertTrue(chat.isMember(alice));
                assertEquals(1, chat.joinedCount());
                assertFalse(chat.isOpen());
            }
        });

        test("an invite is one deep, and only an invitee may join", new Harness.CheckedRunnable() {
            public void run() {
                Identity alice = who("alice");
                Identity bob = who("bob");
                Identity carol = who("carol");
                GroupChat chat = GroupChat.createPrivate(room("picnic"), "Picnic", alice);
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        GroupChat.createPrivate(room("picnic"), "Picnic", who("alice"))
                                .withJoin(who("carol"));
                    }
                });
                chat = chat.withInvite(bob);
                assertEquals(GroupChat.Membership.INVITED, chat.membershipOf(bob));
                // A repeated invite changes nothing: a duplicated frame cannot grow the room.
                assertEquals(chat, chat.withInvite(bob));
                chat = chat.withJoin(bob);
                assertTrue(chat.isMember(bob));
                // Carol was never invited, so she is not in this room's society at all.
                Harness.assertNull(chat.membershipOf(carol));
                assertFalse(chat.isMember(carol));
                assertFalse(chat.isInvited(carol));
            }
        });

        test("only an accepted member renames a room, and the id never changes", new Harness.CheckedRunnable() {
            public void run() {
                Identity alice = who("alice");
                Identity bob = who("bob");
                GroupChat chat = GroupChat.createPrivate(room("picnic"), "Picnic", alice)
                        .withInvite(bob);
                final GroupChat invitedOnly = chat;
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        invitedOnly.withName(bob, "Bob's room");
                    }
                });
                assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        invitedOnly.withName(who("mallory"), "Mallory's room");
                    }
                });
                GroupChat renamed = invitedOnly.withJoin(bob).withName(bob, "Bob's room");
                assertEquals("Bob's room", renamed.name());
                assertEquals(invitedOnly.id(), renamed.id());
            }
        });

        test("leaving keeps private history but closes that membership incarnation forever",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity alice = who("alice");
                        Identity bob = who("bob");
                        GroupChat chat = GroupChat.createPrivate(room("picnic"), "Picnic", alice)
                                .withInvite(bob)
                                .withJoin(bob);
                        GroupChat afterLeave = chat.withLeave(bob);
                        assertEquals(GroupChat.Membership.LEFT, afterLeave.membershipOf(bob));
                        assertTrue(afterLeave.isMember(alice));
                        assertEquals(1, afterLeave.joinedCount());
                        assertEquals(1, afterLeave.departed().size());
                        assertEquals("Picnic", afterLeave.name());
                        // Coming back needs a fresh invite: a self-declared join is refused.
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                GroupChat.createPrivate(room("picnic"), "Picnic", who("alice"))
                                        .withInvite(who("bob"))
                                        .withJoin(who("bob"))
                                        .withLeave(who("bob"))
                                        .withJoin(who("bob"));
                            }
                        });
                        // A delayed accept or ciphertext cannot become valid in this room again.
                        assertThrows(IllegalStateException.class, () -> afterLeave.withInvite(bob));
                        GroupChat fresh = GroupChat.createPrivate(room("picnic-again"), "Picnic", alice)
                                .withInvite(bob).withJoin(bob);
                        assertFalse(afterLeave.id().equals(fresh.id()));
                        assertTrue(fresh.isMember(bob));
                    }
                });

        test("a private chat has two seats and a departure ends the whole incarnation",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity alice = who("alice");
                        Identity bob = who("bob");
                        Identity carol = who("carol");
                        final GroupChat invited = GroupChat.createPrivate(
                                room("picnic"), "Picnic", alice).withInvite(bob);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                invited.withInvite(who("carol"));
                            }
                        });
                        final GroupChat joined = invited.withJoin(bob);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                joined.withInvite(who("carol"));
                            }
                        });
                        final GroupChat ended = joined.withLeave(bob);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                                    public void run() {
                                        ended.withInvite(carol);
                                    }
                                });
                    }
                });

        test("a delayed acceptance cannot reopen a private chat after its founder left",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity alice = who("alice");
                        Identity bob = who("bob");
                        GroupChat offered = GroupChat.createPrivate(room("picnic"), "Picnic", alice)
                                .withInvite(bob);
                        final GroupChat ended = offered.withLeave(alice);
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                ended.withJoin(who("bob"));
                            }
                        });
                    }
                });

        test("the open room refuses every membership decision a private one allows",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final Identity alice = who("alice");
                        final GroupChat open = GroupChat.broadcastRoom(room("open"), alice);
                        assertTrue(open.isOpen());
                        assertEquals(GroupChat.BROADCAST_NAME, open.name());
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                open.withName(alice, "Whatever");
                            }
                        });
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                open.withInvite(who("bob"));
                            }
                        });
                        assertThrows(IllegalStateException.class, new Harness.CheckedRunnable() {
                            public void run() {
                                open.withLeave(alice);
                            }
                        });
                    }
                });

        test("a room restored from storage behaves like the room that was saved",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity alice = who("alice");
                        Identity bob = who("bob");
                        GroupChat chat = GroupChat.createPrivate(room("picnic"), "Picnic", alice)
                                .withInvite(bob)
                                .withJoin(bob)
                                .withName(alice, "Renamed");
                        Map<Identity, GroupChat.Membership> members =
                                new LinkedHashMap<Identity, GroupChat.Membership>();
                        members.put(alice, GroupChat.Membership.JOINED);
                        members.put(bob, GroupChat.Membership.JOINED);
                        GroupChat restored = GroupChat.restore(chat.id(), chat.kind(), chat.name(),
                                members);
                        assertEquals(chat, restored);
                        assertEquals("Renamed", restored.name());
                        assertEquals(2, restored.joinedCount());
                        // The stored name is still subject to the rules: the open room is never
                        // restored under a member-chosen name.
                        GroupChat open = GroupChat.restore(room("open"),
                                GroupChat.Kind.BROADCAST, "Someone's name", members);
                        assertEquals(GroupChat.BROADCAST_NAME, open.name());
                    }
                });
    }
}
