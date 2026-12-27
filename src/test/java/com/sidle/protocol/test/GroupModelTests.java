package com.sidle.protocol.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InviteLedger;
import com.sidle.protocol.core.Presence;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.VisibilityRules;

import java.util.Collections;
import java.util.List;

/**
 * Group model regressions: identifiers, the two kinds of room, consent and revocation, invite dedupe,
 * the range rule, membership, and local block/hide rules.
 */
public final class GroupModelTests {
    private static final long T0 = 1_700_000_000_000L;

    private GroupModelTests() {
    }

    public static void register() {
        groupIdTests();
        broadcastRoomTests();
        privateRoomTests();
        rangeWatchTests();
        inviteLedgerTests();
        visibilityTests();
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "test-peer");
    }

    private static GroupId room() {
        return GroupId.fromSeed("room-seed");
    }

    private static void groupIdTests() {
        Harness.test("group id is derived deterministically from its seed", new Harness.CheckedRunnable() {
            public void run() {
                GroupId first = GroupId.fromSeed("founder-1:nonce-1");
                GroupId second = GroupId.fromSeed("founder-1:nonce-1");
                Harness.assertEquals(first, second);
                Harness.assertEquals(32, first.value().length());
                Harness.assertFalse(first.equals(GroupId.fromSeed("founder-1:nonce-2")));
            }
        });
        Harness.test("group id rejects anything that is not 32 lowercase hex characters",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertEquals(32,
                                GroupId.of("0123456789abcdef0123456789abcdef").value().length());
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                GroupId.of("0123456789ABCDEF0123456789abcdef");
                            }
                        });
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                GroupId.of("short");
                            }
                        });
                    }
                });
    }

    private static void broadcastRoomTests() {
        Harness.test("the open room is named by the protocol and nobody may rename it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final Identity me = who("me");
                        final GroupChat room = GroupChat.broadcastRoom(room(), me);
                        Harness.assertEquals(GroupChat.BROADCAST_NAME, room.name());
                        Harness.assertTrue(room.isOpen());
                        Harness.assertEquals(GroupChat.Kind.BROADCAST, room.kind());
                        expectIllegalState(new Runnable() {
                            public void run() {
                                room.withName(me, "Our room");
                            }
                        });
                    }
                });
        Harness.test("the open room takes no invites and cannot be left, because range decides",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final Identity me = who("me");
                        final GroupChat room = GroupChat.broadcastRoom(room(), me);
                        final Identity stranger = who("stranger");
                        expectIllegalState(new Runnable() {
                            public void run() {
                                room.withInvite(stranger);
                            }
                        });
                        expectIllegalState(new Runnable() {
                            public void run() {
                                room.withLeave(me);
                            }
                        });
                    }
                });
        Harness.test("a peer who becomes reachable is simply in the open room, no consent needed",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity peer = who("peer");
                        GroupChat room = GroupChat.broadcastRoom(room(), me).withJoin(peer);
                        Harness.assertTrue(room.isMember(peer));
                        Harness.assertEquals(2, room.joinedCount());
                        Harness.assertEquals(Collections.singletonList(peer),
                                room.broadcastAudience(me, VisibilityRules.none()));
                    }
                });
        Harness.test("a rename attempt cannot change the open room's id, name or membership",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        GroupChat room = GroupChat.broadcastRoom(room(), me);
                        try {
                            room.withName(me, "Renamed");
                        } catch (IllegalStateException expected) {
                            Harness.assertEquals(GroupId.fromSeed("room-seed"), room.id());
                            Harness.assertEquals(GroupChat.BROADCAST_NAME, room.name());
                            return;
                        }
                        throw new AssertionError("The open room accepted a rename");
                    }
                });
    }

    private static void privateRoomTests() {
        Harness.test("an accepted member may rename a private room and the id never changes",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity founder = who("founder");
                        GroupChat chat = GroupChat.createPrivate(room(), "Trail crew", founder);
                        Harness.assertFalse(chat.isOpen());
                        Harness.assertEquals(GroupChat.Kind.PRIVATE, chat.kind());
                        GroupChat renamed = chat.withName(founder, "  Summit run  ");
                        Harness.assertEquals("Summit run", renamed.name());
                        Harness.assertEquals(chat.id(), renamed.id());
                        Harness.assertEquals(1, renamed.joinedCount());
                    }
                });
        Harness.test("an invitee who has not accepted cannot rename, and neither can a departed member",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final Identity founder = who("founder");
                        final Identity guest = who("guest");
                        final GroupChat chat = GroupChat.createPrivate(room(), "Room", founder)
                                .withInvite(guest);
                        expectIllegalState(new Runnable() {
                            public void run() {
                                chat.withName(guest, "Mine now");
                            }
                        });
                        final GroupChat joined = chat.withJoin(guest).withLeave(guest);
                        expectIllegalState(new Runnable() {
                            public void run() {
                                joined.withName(guest, "Mine still");
                            }
                        });
                        Harness.assertEquals("Room", joined.withName(founder, "Room").name());
                    }
                });
        Harness.test("invites are one deep, so duplicates dedupe", new Harness.CheckedRunnable() {
            public void run() {
                Identity founder = who("founder");
                Identity guest = who("guest");
                GroupChat chat = GroupChat.createPrivate(room(), "Room", founder)
                        .withInvite(guest).withInvite(guest).withInvite(guest);
                Harness.assertTrue(chat.isInvited(guest));
                Harness.assertFalse(chat.isMember(guest));
                Harness.assertEquals(1, chat.invited().size());
                Harness.assertEquals(1, chat.joinedCount());
            }
        });
        Harness.test("whoever agrees joins; revocation leaves the others in place with history",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity founder = who("founder");
                        Identity guest = who("guest");
                        Identity third = who("third");
                        GroupChat chat = GroupChat.createPrivate(room(), "Room", founder)
                                .withInvite(guest).withInvite(third)
                                .withJoin(guest).withJoin(third);
                        Harness.assertEquals(3, chat.joinedCount());
                        GroupChat afterLeave = chat.withLeave(third);
                        Harness.assertEquals(GroupChat.Membership.LEFT, afterLeave.membershipOf(third));
                        Harness.assertEquals(2, afterLeave.joinedCount());
                        Harness.assertEquals(1, afterLeave.departed().size());
                        Harness.assertEquals(Collections.singletonList(guest),
                                afterLeave.broadcastAudience(founder, VisibilityRules.none()));
                        Harness.assertEquals("Room", afterLeave.name());
                    }
                });
        Harness.test("a departed private member needs a genuinely new chat incarnation",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity founder = who("founder");
                        final Identity guest = who("guest");
                        final GroupChat chat = GroupChat.createPrivate(room(), "Room", founder)
                                .withInvite(guest).withJoin(guest).withLeave(guest);
                        expectIllegalState(new Runnable() {
                            public void run() {
                                chat.withJoin(guest);
                            }
                        });
                        expectIllegalState(new Runnable() {
                            public void run() {
                                chat.withInvite(guest);
                            }
                        });
                        GroupChat reinvited = GroupChat.createPrivate(GroupId.of(room().value().substring(1) + "0"), "Room", founder)
                                .withInvite(guest).withJoin(guest);
                        Harness.assertFalse(chat.id().equals(reinvited.id()));
                        Harness.assertTrue(reinvited.isMember(guest));
                    }
                });
        Harness.test("being out of range changes no membership: the room keeps the member",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity founder = who("founder");
                        Identity wanderer = who("wanderer");
                        GroupChat chat = GroupChat.createPrivate(room(), "Room", founder)
                                .withInvite(wanderer).withJoin(wanderer);
                        RangeWatch watch = RangeWatch.empty()
                                .withContact(wanderer, T0);
                        Harness.assertFalse(watch.isReachable(wanderer, T0 + 600_000L));
                        Harness.assertTrue(chat.isMember(wanderer));
                        Harness.assertEquals(2, chat.joinedCount());
                    }
                });
        Harness.test("the broadcast audience is the accepted room minus the sender and blocked peers",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity friend = who("friend");
                        Identity blocker = who("blocker");
                        GroupChat chat = GroupChat.createPrivate(room(), "Room", me)
                                .withInvite(friend).withJoin(friend)
                                .withInvite(blocker).withJoin(blocker);
                        Harness.assertEquals(2,
                                chat.broadcastAudience(me, VisibilityRules.none()).size());
                        List<Identity> filtered =
                                chat.broadcastAudience(me, VisibilityRules.none().withBlocked(friend));
                        Harness.assertEquals(Collections.singletonList(blocker), filtered);
                    }
                });
        Harness.test("a bad room name is refused", new Harness.CheckedRunnable() {
            public void run() {
                final Identity founder = who("founder");
                final GroupChat chat = GroupChat.createPrivate(room(), "Room", founder);
                expectIllegalArgument(new Runnable() {
                    public void run() {
                        chat.withName(founder, "   ");
                    }
                });
                StringBuilder longName = new StringBuilder();
                for (int i = 0; i < GroupChat.MAX_NAME_LENGTH + 1; i++) {
                    longName.append('x');
                }
                final String tooLong = longName.toString();
                expectIllegalArgument(new Runnable() {
                    public void run() {
                        chat.withName(founder, tooLong);
                    }
                });
            }
        });
    }

    private static void rangeWatchTests() {
        Harness.test("a member is in range while the last contact is under three minutes old",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty().withContact(peer, T0);
                        Harness.assertTrue(watch.isReachable(peer, T0));
                        Harness.assertTrue(watch.isReachable(peer, T0 + 179_999L));
                        Harness.assertFalse(watch.isReachable(peer,
                                T0 + RangeWatch.OUT_OF_RANGE_AFTER_MS));
                    }
                });
        Harness.test("the out-of-range instant is derived, so the transcript marker is exact",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty().withContact(peer, T0);
                        Presence reachable = watch.presenceOf(peer, T0 + 1_000L);
                        Harness.assertTrue(reachable.isReachable());
                        Harness.assertEquals(T0, reachable.sinceMillis());
                        Presence gone = watch.presenceOf(peer, T0 + 400_000L);
                        Harness.assertFalse(gone.isReachable());
                        Harness.assertEquals(T0 + RangeWatch.OUT_OF_RANGE_AFTER_MS,
                                gone.sinceMillis());
                        Harness.assertEquals(400_000L, gone.silentMillis());
                    }
                });
        Harness.test("coming back into range restores the member without a rejoin handshake",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        RangeWatch watch = RangeWatch.empty()
                                .withContact(peer, T0)
                                .withContact(peer, T0 + 500_000L);
                        Presence back = watch.presenceOf(peer, T0 + 500_000L);
                        Harness.assertTrue(back.isReachable());
                        Harness.assertEquals(T0 + 500_000L, back.sinceMillis());
                    }
                });
        Harness.test("a member never heard from is out of range and marked as never seen",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Presence presence = RangeWatch.empty().presenceOf(who("stranger"), T0);
                        Harness.assertFalse(presence.isReachable());
                        Harness.assertEquals(Presence.NEVER_SEEN, presence.sinceMillis());
                    }
                });
        Harness.test("range lists split the watch into reachable and silent members",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity near = who("near");
                        Identity far = who("far");
                        RangeWatch watch = RangeWatch.empty()
                                .withContact(near, T0 + 200_000L)
                                .withContact(far, T0);
                        Harness.assertEquals(Collections.singletonList(near),
                                watch.reachableAt(T0 + 200_000L));
                        Harness.assertEquals(Collections.singletonList(far),
                                watch.unreachableAt(T0 + 200_000L));
                        Harness.assertEquals(1, watch.withoutContact(far).size());
                    }
                });
        Harness.test("an older ping never overwrites a newer one", new Harness.CheckedRunnable() {
            public void run() {
                Identity peer = who("peer");
                RangeWatch watch = RangeWatch.empty()
                        .withContact(peer, T0 + 10_000L)
                        .withContact(peer, T0);
                Harness.assertEquals(T0 + 10_000L,
                        watch.presenceOf(peer, T0 + 10_000L).sinceMillis());
            }
        });
        Harness.test("recent contact protects an active identity from bounded-watch eviction",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RangeWatch watch = RangeWatch.empty();
                        for (int i = 0; i < RangeWatch.MAX_OBSERVATIONS; i++) {
                            watch = watch.withContact(who("range-bound-" + i), T0 + i);
                        }
                        Identity active = who("range-bound-0");
                        Identity leastRecent = who("range-bound-1");
                        watch = watch.withContact(active, T0 + 600_000L);
                        Identity extra = who("range-bound-extra");
                        watch = watch.withContact(extra, T0 + 600_001L);
                        Harness.assertEquals(RangeWatch.MAX_OBSERVATIONS, watch.size());
                        Harness.assertTrue(watch.members().contains(active));
                        Harness.assertFalse(watch.members().contains(leastRecent));
                        Harness.assertEquals(active,
                                watch.members().get(RangeWatch.MAX_OBSERVATIONS - 2));
                        Harness.assertEquals(extra,
                                watch.members().get(RangeWatch.MAX_OBSERVATIONS - 1));
                    }
                });
        Harness.test("presence rejects a negative local clock rather than overflowing silence",
                new Harness.CheckedRunnable() {
                    public void run() {
                        final RangeWatch watch = RangeWatch.empty().withContact(who("peer"), 1L);
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                watch.presenceOf(who("peer"), Long.MIN_VALUE);
                            }
                        });
                    }
                });
    }

    private static void inviteLedgerTests() {
        Harness.test("a duplicate invite is dropped while the first is unanswered",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId group = room();
                        Identity guest = who("guest");
                        InviteLedger ledger = InviteLedger.empty().withInvite(group, guest, T0);
                        Harness.assertTrue(ledger.isPending(group, guest, T0 + 1_000L));
                        Harness.assertEquals(ledger, ledger.withInvite(group, guest, T0 + 1_000L));
                        Harness.assertEquals(1, ledger.pendingCount(T0 + 1_000L));
                    }
                });
        Harness.test("an unanswered invite expires so a genuinely lost invite can be retried",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId group = room();
                        Identity guest = who("guest");
                        InviteLedger ledger = InviteLedger.empty().withInvite(group, guest, T0);
                        long expired = T0 + InviteLedger.PENDING_TTL_MS;
                        Harness.assertFalse(ledger.isPending(group, guest, expired));
                        Harness.assertEquals(0, ledger.pendingCount(expired));
                        Harness.assertEquals(1,
                                ledger.withInvite(group, guest, expired).pendingCount(expired));
                    }
                });
        Harness.test("joining or revoking clears the outstanding invite, and so does the whole room",
                new Harness.CheckedRunnable() {
                    public void run() {
                        GroupId group = room();
                        Identity guest = who("guest");
                        Identity other = who("other");
                        InviteLedger ledger = InviteLedger.empty()
                                .withInvite(group, guest, T0)
                                .withInvite(group, other, T0);
                        Harness.assertFalse(ledger.without(group, guest).isPending(group, guest, T0));
                        Harness.assertEquals(0, ledger.withoutGroup(group).pendingCount(T0));
                    }
                });
    }

    private static void visibilityTests() {
        Harness.test("blocking refuses an identity outright and outranks a local hide",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity noisy = who("noisy");
                        VisibilityRules rules = VisibilityRules.none().withHidden(noisy);
                        Harness.assertTrue(rules.isHidden(noisy));
                        Harness.assertFalse(rules.isVisible(noisy));
                        VisibilityRules blocked = rules.withBlocked(noisy);
                        Harness.assertTrue(blocked.isBlocked(noisy));
                        Harness.assertFalse(blocked.isHidden(noisy));
                        Harness.assertTrue(blocked.withoutBlocked(noisy).isVisible(noisy));
                    }
                });
        Harness.test("hiding is reversible and cannot apply to a blocked identity",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity chatty = who("chatty");
                        VisibilityRules rules = VisibilityRules.none().withHidden(chatty);
                        Harness.assertEquals(1, rules.hiddenCount());
                        Harness.assertTrue(rules.withoutHidden(chatty).isVisible(chatty));
                        final VisibilityRules blocked =
                                VisibilityRules.none().withBlocked(chatty);
                        expectIllegalState(new Runnable() {
                            public void run() {
                                blocked.withHidden(chatty);
                            }
                        });
                    }
                });
        Harness.test("block and hide state never leaks into equality of unrelated rules",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Harness.assertEquals(VisibilityRules.none(), VisibilityRules.none());
                        Harness.assertFalse(VisibilityRules.none().withBlocked(who("a"))
                                .equals(VisibilityRules.none().withBlocked(who("b"))));
                    }
                });
    }

    private static void expectIllegalArgument(Runnable body) {
        try {
            body.run();
        } catch (IllegalArgumentException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalArgumentException");
    }

    private static void expectIllegalState(Runnable body) {
        try {
            body.run();
        } catch (IllegalStateException expected) {
            return;
        }
        throw new AssertionError("Expected IllegalStateException");
    }
}
