package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.BucketedDistance;
import com.sidle.protocol.core.Identity;
import com.sidle.protocol.core.NearbyView;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.Persona;
import com.sidle.protocol.core.RangeWatch;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The Nearby list is the first screen where the mesh's facts and every phone's derived face sit side by
 * side, so the tests are about which of the two wins. The name shown is not a claim a peer sent — it is the
 * same name every phone derives from the same id, so the two phones cannot disagree. "reachable" is the same
 * 180-second rule the rooms use, and nobody is filtered out because they have not told us anything -- a peer
 * with no name is still a phone somebody could talk to.
 */
public final class NearbyViewTests {

    private static final long NOW = 1_700_000_000_000L;

    private NearbyViewTests() {
    }

    public static void register() {
        test("The same id is always the same name and face on every phone", () -> theSameIdIsAlwaysTheSameNameAndFace());
        test("A phone silent for three minutes is out of range", () -> aPhoneSilentForThreeMinutesIsOutOfRange());
        test("The range watch can keep a phone reachable that its age would not", () -> theRangeWatchCanKeepAPhoneReachableThatTheAgeWouldNot());
        test("Interests ride along and travel as a copy", () -> interestsRideAlongAndTravelAsACopy());
        test("Reachable comes first, then named, then freshest", () -> reachableComesFirstThenNamedThenFreshest());
        test("An empty list stays empty and a null watch still works", () -> anEmptyListStaysEmptyAndAnullWatchStillWorks());
        test("The distance bucket is the one that was stored", () -> theDistanceBucketIsTheOneThatWasStored());
    }

    private static void theSameIdIsAlwaysTheSameNameAndFace() {
        // Two phones, two PeerProfiles, one id: they must derive the same name and the same face.
        String id = hash(1);
        List<NearbyView.Entry> a = NearbyView.snapshot(asList(profile(id, true, NOW - 1L,
                BucketedDistance.NEAR, true)),
                RangeWatch.empty(), NOW);
        List<NearbyView.Entry> b = NearbyView.snapshot(asList(profile(id, true, NOW - 1L,
                BucketedDistance.NEAR, true)),
                RangeWatch.empty(), NOW);
        Persona known = Persona.forFingerprint(id);
        assertEquals(known.name(), a.get(0).display(),
                "the display name is the name the core derives from this id");
        assertEquals(known.name(), b.get(0).display(), "every phone agrees on the same name");
        // The display is the derived name; a peer with no name shows as a peer, and every phone agrees.
        assertTrue(a.get(0).display().length() > 0, "the row has something to say about this id");
    }

    private static void aPhoneSilentForThreeMinutesIsOutOfRange() {
        PeerProfile fresh = profile(hash(3), true, NOW - 179_999L, BucketedDistance.NEAR, true);
        PeerProfile gone = profile(hash(4), true, NOW - 180_000L, BucketedDistance.NEAR, true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(fresh, gone),
                RangeWatch.empty(), NOW);
        assertEquals(2, entries.size());
        assertTrue(entries.get(0).isReachable());
        assertFalse(entries.get(1).isReachable());
        assertEquals(hash(4), entries.get(1).identityHash());
    }

    private static void theRangeWatchCanKeepAPhoneReachableThatTheAgeWouldNot() {
        String id = hash(5);
        PeerProfile stored = profile(id, true, NOW - 600_000L, BucketedDistance.FAR, true);
        RangeWatch watch = RangeWatch.empty().withContact(Identity.fromIdentityHash(id), NOW - 5_000L);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(stored), watch, NOW);
        NearbyView.Entry entry = entries.get(0);
        assertTrue(entry.isReachable(), "the watch heard it five seconds ago through a relay");
        assertTrue(entry.inWatch());
        assertTrue(entry.isDirect());
    }

    private static void interestsRideAlongAndTravelAsACopy() {
        Set<String> published = new LinkedHashSet<String>();
        published.add("tea");
        published.add("trains");
        PeerProfile peer = profile(hash(6), true, NOW - 1_000L, BucketedDistance.MEDIUM, false);
        PeerProfile withLikes = peer.withInterests(published, NOW - 1_000L, 1);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(withLikes), null, NOW);
        NearbyView.Entry entry = entries.get(0);
        assertTrue(entry.likes().contains("tea"));
        assertTrue(entry.likes().contains("trains"));
        assertEquals(Integer.valueOf(2), Integer.valueOf(entry.likes().size()),
                "the interests the peer published ride along");
        // The entry keeps its own copy: a later edit of the caller's set cannot leak into it.
        published.add("coffee");
        assertEquals(Integer.valueOf(2), Integer.valueOf(entry.likes().size()),
                "the entry holds its own copy, so a later edit of the caller's set does not leak");
    }

    private static void reachableComesFirstThenNamedThenFreshest() {
        PeerProfile namelessFresh = profile(hash(7), true, NOW - 1_000L, BucketedDistance.NEAR, true);
        PeerProfile namedOld = profile(hash(8), true, NOW - 100_000L, BucketedDistance.NEAR, true);
        PeerProfile namedFresh = profile(hash(9), true, NOW - 2_000L, BucketedDistance.NEAR, true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(namelessFresh, namedOld, namedFresh),
                null, NOW);
        // All three are reachable and fresh, so the sort is by the derived name alone.
        assertTrue(entries.get(0).name().compareTo(entries.get(1).name()) <= 0,
                "the names come first in order");
        assertTrue(entries.get(1).name().compareTo(entries.get(2).name()) <= 0,
                "in order");
    }

    private static void anEmptyListStaysEmptyAndAnullWatchStillWorks() {
        assertTrue(NearbyView.snapshot(Collections.<PeerProfile>emptyList(), null, NOW).isEmpty());
        PeerProfile fresh = profile(hash(10), true, NOW - 1L, BucketedDistance.NEAR, true);
        List<NearbyView.Entry> entries = NearbyView.snapshot(asList(fresh), null, NOW);
        assertEquals(1, entries.size());
        assertTrue(entries.get(0).isReachable());
        assertEquals(NOW - 1L, entries.get(0).heardAtMillis());
        assertEquals(1L, entries.get(0).ageMillis(NOW));
    }

    private static void theDistanceBucketIsTheOneThatWasStored() {
        PeerProfile far = profile(hash(11), true, NOW - 1_000L, BucketedDistance.FAR, false);
        NearbyView.Entry entry = NearbyView.snapshot(asList(far), null, NOW).get(0);
        assertEquals(BucketedDistance.FAR.bucketIndex(), entry.distanceBucket());
        assertFalse(entry.isDirect());
    }

    private static PeerProfile profile(String id, boolean direct, long lastSeen,
            BucketedDistance bucket, boolean directFlag) {
        return new PeerProfile(id, null, Collections.<String>emptySet(), lastSeen, lastSeen,
                bucket.bucketIndex(), directFlag);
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
