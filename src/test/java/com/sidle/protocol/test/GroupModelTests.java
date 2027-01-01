package com.sidle.protocol.test;

import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.Presence;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.VisibilityRules;

import java.util.Collections;
import java.util.List;

/**
 * Group model regressions: identifiers, the open room, the range rule, and local block/hide rules.
 *
 * <p>There is one room, and it is the open room. Private conversations are peer-to-peer on the wire
 * with no room of their own, so this suite only covers the open room's membership (which is proximity,
 * never agreement) and the visibility rules that filter it.
 */
public final class GroupModelTests {
    private static final long T0 = 1_700_000_000_000L;

    private GroupModelTests() {
    }

    public static void register() {
        groupIdTests();
        broadcastRoomTests();
        rangeWatchTests();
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
        Harness.test("the broadcast audience excludes the sender and blocked peers",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity near = who("near");
                        Identity blocked = who("blocked");
                        Identity blocked2 = who("blocked2");
                        GroupChat room = GroupChat.broadcastRoom(room(), me)
                                .withJoin(near).withJoin(blocked).withJoin(blocked2);
                        Harness.assertEquals(3,
                                room.broadcastAudience(me, VisibilityRules.none()).size());
                        List<Identity> filtered = room.broadcastAudience(
                                me, VisibilityRules.none().withBlocked(near).withBlocked(blocked));
                        Harness.assertEquals(Collections.singletonList(blocked2), filtered);
                    }
                });
        Harness.test("a peer already counted stays counted on a repeat join, never duplicated",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        Identity peer = who("peer");
                        GroupChat room = GroupChat.broadcastRoom(room(), me)
                                .withJoin(peer).withJoin(peer);
                        Harness.assertEquals(2, room.joinedCount());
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
