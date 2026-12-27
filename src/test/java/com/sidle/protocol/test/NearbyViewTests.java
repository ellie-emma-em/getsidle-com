package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RangeWatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The Nearby list is the first screen where a stranger's claims and the mesh's facts sit side by side, so
 * the tests are about which of the two wins. A name shows only when it was signed; "reachable" is the same
 * 180-second rule the rooms use; and nobody is filtered out because they have not told us anything -- a
 * hash with no name is still a phone somebody could talk to.
 */
public final class NearbyViewTests {

    private static final long NOW = 1_700_000_000_000L;

    private NearbyViewTests() {
    }

    public static void register() {
        test("A verified name is shown and an unverified one is not", () -> aVerifiedNameIsShownAndAnUnverifiedOneIsNot());
        test("A phone silent for three minutes is out of range", () -> aPhoneSilentForThreeMinutesIsOutOfRange());
        test("The range watch can keep a phone reachable that its age would not", () -> theRangeWatchCanKeepAPhoneReachableThatTheAgeWouldNot());
        test("Likes and photo availability ride along", () -> likesAndPhotoAvailabilityRideAlong());
        test("Reachable comes first, then named, then freshest", () -> reachableComesFirstThenNamedThenFreshest());
        test("An empty list stays empty and a null watch still works", () -> anEmptyListStaysEmptyAndANullWatchStillWorks());
        test("The distance bucket is the one that was stored", () -> theDistanceBucketIsTheOneThatWasStored());
        test("A late or replayed sighting cannot move contact backwards", () -> aLateSightingCannotMoveContactBackwards());
    }

    private static void aLateSightingCannotMoveContactBackwards() {
        Identity peer = Identity.fromIdentityHash(hash(7));
        RangeWatch watch = RangeWatch.empty()
                .withContact(peer, NOW)
                .withContact(peer, NOW - 120_000L)
                .withContact(peer, NOW - 1L);
        assertEquals(0L, watch.presenceOf(peer, NOW).silentMillis());
        assertTrue(watch.isReachable(peer, NOW + 179_000L));
        // Only the newest sighting counts, so silence is measured from it.
        assertFalse(watch.isReachable(peer, NOW + 180_000L));
        assertEquals(1, watch.size());
    }

    private static void aVerifiedNameIsShownAndAnUnverifiedOneIsNot() {
        PeerProfile ruth = profile(hash(1), "Ruth", true, NOW - 1_000L, "", BucketedDistance.NEAR, true);
        PeerProfile claim = profile(hash(2), "Ruth", false, NOW - 1_000L, "", BucketedDistance.NEAR,
                false);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(ruth, claim),
                RangeWatch.empty(), Collections.<String>emptySet(), NOW);
        NearbyView.Entry named = entries.get(0);
        NearbyView.Entry anonymous = entries.get(1);
        assertEquals("Ruth", named.display());
        assertTrue(named.hasVerifiedName());
        assertEquals("peer " + hash(2).substring(0, 8), anonymous.display());
        assertFalse(anonymous.hasVerifiedName());
    }

    private static void aPhoneSilentForThreeMinutesIsOutOfRange() {
        PeerProfile fresh = profile(hash(3), "", true, NOW - 179_999L, "", BucketedDistance.NEAR, true);
        PeerProfile gone = profile(hash(4), "", true, NOW - 180_000L, "", BucketedDistance.NEAR, true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(fresh, gone),
                RangeWatch.empty(), null, NOW);
        assertEquals(2, entries.size());
        assertTrue(entries.get(0).isReachable());
        assertFalse(entries.get(1).isReachable());
        assertEquals(hash(4), entries.get(1).identityHash());
    }

    private static void theRangeWatchCanKeepAPhoneReachableThatTheAgeWouldNot() {
        String id = hash(5);
        PeerProfile stored = profile(id, "", true, NOW - 600_000L, "", BucketedDistance.FAR, true);
        RangeWatch watch = RangeWatch.empty().withContact(Identity.fromIdentityHash(id), NOW - 5_000L);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(stored), watch, null, NOW);
        NearbyView.Entry entry = entries.get(0);
        assertTrue(entry.isReachable(), "the watch heard it five seconds ago through a relay");
        assertTrue(entry.inWatch());
        assertTrue(entry.isDirect());
    }

    private static void likesAndPhotoAvailabilityRideAlong() {
        String digest = hash(9);
        PeerProfile peer = profile(hash(6), "Sam", true, NOW - 1_000L, digest, BucketedDistance.MEDIUM,
                false);
        Set<String> likes = new LinkedHashSet<String>();
        likes.add("tea");
        likes.add("trains");
        PeerProfile withLikes = peer.withInterests(likes, NOW - 1_000L, 1);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(withLikes), null,
                new HashSet<String>(Collections.singletonList(digest)), NOW);
        NearbyView.Entry entry = entries.get(0);
        assertTrue(entry.hasPhoto());
        assertTrue(entry.likes().contains("tea"));
        assertTrue(entry.likes().contains("trains"));
        assertEquals(2, entry.likes().size());
        List<NearbyView.Entry> withoutPhoto = NearbyView.snapshot(asList(withLikes), null,
                Collections.<String>emptySet(), NOW);
        assertFalse(withoutPhoto.get(0).hasPhoto());
    }

    private static void reachableComesFirstThenNamedThenFreshest() {
        PeerProfile namelessFresh = profile(hash(7), "", true, NOW - 1_000L, "", BucketedDistance.NEAR,
                true);
        PeerProfile namedOld = profile(hash(8), "Bea", true, NOW - 100_000L, "", BucketedDistance.NEAR,
                true);
        PeerProfile namedFresh = profile(hash(9), "Abe", true, NOW - 2_000L, "", BucketedDistance.NEAR,
                true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(namelessFresh, namedOld, namedFresh),
                null, null, NOW);
        assertEquals("Abe", entries.get(0).display());
        assertEquals("Bea", entries.get(1).display());
        assertEquals("peer " + hash(7).substring(0, 8), entries.get(2).display());
    }

    private static void anEmptyListStaysEmptyAndANullWatchStillWorks() {
        assertTrue(NearbyView.snapshot(Collections.<PeerProfile>emptyList(), null, null, NOW).isEmpty());
        PeerProfile fresh = profile(hash(10), "", true, NOW - 1L, "", BucketedDistance.NEAR, true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(fresh), null, null, NOW);
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).isReachable());
        assertEquals(NOW - 1L, entries.get(0).heardAtMillis());
        assertEquals(1L, entries.get(0).ageMillis(NOW));
    }

    private static void theDistanceBucketIsTheOneThatWasStored() {
        PeerProfile far = profile(hash(11), "", true, NOW - 1_000L, "", BucketedDistance.FAR, false);
        NearbyView.Entry entry = NearbyView.snapshot(asList(far), null, null, NOW).get(0);
        assertEquals(BucketedDistance.FAR.bucketIndex(), entry.distanceBucket());
        assertFalse(entry.isDirect());
    }

    private static PeerProfile profile(String id, String name, boolean verified, long lastSeen,
            String photoDigest, BucketedDistance bucket, boolean direct) {
        return new PeerProfile(id, null, Collections.<String>emptySet(), lastSeen, lastSeen,
                bucket.bucketIndex(), direct, verified ? name : "", photoDigest,
                verified ? lastSeen : 0L);
    }

    private static List<PeerProfile> asList(PeerProfile... profiles) {
        ArrayList<PeerProfile> list = new ArrayList<PeerProfile>();
        Collections.addAll(list, profiles);
        return list;
    }

    private static String hash(int value) {
        return String.format("%064x", Integer.valueOf(value));
    }
}
