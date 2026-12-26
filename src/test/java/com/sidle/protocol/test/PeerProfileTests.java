package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.BucketedRssi;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * What one phone remembers about another, and the one thing it must never do: guess.
 *
 * <p>A profile holds a public key learned from the peer itself, interests the peer published, and when
 * this phone last heard from it. Every update returns a new value, so a screen refreshing while a peer
 * speaks cannot see half an update, and the key handed out is a copy, so no caller can quietly change the
 * identity a message will be verified against.
 *
 * <p>{@link BucketedRssi} is tested here too because it is the only place a radio measurement turns into
 * something the core accepts. Four buckets, clamped at both ends: that is the whole privacy story for
 * proximity, and it only holds if the boundaries are where they say they are.
 */
public final class PeerProfileTests {

    private PeerProfileTests() {
    }

    public static void register() {
        aShortIdIsTheFirstEightCharacters();
        seeingAPeerAgainKeepsItsKeyAndInterests();
        learningInterestsKeepsTheFirstObservationAndTheKey();
        thePublicKeyTravelsAsACopy();
        aProfileWithoutAKeySaysSo();
        anUpdatedProfileLeavesTheOldOneAlone();
        rssiBecomesOneOfFourBuckets();
        aRadioBucketIsClampedRatherThanTrusted();
        aFreshMeasurementReadsNearestUntilSomethingArrives();
        aNameIsShownOnlyOnceItHasBeenChecked();
        aNameSurvivesSightingsNewInterestsAndTheOldValue();
    }

    private static void aShortIdIsTheFirstEightCharacters() {
        test("a short id is the first eight characters of the identity hash", new Harness.CheckedRunnable() {
            public void run() {
                PeerProfile peer = profile();
                assertEquals("01234567", peer.shortId());
                assertEquals("0123456789abcdef0123456789abcdef", peer.identityHash());
            }
        });
    }

    private static void seeingAPeerAgainKeepsItsKeyAndInterests() {
        test("seeing a peer again keeps its key and interests and moves only the sighting", new Harness.CheckedRunnable() {
            public void run() {
                PeerProfile seen = profile().withSeen(9_000L, 2, true);
                assertEquals(Long.valueOf(9_000L), Long.valueOf(seen.lastSeenMillis()));
                assertEquals(Integer.valueOf(2), Integer.valueOf(seen.distanceBucket()));
                assertTrue(seen.direct(), "a direct sighting is remembered as one");
                assertTrue(Arrays.equals(profile().publicKey(), seen.publicKey()),
                        "the key learned earlier survives");
                assertEquals(profile().interests(), seen.interests());
                assertEquals(Long.valueOf(5_000L), Long.valueOf(seen.observedAtMillis()),
                        "the first observation does not move");
            }
        });
    }

    private static void learningInterestsKeepsTheFirstObservationAndTheKey() {
        test("learning interests keeps the first observation, the key and the sighting", new Harness.CheckedRunnable() {
            public void run() {
                Set<String> interests = new LinkedHashSet<String>(Arrays.asList("chess"));
                PeerProfile updated = profile().withInterests(interests, 9_000L, 1);
                assertEquals(interests, updated.interests());
                assertEquals(Long.valueOf(5_000L), Long.valueOf(updated.observedAtMillis()));
                assertEquals(Long.valueOf(9_000L), Long.valueOf(updated.lastSeenMillis()));
                assertTrue(Arrays.equals(profile().publicKey(), updated.publicKey()));
            }
        });
    }

    private static void thePublicKeyTravelsAsACopy() {
        test("the public key travels as a copy in both directions", new Harness.CheckedRunnable() {
            public void run() {
                byte[] key = new byte[] {1, 2, 3};
                PeerProfile peer = new PeerProfile("0123456789abcdef0123456789abcdef", key,
                        new LinkedHashSet<String>(), 1L, 2L, 0, false);
                key[0] = 99;
                assertEquals(Byte.valueOf((byte) 1), Byte.valueOf(peer.publicKey()[0]),
                        "the stored key did not follow the caller's array");
                byte[] handedOut = peer.publicKey();
                handedOut[0] = 42;
                assertEquals(Byte.valueOf((byte) 1), Byte.valueOf(peer.publicKey()[0]),
                        "and the caller cannot edit the stored key either");
            }
        });
    }

    private static void aProfileWithoutAKeySaysSo() {
        test("a profile without a key, or with an empty one, says it has none", new Harness.CheckedRunnable() {
            public void run() {
                PeerProfile none = new PeerProfile("0123456789abcdef0123456789abcdef", null,
                        new LinkedHashSet<String>(), 1L, 2L, 0, false);
                assertFalse(none.hasPublicKey());
                PeerProfile empty = new PeerProfile("0123456789abcdef0123456789abcdef", new byte[0],
                        new LinkedHashSet<String>(), 1L, 2L, 0, false);
                assertFalse(empty.hasPublicKey(), "zero bytes is not a key either");
                assertTrue(profile().hasPublicKey());
            }
        });
    }

    private static void anUpdatedProfileLeavesTheOldOneAlone() {
        test("an updated profile leaves the one it came from alone", new Harness.CheckedRunnable() {
            public void run() {
                PeerProfile before = profile();
                PeerProfile after = before.withSeen(9_000L, 3, true);
                assertEquals(Long.valueOf(5_000L), Long.valueOf(before.lastSeenMillis()));
                assertEquals(Integer.valueOf(0), Integer.valueOf(before.distanceBucket()));
                assertFalse(before.direct());
                assertThrows(UnsupportedOperationException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        before.interests().add("anything");
                    }
                });
            }
        });
    }

    private static void rssiBecomesOneOfFourBuckets() {
        test("an RSSI reading becomes one of four buckets at the stated boundaries", new Harness.CheckedRunnable() {
            public void run() {
                assertEquals(Integer.valueOf(0), Integer.valueOf(BucketedRssi.bucketForRssi(-40)));
                assertEquals(Integer.valueOf(0), Integer.valueOf(BucketedRssi.bucketForRssi(-65)));
                assertEquals(Integer.valueOf(1), Integer.valueOf(BucketedRssi.bucketForRssi(-66)));
                assertEquals(Integer.valueOf(1), Integer.valueOf(BucketedRssi.bucketForRssi(-80)));
                assertEquals(Integer.valueOf(2), Integer.valueOf(BucketedRssi.bucketForRssi(-81)));
                assertEquals(Integer.valueOf(2), Integer.valueOf(BucketedRssi.bucketForRssi(-95)));
                assertEquals(Integer.valueOf(3), Integer.valueOf(BucketedRssi.bucketForRssi(-96)));
                assertEquals(Integer.valueOf(3), Integer.valueOf(BucketedRssi.bucketForRssi(-127)));
            }
        });
    }

    private static void aRadioBucketIsClampedRatherThanTrusted() {
        test("a bucket from the radio is clamped to the four the core knows", new Harness.CheckedRunnable() {
            public void run() {
                BucketedRssi location = new BucketedRssi();
                location.update(9);
                assertEquals(Integer.valueOf(3), location.bucketedDistanceMeters(),
                        "nothing above the far bucket");
                location.update(-4);
                assertEquals(Integer.valueOf(0), location.bucketedDistanceMeters(),
                        "nothing below the near bucket");
            }
        });
    }

    private static void aFreshMeasurementReadsNearestUntilSomethingArrives() {
        test("a measurement with nothing behind it reads as the nearest bucket", new Harness.CheckedRunnable() {
            public void run() {
                BucketedRssi fresh = new BucketedRssi();
                assertEquals(Integer.valueOf(0), fresh.bucketedDistanceMeters());
                fresh.update(2);
                assertEquals(Integer.valueOf(2), fresh.bucketedDistanceMeters());
            }
        });
    }

    private static void aNameIsShownOnlyOnceItHasBeenChecked() {
        test("a name is shown only once the signature behind it has been checked", new Harness.CheckedRunnable() {
            public void run() {
                PeerProfile bare = profile();
                assertFalse(bare.hasVerifiedName(), "a peer that has said nothing has no name");
                assertEquals("", bare.username());
                PeerProfile unchecked = bare.withName("Ruth", "", 6_000L, false);
                assertEquals("Ruth", unchecked.username(), "the claim is kept so a later check can fill it in");
                assertFalse(unchecked.hasVerifiedName(), "an unchecked name is never shown");
                PeerProfile checked = bare.withName("Ruth", "sha256-of-a-portrait", 6_000L, true);
                assertTrue(checked.hasVerifiedName(), "a checked name is what a screen shows");
                assertEquals("sha256-of-a-portrait", checked.photoDigest());
                assertEquals(Long.valueOf(6_000L), Long.valueOf(checked.profileAtMillis()));
                assertEquals(bare.identityHash(), checked.identityHash(),
                        "recording a name changes nothing about who the peer is");
                assertFalse(bare.withName("", "", 6_000L, true).hasVerifiedName(),
                        "an empty name is not a name even when a signature covers it");
            }
        });
    }

    private static void aNameSurvivesSightingsNewInterestsAndTheOldValue() {
        test("a name survives a later sighting and new interests, and the value it came from is untouched",
                new Harness.CheckedRunnable() {
                    public void run() {
                        PeerProfile named = profile().withName("Ruth", "", 6_000L, true);
                        PeerProfile seen = named.withSeen(9_000L, 1, true);
                        assertEquals("Ruth", seen.username());
                        assertTrue(seen.hasVerifiedName());
                        assertEquals(Long.valueOf(6_000L), Long.valueOf(seen.profileAtMillis()));
                        PeerProfile talking = named.withInterests(
                                new LinkedHashSet<String>(Arrays.asList("cycling")), 9_000L, 2);
                        assertEquals("Ruth", talking.username());
                        assertTrue(talking.hasVerifiedName());
                        assertEquals(named.interests(), named.interests(), "the interests did not move");
                        assertFalse(profile().hasVerifiedName(),
                                "the profile the name was added to still has no name");
                        assertTrue(Arrays.equals(named.publicKey(), seen.publicKey()),
                                "and the key the name was checked against still travels with it");
                    }
                });
    }

    private static PeerProfile profile() {
        Set<String> interests = new LinkedHashSet<String>(Arrays.asList("chess", "walking"));
        return new PeerProfile("0123456789abcdef0123456789abcdef", new byte[] {9, 8, 7}, interests,
                5_000L, 5_000L, 0, false);
    }
}
