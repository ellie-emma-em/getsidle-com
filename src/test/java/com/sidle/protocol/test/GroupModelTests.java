package com.sidle.protocol.test;

import com.sidle.protocol.core.ChatExport;
import com.sidle.protocol.core.DeliveryLedger;
import com.sidle.protocol.core.EncryptionDomain;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.InviteLedger;
import com.sidle.protocol.core.Presence;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyRing;
import com.sidle.protocol.core.VisibilityRules;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Group model regressions: identifiers, the two kinds of room, consent and revocation, invite dedupe,
 * the range rule, key rotation, delivery evidence, local block/hide rules and the JSON export.
 */
public final class GroupModelTests {
    private static final long T0 = 1_700_000_000_000L;
    private static final byte[] MATERIAL = "shared-room-entropy-1".getBytes();

    private GroupModelTests() {
    }

    public static void register() {
        groupIdTests();
        broadcastRoomTests();
        privateRoomTests();
        rangeWatchTests();
        inviteLedgerTests();
        roomKeyTests();
        deliveryLedgerTests();
        visibilityTests();
        exportTests();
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
        Harness.test("a departed member needs a fresh invite to rejoin, and can then rejoin",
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
                        GroupChat reinvited = chat.withInvite(guest);
                        Harness.assertTrue(reinvited.isInvited(guest));
                        Harness.assertTrue(reinvited.withJoin(guest).isMember(guest));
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

    private static void roomKeyTests() {
        Harness.test("a room key is deterministic per epoch and distinct across epochs",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKey first = RoomKey.fromMaterial(MATERIAL, 0);
                        RoomKey again = RoomKey.fromMaterial(MATERIAL, 0);
                        RoomKey next = RoomKey.fromMaterial(MATERIAL, 1);
                        Harness.assertEquals(first, again);
                        Harness.assertEquals(first.keyId(), again.keyId());
                        Harness.assertFalse(first.keyId().equals(next.keyId()));
                        Harness.assertEquals(RoomKey.KEY_BYTES, first.key().length);
                        Harness.assertEquals(16, first.keyId().length());
                    }
                });
        Harness.test("a room key never prints its material, and a copy cannot mutate it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKey key = RoomKey.fromMaterial(MATERIAL, 3);
                        Harness.assertFalse(key.toString().contains("-"));
                        byte[] copy = key.key();
                        copy[0] = (byte) (copy[0] + 1);
                        Harness.assertEquals(key, RoomKey.fromMaterial(MATERIAL, 3));
                    }
                });
        Harness.test("a ring keeps every generation, so a rotation does not orphan history",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing ring = RoomKeyRing.founding(MATERIAL);
                        Harness.assertEquals(0, ring.currentEpoch());
                        RoomKeyRing rotated = ring.rotated("entropy-2".getBytes());
                        Harness.assertEquals(1, rotated.currentEpoch());
                        Harness.assertTrue(rotated.canOpen(0));
                        Harness.assertTrue(rotated.canOpen(1));
                        Harness.assertEquals(2, rotated.size());
                        Harness.assertEquals(ring.keyFor(0), rotated.keyFor(0));
                        Harness.assertFalse(ring.canOpen(1));
                    }
                });
        Harness.test("a member accepts a generation from the rotator and can read it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKeyRing rotator = RoomKeyRing.founding(MATERIAL).rotated("e2".getBytes());
                        RoomKeyRing member = RoomKeyRing.founding(MATERIAL)
                                .accept(rotator.current());
                        Harness.assertEquals(rotator.current(), member.current());
                        Harness.assertTrue(member.canOpen(1));
                        Harness.assertEquals(member, RoomKeyRing.restore(Arrays.asList(
                                RoomKey.fromMaterial(MATERIAL, 0), rotator.current())));
                    }
                });
        Harness.test("the rotator is the accepted member with the lowest identity hash",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("a");
                        Identity b = who("b");
                        Identity c = who("c");
                        GroupChat chat = GroupChat.createPrivate(room(), "Room", a)
                                .withInvite(b).withJoin(b)
                                .withInvite(c).withJoin(c);
                        Identity expected = lowestHash(a, b, c);
                        Harness.assertEquals(expected, RoomKeyRing.rotatorOf(chat));
                        GroupChat afterLeave = chat.withLeave(expected);
                        Harness.assertFalse(RoomKeyRing.rotatorOf(afterLeave).equals(expected));
                    }
                });
        Harness.test("a key survives an export round trip through base64url",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKey key = RoomKey.fromMaterial(MATERIAL, 7);
                        String encoded = key.encodedKey();
                        RoomKey decoded = RoomKey.decode(key.epoch(), encoded);
                        Harness.assertEquals(key, decoded);
                        Harness.assertEquals(key.keyId(), decoded.keyId());
                        expectIllegalArgument(new Runnable() {
                            public void run() {
                                RoomKey.decode(1, "not-a-key");
                            }
                        });
                    }
                });
        Harness.test("the open room is plaintext, every private or person-to-person path is sealed",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity me = who("me");
                        GroupChat open = GroupChat.broadcastRoom(room(), me);
                        GroupChat priv = GroupChat.createPrivate(GroupId.fromSeed("p"), "P", me);
                        Harness.assertEquals(EncryptionDomain.OPEN,
                                EncryptionDomain.forRoom(open));
                        Harness.assertEquals(EncryptionDomain.SEALED,
                                EncryptionDomain.forRoom(priv));
                        Harness.assertEquals(EncryptionDomain.SEALED,
                                EncryptionDomain.forDirectMessage());
                        Harness.assertEquals(EncryptionDomain.SEALED,
                                EncryptionDomain.forRequestedData());
                        Harness.assertTrue(EncryptionDomain.OPEN.isPlaintext());
                        Harness.assertFalse(EncryptionDomain.OPEN.requiresSealing());
                        Harness.assertTrue(EncryptionDomain.SEALED.requiresSealing());
                    }
                });
    }

    private static void deliveryLedgerTests() {
        Harness.test("a broadcast counts confirmations against the room it was addressed to",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity a = who("a");
                        Identity b = who("b");
                        Identity c = who("c");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("msg-1", Arrays.asList(a, b, c));
                        Harness.assertEquals(3, ledger.expectedCount("msg-1"));
                        ledger = ledger.withReceipt("msg-1", a, T0).withReceipt("msg-1", c, T0 + 5L);
                        Harness.assertEquals(2, ledger.receivedCount("msg-1"));
                        Harness.assertEquals("2 of 3", ledger.counter("msg-1"));
                        Harness.assertEquals(Collections.singletonList(b), ledger.awaiting("msg-1"));
                        Harness.assertFalse(ledger.isFullyReceived("msg-1"));
                        Harness.assertEquals(Arrays.asList(a, c), ledger.receivers("msg-1"));
                    }
                });
        Harness.test("the counter reaches fully received and the sheet lists who confirmed",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity b = who("b");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("m", Collections.singletonList(b))
                                .withReceipt("m", b, T0);
                        Harness.assertTrue(ledger.isFullyReceived("m"));
                        Harness.assertEquals("1 of 1", ledger.counter("m"));
                        Harness.assertTrue(ledger.awaiting("m").isEmpty());
                    }
                });
        Harness.test("repeated receipts are idempotent and the first instant wins",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity b = who("b");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("m", Collections.singletonList(b))
                                .withReceipt("m", b, T0)
                                .withReceipt("m", b, T0 + 60_000L);
                        Harness.assertEquals(1, ledger.receivedCount("m"));
                        Harness.assertEquals(Collections.singletonList(b), ledger.receivers("m"));
                    }
                });
        Harness.test("a receipt from outside the audience is ignored, not invented into the count",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity b = who("b");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("m", Collections.singletonList(b))
                                .withReceipt("m", who("stranger"), T0);
                        Harness.assertEquals(0, ledger.receivedCount("m"));
                    }
                });
        Harness.test("a member who joins later widens the audience without losing receipts",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity b = who("b");
                        Identity late = who("late");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("m", Collections.singletonList(b))
                                .withReceipt("m", b, T0)
                                .withExpected("m", Arrays.asList(b, late));
                        Harness.assertEquals(2, ledger.expectedCount("m"));
                        Harness.assertEquals(1, ledger.receivedCount("m"));
                        Harness.assertEquals(Collections.singletonList(late), ledger.awaiting("m"));
                    }
                });
        Harness.test("a direct message has exactly one recipient and reports when they had it",
                new Harness.CheckedRunnable() {
                    public void run() {
                        Identity peer = who("peer");
                        DeliveryLedger ledger = DeliveryLedger.empty()
                                .track("dm-1", Collections.singletonList(peer));
                        Harness.assertEquals("0 of 1", ledger.counter("dm-1"));
                        Harness.assertTrue(ledger.withReceipt("dm-1", peer, T0)
                                .isFullyReceived("dm-1"));
                        Harness.assertEquals(0, ledger.forget("dm-1").expectedCount("dm-1"));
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

    private static void exportTests() {
        Harness.test("hidden messages are exported by default, marked hidden, with their seal state",
                new Harness.CheckedRunnable() {
                    public void run() {
                        String json = ChatExport.toJson(Collections.singletonList(sampleChat()),
                                sampleKeys(), true);
                        Harness.assertTrue(json.contains("\"hidden\": true"));
                        Harness.assertTrue(json.contains("\"hidden\": false"));
                        Harness.assertTrue(json.contains("\"sealed\": true"));
                        Harness.assertTrue(json.contains(
                                "\"id\": \"0123456789abcdef0123456789abcdef\""));
                    }
                });
        Harness.test("the caller may leave hidden messages out without losing the chat",
                new Harness.CheckedRunnable() {
                    public void run() {
                        String json = ChatExport.toJson(Collections.singletonList(sampleChat()),
                                sampleKeys(), false);
                        Harness.assertFalse(json.contains("\"hidden\": true"));
                        Harness.assertTrue(json.contains("visible line"));
                        Harness.assertTrue(json.contains("\"title\": \"Trail crew\""));
                    }
                });
        Harness.test("an export carries the room keys that make a private backup readable",
                new Harness.CheckedRunnable() {
                    public void run() {
                        RoomKey key = RoomKey.fromMaterial(MATERIAL, 0);
                        String json = ChatExport.toJson(Collections.<ChatExport.Chat>emptyList(),
                                Collections.singletonList(new ChatExport.RoomKeyEntry(
                                        GroupId.fromSeed("s").value(), key)), true);
                        Harness.assertEquals(ChatExport.FORMAT, 2);
                        Harness.assertTrue(json.contains("\"keyId\": \"" + key.keyId() + "\""));
                        Harness.assertTrue(json.contains("\"key\": \""));
                        Harness.assertTrue(json.contains("\"epoch\": 0"));
                        RoomKey restored = RoomKey.decode(0, key.encodedKey());
                        Harness.assertEquals(key, restored);
                    }
                });
        Harness.test("the export escapes what JSON requires and keeps bodies intact",
                new Harness.CheckedRunnable() {
                    public void run() {
                        ChatExport.Message message = new ChatExport.Message("m1",
                                who("a").identityHash(), T0,
                                "quote \" backslash \\ newline \n tab \t", false, true, "delivered");
                        String json = ChatExport.toJson(Collections.singletonList(
                                new ChatExport.Chat("g1", "private", "Room",
                                        Collections.singletonList(message))),
                                Collections.<ChatExport.RoomKeyEntry>emptyList(), true);
                        Harness.assertTrue(json.contains(
                                "quote \\\" backslash \\\\ newline \\n tab \\t"));
                        Harness.assertTrue(json.contains("\"state\": \"delivered\""));
                    }
                });
    }

    private static ChatExport.Chat sampleChat() {
        List<ChatExport.Message> messages = new ArrayList<ChatExport.Message>();
        messages.add(new ChatExport.Message("m1", who("a").identityHash(), T0, "visible line", false,
                true, "delivered"));
        messages.add(new ChatExport.Message("m2", who("b").identityHash(), T0 + 10L, "hidden line",
                true, true, "received"));
        return new ChatExport.Chat(GroupId.of("0123456789abcdef0123456789abcdef").value(),
                "private", "Trail crew", messages);
    }

    private static List<ChatExport.RoomKeyEntry> sampleKeys() {
        return Collections.singletonList(new ChatExport.RoomKeyEntry(
                GroupId.fromSeed("room-seed").value(), RoomKey.fromMaterial(MATERIAL, 0)));
    }

    private static Identity lowestHash(Identity... candidates) {
        Identity chosen = candidates[0];
        for (Identity candidate : candidates) {
            if (candidate.identityHash().compareTo(chosen.identityHash()) < 0) {
                chosen = candidate;
            }
        }
        return chosen;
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
