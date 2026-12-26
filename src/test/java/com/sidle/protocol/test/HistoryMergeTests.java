package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertSame;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.HistoryMerge;
import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.PeerProfile;
import com.sidle.protocol.core.RoomKey;
import com.sidle.protocol.core.RoomKeyRing;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Restoring a backup is the one operation that can quietly destroy history, so it is policy, and this is the
 * policy written down as tests.
 *
 * <p>Each rule below corresponds to a way a naive union loses something: a receipt un-delivered by an older
 * file, two lines shuffling because they share a millisecond, a room key replaced by a corrupt copy from
 * another phone, a profile dropped while its conversation is still on screen and with it the key needed to
 * reply. None of these are visible in a screenshot, which is exactly why they are tested here rather than
 * checked by eye.
 */
public final class HistoryMergeTests {

    private HistoryMergeTests() {
    }

    public static void register() {
        aMergeKeepsWhatIsStoredAndAddsWhatIsNew();
        aBackupCannotUnDeliverALineThisPhoneSawDelivered();
        aBackupThatKnowsDeliveryUpgradesAQueuedLineButKeepsThisPhonesCopies();
        theTranscriptIsOrderedByInstantAndThenById();
        theCapDropsTheOldestLines();
        mergingTheSameFileTwiceChangesNothing();
        aGenerationIsOnlyEverAddedToTheRing();
        anExistingGenerationIsNeverReplacedByAFile();
        addedKeysCountsOnlyWhatWasActuallyAdded();
        forgettingProfilesStartsWithThoseWithoutAConversation();
        whenThatIsNotEnoughTheConversationsLoseTheirKeysToo();
        aNegativeCapIsRefused();
    }

    private static void aMergeKeepsWhatIsStoredAndAddsWhatIsNew() {
        test("a merge keeps every stored line and adds the new ones", new Harness.CheckedRunnable() {
            public void run() {
                List<MessageRecord> merged = HistoryMerge.merge(
                        Collections.singletonList(line("a", 1L)),
                        Arrays.asList(line("b", 2L), line("c", 3L)));
                assertEquals(Integer.valueOf(3), Integer.valueOf(merged.size()));
                assertEquals("a", merged.get(0).id());
                assertEquals("c", merged.get(2).id());
            }
        });
    }

    private static void aBackupCannotUnDeliverALineThisPhoneSawDelivered() {
        test("a backup cannot un-deliver a line this phone saw delivered", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord delivered = new MessageRecord("a", "peer", MessageRecord.DIRECTION_OUT, "hi",
                        1L, MessageRecord.STATE_DELIVERED);
                List<MessageRecord> merged = HistoryMerge.merge(
                        Collections.singletonList(delivered),
                        Collections.singletonList(new MessageRecord("a", "peer",
                                MessageRecord.DIRECTION_OUT, "hi", 1L, MessageRecord.STATE_QUEUED)));
                assertEquals(MessageRecord.STATE_DELIVERED, merged.get(0).state(),
                        "the phone's own observation is the stronger evidence");
            }
        });
    }

    private static void aBackupThatKnowsDeliveryUpgradesAQueuedLineButKeepsThisPhonesCopies() {
        test("a backup that knows a line was delivered upgrades it, without importing its receipts", new Harness.CheckedRunnable() {
            public void run() {
                MessageRecord queued = new MessageRecord("a", "", MessageRecord.DIRECTION_OUT, "hi", 1L,
                        MessageRecord.STATE_QUEUED, "room", Arrays.asList("alpha", "beta"),
                        Collections.singletonList(new MessageRecord.Part("wire-a", "alpha", 0L)));
                MessageRecord fromFile = new MessageRecord("a", "", MessageRecord.DIRECTION_OUT, "hi", 1L,
                        MessageRecord.STATE_DELIVERED, "room", Arrays.asList("alpha", "beta"),
                        Collections.singletonList(new MessageRecord.Part("their-wire", "alpha", 5L)));
                List<MessageRecord> merged = HistoryMerge.merge(Collections.singletonList(queued),
                        Collections.singletonList(fromFile));
                assertEquals(MessageRecord.STATE_DELIVERED, merged.get(0).state());
                assertEquals(Integer.valueOf(1), Integer.valueOf(merged.get(0).parts().size()),
                        "the copies are this phone's envelopes, not the other phone's");
                assertEquals("wire-a", merged.get(0).parts().get(0).wireId());
                assertFalse(merged.get(0).complete(), "the receipt in the file was not adopted as evidence");
            }
        });
    }

    private static void theTranscriptIsOrderedByInstantAndThenById() {
        test("the transcript is ordered by instant, and two lines in one millisecond by id", new Harness.CheckedRunnable() {
            public void run() {
                List<MessageRecord> ordered = HistoryMerge.ordered(Arrays.asList(
                        line("c", 5L), line("b", 5L), line("a", 2L), line("d", 9L)));
                assertEquals(Arrays.asList("a", "b", "c", "d"), ids(ordered));
            }
        });
    }

    private static void theCapDropsTheOldestLines() {
        test("the cap drops the oldest lines and keeps the newest", new Harness.CheckedRunnable() {
            public void run() {
                List<MessageRecord> all = new ArrayList<MessageRecord>();
                for (int i = 0; i < 10; i++) {
                    all.add(line("line-" + i, 100L + i));
                }
                List<MessageRecord> kept = HistoryMerge.trimmed(all, 3);
                assertEquals(3, kept.size());
                assertEquals("line-7", kept.get(0).id());
                assertEquals("line-9", kept.get(2).id());
                assertSame(all, HistoryMerge.trimmed(all, 10), "a transcript under the cap is not copied");
            }
        });
    }

    private static void mergingTheSameFileTwiceChangesNothing() {
        test("merging the same file twice changes nothing the second time", new Harness.CheckedRunnable() {
            public void run() {
                List<MessageRecord> existing = Arrays.asList(line("a", 1L), line("b", 2L));
                List<MessageRecord> file = Arrays.asList(line("b", 2L), line("c", 3L));
                List<MessageRecord> once = HistoryMerge.merge(existing, file);
                List<MessageRecord> twice = HistoryMerge.merge(once, file);
                assertEquals(ids(once), ids(twice));
                assertEquals(Integer.valueOf(3), Integer.valueOf(twice.size()));
            }
        });
    }

    private static void aGenerationIsOnlyEverAddedToTheRing() {
        test("a generation held by the file is added to the ring", new Harness.CheckedRunnable() {
            public void run() {
                RoomKeyRing mine = RoomKeyRing.founding(material("k0"));
                RoomKeyRing merged = HistoryMerge.mergeKeys(mine,
                        Collections.singletonList(RoomKey.fromMaterial(material("k1"), 1)));
                assertEquals(Integer.valueOf(2), Integer.valueOf(merged.size()));
                assertTrue(merged.canOpen(0) && merged.canOpen(1), "both generations are readable");
                assertEquals(Integer.valueOf(1), Integer.valueOf(merged.currentEpoch()));
            }
        });
    }

    private static void anExistingGenerationIsNeverReplacedByAFile() {
        test("a generation this phone already holds is never replaced by a file", new Harness.CheckedRunnable() {
            public void run() {
                RoomKey mine = foundingKey(material("k0"));
                RoomKeyRing ring = HistoryMerge.mergeKeys(RoomKeyRing.founding(material("k0")),
                        Collections.singletonList(RoomKey.fromMaterial(material("different"), 0)));
                assertEquals(mine.keyId(), ring.keyFor(0).keyId(),
                        "yesterday's messages still open with the key that opened them");
            }
        });
    }

    private static void addedKeysCountsOnlyWhatWasActuallyAdded() {
        test("addedKeys counts the generations that were new, not the ones offered", new Harness.CheckedRunnable() {
            public void run() {
                RoomKeyRing before = RoomKeyRing.founding(material("k0"));
                RoomKeyRing after = HistoryMerge.mergeKeys(before, Arrays.asList(
                        RoomKey.fromMaterial(material("k0-again"), 0),
                        RoomKey.fromMaterial(material("k1"), 1),
                        RoomKey.fromMaterial(material("k2"), 2)));
                assertEquals(Integer.valueOf(2), Integer.valueOf(HistoryMerge.addedKeys(before, after)));
                assertEquals(Integer.valueOf(0), Integer.valueOf(HistoryMerge.addedKeys(before, before)));
            }
        });
    }

    private static void forgettingProfilesStartsWithThoseWithoutAConversation() {
        test("forgetting profiles starts with those whose conversation is gone", new Harness.CheckedRunnable() {
            public void run() {
                Map<String, PeerProfile> profiles = profiles();
                Set<String> conversations = new HashSet<String>(Arrays.asList(peer(0), peer(1)));
                List<String> forgotten = HistoryMerge.profilesToForget(profiles, 2, conversations);
                assertEquals(Integer.valueOf(2), Integer.valueOf(forgotten.size()),
                        "both profiles without a conversation go before the cap is reached");
                assertEquals(peer(2), forgotten.get(0), "the oldest sighting goes first");
                assertEquals(peer(3), forgotten.get(1));
                assertFalse(forgotten.contains(peer(0)), "a conversation keeps its key while it can");
            }
        });
    }

    private static void whenThatIsNotEnoughTheConversationsLoseTheirKeysToo() {
        test("when that is not enough, conversations lose their keys as well, oldest first", new Harness.CheckedRunnable() {
            public void run() {
                Map<String, PeerProfile> profiles = profiles();
                Set<String> conversations = new HashSet<String>(Arrays.asList(peer(0), peer(1)));
                List<String> forgotten = HistoryMerge.profilesToForget(profiles, 1, conversations);
                assertEquals(Integer.valueOf(3), Integer.valueOf(forgotten.size()),
                        "three drops are enough to reach a cap of one");
                assertEquals(Arrays.asList(peer(2), peer(3), peer(0)), forgotten,
                        "the two without a conversation first, then the oldest conversation");
            }
        });
    }

    private static void aNegativeCapIsRefused() {
        test("a negative cap is refused rather than read as zero", new Harness.CheckedRunnable() {
            public void run() {
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        HistoryMerge.trimmed(Collections.<MessageRecord>emptyList(), -1);
                    }
                });
                assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
                    public void run() {
                        HistoryMerge.profilesToForget(profiles(), -1, new HashSet<String>());
                    }
                });
            }
        });
    }

    private static MessageRecord line(String id, long instant) {
        return new MessageRecord(id, "peer", MessageRecord.DIRECTION_IN, "text " + id, instant,
                MessageRecord.STATE_RECEIVED);
    }

    private static List<String> ids(List<MessageRecord> lines) {
        ArrayList<String> ids = new ArrayList<String>(lines.size());
        for (MessageRecord line : lines) {
            ids.add(line.id());
        }
        return ids;
    }

    /** The first generation, made the way the app makes it. */
    private static RoomKey foundingKey(byte[] material) {
        return RoomKeyRing.founding(material).current();
    }

    private static byte[] material(String label) {
        byte[] material = new byte[32];
        byte[] seed = label.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        for (int i = 0; i < material.length; i++) {
            material[i] = (byte) (seed[i % seed.length] * 3 + i);
        }
        return material;
    }

    private static Map<String, PeerProfile> profiles() {
        Map<String, PeerProfile> profiles = new LinkedHashMap<String, PeerProfile>();
        for (int i = 0; i < 4; i++) {
            profiles.put(peer(i), new PeerProfile(peer(i), new byte[] {1, 2, 3},
                    new LinkedHashSet<String>(), 1_000L, 1_000L + i, 0, false));
        }
        return profiles;
    }

    private static String peer(int index) {
        StringBuilder hash = new StringBuilder(64);
        while (hash.length() < 64) {
            hash.append(index);
        }
        return hash.toString();
    }
}
