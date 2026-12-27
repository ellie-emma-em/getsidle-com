package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertNull;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.GroupChat;
import com.sidle.protocol.core.GroupId;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RangeWatch;
import com.sidle.protocol.core.RoomRecord;
import com.sidle.protocol.core.RoomRoster;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The roster has two layers and the tests keep them apart: who is in the room is a decision that stands,
 * and who can be heard is an observation that expires. A member out of range is still a member, so the
 * list never quietly loses somebody; a member never heard at all still appears, with a hash where a name
 * would be.
 */
public final class RoomRosterTests {

    private static final long NOW = 1_700_000_000_000L;

    private RoomRosterTests() {
    }

    public static void register() {
        test("Only joined members are in the roster", () -> onlyJoinedMembersAreInTheRoster());
        test("A member heard now is in range and comes first", () -> aMemberHeardNowIsInRangeAndComesFirst());
        test("A member silent past the window is out of range and still listed",
                () -> aMemberSilentPastTheWindowIsOutOfRangeAndStillListed());
        test("This phone is always in range and never carries a name",
                () -> thisPhoneIsAlwaysInRangeAndNeverCarriesAName());
        test("A member never heard is listed with no name", () -> aMemberNeverHeardIsListedWithNoName());
        test("An unverified name is not shown", () -> anUnverifiedNameIsNotShown());
        test("A hidden member is still a member", () -> aHiddenMemberIsStillAMember());
        test("The counts separate everybody from everybody who is reachable",
                () -> theCountsSeparateEverybodyFromEverybodyWhoIsReachable());
        test("One member can be looked up by hash", () -> oneMemberCanBeLookedUpByHash());
        test("A room with only this phone has one member and no reach", () -> aRoomWithOnlyThisPhoneHasOneMember());
        test("With nothing heard at all only this phone is in range",
                () -> withNothingHeardAtAllOnlyThisPhoneIsInRange());
        test("In range beats out of range, then named beats unnamed",
                () -> inRangeBeatsOutOfRangeThenNamedBeatsUnnamed());
    }

    private static void onlyJoinedMembersAreInTheRoster() {
        Identity founder = who("founder");
        Identity joined = who("joined");
        Identity invited = who("invited");
        Identity gone = who("gone");
        GroupChat chat = GroupChat.createPrivate(roomId(), "Trail crew", founder)
                .withInvite(joined).withJoin(joined)
                .withInvite(invited)
                .withInvite(gone).withJoin(gone).withLeave(gone);
        RoomRecord room = record(chat);
        RoomRoster roster = RoomRoster.of(room, snapshot(joined, NOW - 1_000L, "Jo", true),
                Collections.<String>emptySet(), founder.identityHash());
        assertEquals(2, roster.joinedCount());
        assertTrue(roster.entryFor(joined.identityHash()) != null);
        assertTrue(roster.entryFor(founder.identityHash()) != null);
        assertNull(roster.entryFor(invited.identityHash()));
        assertNull(roster.entryFor(gone.identityHash()));
    }

    private static void aMemberHeardNowIsInRangeAndComesFirst() {
        Identity founder = who("founder");
        Identity other = who("other");
        RoomRecord room = room(founder, other);
        RoomRoster roster = RoomRoster.of(room, snapshot(other, NOW - 5_000L, "Ruth", true),
                Collections.<String>emptySet(), founder.identityHash());
        RoomRoster.Entry first = roster.entries().get(0);
        assertTrue(first.self());
        assertTrue(first.inRange());
        RoomRoster.Entry second = roster.entries().get(1);
        assertEquals(other.identityHash(), second.identityHash());
        assertTrue(second.inRange());
        assertEquals(NOW - 5_000L, second.lastHeardMillis());
    }

    private static void aMemberSilentPastTheWindowIsOutOfRangeAndStillListed() {
        Identity founder = who("founder");
        Identity quiet = who("quiet");
        RoomRecord room = room(founder, quiet);
        RoomRoster roster = RoomRoster.of(room,
                snapshot(quiet, NOW - NearbyView.STALE_MILLIS, "", true),
                Collections.<String>emptySet(), founder.identityHash());
        RoomRoster.Entry entry = roster.entryFor(quiet.identityHash());
        assertFalse(entry.inRange());
        assertEquals(2, roster.joinedCount());
        assertEquals(1, roster.inRangeCount());
    }

    private static void thisPhoneIsAlwaysInRangeAndNeverCarriesAName() {
        Identity founder = who("founder");
        RoomRecord room = room(founder);
        RoomRoster roster = RoomRoster.of(room, Collections.<NearbyView.Entry>emptyList(),
                Collections.<String>emptySet(), founder.identityHash());
        RoomRoster.Entry self = roster.entryFor(founder.identityHash());
        assertTrue(self.self());
        assertTrue(self.inRange());
        assertFalse(self.hasName());
    }

    private static void aMemberNeverHeardIsListedWithNoName() {
        Identity founder = who("founder");
        Identity stranger = who("stranger");
        RoomRecord room = room(founder, stranger);
        RoomRoster roster = RoomRoster.of(room, Collections.<NearbyView.Entry>emptyList(),
                Collections.<String>emptySet(), founder.identityHash());
        RoomRoster.Entry entry = roster.entryFor(stranger.identityHash());
        assertFalse(entry.inRange());
        assertFalse(entry.hasName());
        assertEquals(0L, entry.lastHeardMillis());
    }

    private static void anUnverifiedNameIsNotShown() {
        Identity founder = who("founder");
        Identity claimant = who("claimant");
        RoomRecord room = room(founder, claimant);
        RoomRoster roster = RoomRoster.of(room, snapshot(claimant, NOW - 1_000L, "Ruth", false),
                Collections.<String>emptySet(), founder.identityHash());
        RoomRoster.Entry entry = roster.entryFor(claimant.identityHash());
        assertFalse(entry.hasName());
        assertFalse(entry.verified());
    }

    private static void aHiddenMemberIsStillAMember() {
        Identity founder = who("founder");
        Identity hidden = who("hidden");
        RoomRecord room = room(founder, hidden);
        Set<String> hid = new HashSet<String>();
        hid.add(hidden.identityHash());
        RoomRoster roster = RoomRoster.of(room, snapshot(hidden, NOW - 1_000L, "", true), hid,
                founder.identityHash());
        RoomRoster.Entry entry = roster.entryFor(hidden.identityHash());
        assertTrue(entry.hidden());
        assertEquals(2, roster.joinedCount());
        assertTrue(entry.inRange());
    }

    private static void theCountsSeparateEverybodyFromEverybodyWhoIsReachable() {
        Identity founder = who("founder");
        Identity near = who("near");
        Identity far = who("far");
        RoomRecord room = room(founder, near, far);
        RoomRoster roster = RoomRoster.of(room, snapshot(near, NOW - 1_000L, "", true),
                Collections.<String>emptySet(), founder.identityHash());
        assertEquals(3, roster.joinedCount());
        assertEquals(2, roster.inRangeCount());
        assertEquals(1, roster.othersInRangeCount());
        assertEquals("2 of 3 in range", roster.toString());
    }

    private static void oneMemberCanBeLookedUpByHash() {
        Identity founder = who("founder");
        Identity member = who("member");
        RoomRecord room = room(founder, member);
        RoomRoster roster = RoomRoster.of(room, snapshot(member, NOW - 1_000L, "Ruth", true),
                Collections.<String>emptySet(), founder.identityHash());
        assertEquals("Ruth", roster.entryFor(member.identityHash()).name());
        assertTrue(roster.entryFor(member.identityHash()).verified());
        assertNull(roster.entryFor(who("nobody").identityHash()));
    }

    private static void aRoomWithOnlyThisPhoneHasOneMember() {
        Identity founder = who("founder");
        RoomRecord room = record(GroupChat.createPrivate(roomId(), "Empty", founder));
        RoomRoster roster = RoomRoster.of(room, Collections.<NearbyView.Entry>emptyList(),
                Collections.<String>emptySet(), founder.identityHash());
        assertEquals(1, roster.joinedCount());
        assertEquals(1, roster.inRangeCount());
        assertEquals(0, roster.othersInRangeCount());
        assertEquals(1, roster.entries().size());
        assertTrue(roster.entries().get(0).self());
    }

    private static void withNothingHeardAtAllOnlyThisPhoneIsInRange() {
        Identity founder = who("founder");
        Identity member = who("member");
        RoomRecord room = room(founder, member);
        RoomRoster roster = RoomRoster.of(room, null, null, founder.identityHash());
        assertEquals(2, roster.joinedCount());
        assertEquals(1, roster.inRangeCount());
        assertEquals(0, roster.othersInRangeCount());
    }

    private static void inRangeBeatsOutOfRangeThenNamedBeatsUnnamed() {
        Identity founder = who("founder");
        Identity namedFar = who("named-far");
        Identity unnamedNear = who("unnamed-near");
        Identity namedNear = who("named-near");
        RoomRecord room = room(founder, namedFar, unnamedNear, namedNear);
        List<NearbyView.Entry> nearby = new ArrayList<NearbyView.Entry>();
        nearby.addAll(snapshot(namedNear, NOW - 2_000L, "Ruth", true));
        nearby.addAll(snapshot(unnamedNear, NOW - 1_000L, "", true));
        nearby.addAll(snapshot(namedFar, NOW - NearbyView.STALE_MILLIS - 1L, "Ada", true));
        RoomRoster roster = RoomRoster.of(room, nearby, Collections.<String>emptySet(),
                founder.identityHash());
        assertEquals(founder.identityHash(), roster.entries().get(0).identityHash());
        assertEquals(namedNear.identityHash(), roster.entries().get(1).identityHash());
        assertEquals(unnamedNear.identityHash(), roster.entries().get(2).identityHash());
        assertEquals(namedFar.identityHash(), roster.entries().get(3).identityHash());
    }

    /** A private room founded by {@code founder} with {@code others} joined. */
    private static RoomRecord room(Identity founder, Identity... others) {
        GroupChat chat = GroupChat.createPrivate(roomId(), "Trail crew", founder);
        for (Identity other : others) {
            if (other.identityHash().equals(founder.identityHash())) {
                continue;
            }
            chat = chat.withInvite(other).withJoin(other);
        }
        return record(chat);
    }

    private static RoomRecord record(GroupChat chat) {
        return new RoomRecord(chat, NOW - 60_000L, NOW - 60_000L, "");
    }

    private static GroupId roomId() {
        return GroupId.fromSeed("roster-seed");
    }

    private static List<NearbyView.Entry> snapshot(Identity identity, long heardAt, String name,
            boolean verified) {
        PeerProfile profile = new PeerProfile(identity.identityHash(), null,
                Collections.<String>emptySet(), heardAt, heardAt, BucketedDistance.NEAR.bucketIndex(),
                true, verified ? name : "", "", verified ? heardAt : 0L);
        List<PeerProfile> profiles = new ArrayList<PeerProfile>();
        profiles.add(profile);
        return NearbyView.snapshot(profiles, RangeWatch.empty(), Collections.<String>emptySet(), NOW);
    }

    private static Identity who(String seed) {
        return Identity.of(seed, "roster-peer");
    }
}
