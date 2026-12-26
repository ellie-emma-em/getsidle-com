package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.MessageRecord;
import com.sidle.protocol.core.UiText;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;

/**
 * The sentences around the facts, tested like facts.
 *
 * <p>Every one of these strings is read by somebody deciding whether to trust a stranger, so the checks are
 * not about prettiness: a count of one must not say "interests", a missing battery reading must not say
 * "0%", a tally must not claim more confirmations than there were recipients, and the sentence a screen
 * reader says must carry the same facts as the pixels -- including the word "relayed", which is the
 * difference between having heard a phone and having heard about it.
 */
public final class UiTextTests {

    private UiTextTests() {
    }

    public static void register() {
        pluralAgreesWithItsCount();
        pluralTreatsZeroAndNegativeAsMany();
        pluralFallsBackToTheSingularFormWhenNoPluralIsGiven();
        pluralRejectsAMissingSingular();
        interestsSpellsZeroInWords();
        interestsSaysOneInterestNotOneInterests();
        interestsCountsHigherNumbers();

        metaLeadsWithHowThePhoneWasHeard();
        metaSaysRelayedOnlyWhenTheLastWordWasSomebodyElsesCopy();
        metaIsSilentWhenNeitherDirectNorRelayed();
        metaSkipsEmptyLabelsInsteadOfPrintingGaps();
        metaKeepsNoInterestsInTheLine();
        metaKeepsTheOrderDistanceThenFreshness();

        sharedIsEmptyWhenNothingIsShared();
        sharedNamesTheFirstThree();
        sharedCountsTheRest();
        sharedSkipsBlankEntries();
        sharedHandlesANullOrEmptyCollection();
        sharedAcceptsASetWithoutReorderingIt();

        batterySaysSoWhenTheReadingIsMissing();
        batteryRoundsToWholePercent();
        batteryClampsImpossibleReadings();
        batteryAddsTheRemainingTimeWhenItIsKnown();
        batteryIgnoresANegativeTimeToEmpty();
        batteryPrintsZeroMinutesRatherThanDroppingTheBracket();

        deliveryWordCoversQueuedDeliveredAndSent();
        confirmedAndUnconfirmedKeepTheirTally();
        confirmedAndUnconfirmedDoNotPrintADanglingSpace();
        receiptsSummaryAgreesWithOnePhoneOrMany();
        receiptsSummaryNeverClaimsMoreThanItExpected();
        receiptsSummaryNeverClaimsFewerThanNone();
        receiptsSummarySaysSoWhenThereAreNoRecipients();

        rowDescriptionReadsTitleThenMetaThenShared();
        rowDescriptionReplacesMiddotsWithCommas();
        rowDescriptionSaysSelectedOnlyWhenSelected();
        rowDescriptionSkipsEmptyPartsAndKeepsOneFullStop();
        rowDescriptionHandlesEverythingMissing();
        rowDescriptionNeverDoublesAFullStop();
    }

    private static void pluralAgreesWithItsCount() {
        test("ui text: plural agrees with its count", () -> {
            assertEquals("1 peer", UiText.plural(1, "peer", "peers"));
            assertEquals("0 peers", UiText.plural(0, "peer", "peers"));
            assertEquals("2 peers", UiText.plural(2, "peer", "peers"));
            assertEquals("1 message", UiText.plural(1L, "message", "messages"));
            assertEquals("11 messages", UiText.plural(11L, "message", "messages"));
        });
    }

    private static void pluralTreatsZeroAndNegativeAsMany() {
        test("ui text: a negative count reads as none, not as minus one phone", () -> {
            assertEquals("0 phones", UiText.plural(-3, "phone", "phones"));
            assertEquals("0 phones", UiText.plural(-1, "phone", "phones"));
        });
    }

    private static void pluralFallsBackToTheSingularFormWhenNoPluralIsGiven() {
        test("ui text: a missing plural form falls back instead of printing null", () -> {
            assertEquals("2 person", UiText.plural(2, "person", null));
            assertEquals("1 person", UiText.plural(1, "person", null));
        });
    }

    private static void pluralRejectsAMissingSingular() {
        test("ui text: plural refuses a missing singular instead of printing null", () -> {
            boolean threw = false;
            try {
                UiText.plural(1, null, "peers");
            } catch (NullPointerException expected) {
                threw = true;
            }
            assertTrue(threw, "a missing singular is a programming mistake, not a display case");
        });
    }

    private static void interestsSpellsZeroInWords() {
        test("ui text: no interests is three words, not the number zero", () -> {
            assertEquals("no interests", UiText.interests(0));
            assertEquals("no interests", UiText.interests(-2));
        });
    }

    private static void interestsSaysOneInterestNotOneInterests() {
        test("ui text: one interest, not one interests", () -> {
            assertEquals("1 interest", UiText.interests(1));
        });
    }

    private static void interestsCountsHigherNumbers() {
        test("ui text: the interest count keeps counting", () -> {
            assertEquals("2 interests", UiText.interests(2));
            assertEquals("7 interests", UiText.interests(7));
        });
    }

    private static void metaLeadsWithHowThePhoneWasHeard() {
        test("ui text: a direct sighting says direct", () -> {
            assertEquals("direct \u00b7 near \u00b7 12 s ago \u00b7 3 interests",
                    UiText.meta(true, false, "near", "12 s ago", 3));
        });
    }

    private static void metaSaysRelayedOnlyWhenTheLastWordWasSomebodyElsesCopy() {
        test("ui text: a cell carried by somebody else says relayed only", () -> {
            assertEquals("relayed only \u00b7 far \u00b7 2 min ago \u00b7 1 interest",
                    UiText.meta(false, true, "far", "2 min ago", 1));
        });
    }

    private static void metaIsSilentWhenNeitherDirectNorRelayed() {
        test("ui text: with no sighting word the line starts at the distance", () -> {
            assertEquals("near \u00b7 30 s ago \u00b7 no interests",
                    UiText.meta(false, false, "near", "30 s ago", 0));
        });
    }

    private static void metaSkipsEmptyLabelsInsteadOfPrintingGaps() {
        test("ui text: empty labels leave no dangling separators", () -> {
            assertEquals("direct \u00b7 2 interests", UiText.meta(true, false, "", "", 2));
            assertEquals("3 interests", UiText.meta(false, false, null, null, 3));
        });
    }

    private static void metaKeepsNoInterestsInTheLine() {
        test("ui text: a phone that has told us nothing still has a line", () -> {
            assertEquals("direct \u00b7 near \u00b7 just now \u00b7 no interests",
                    UiText.meta(true, false, "near", "just now", 0));
        });
    }

    private static void metaKeepsTheOrderDistanceThenFreshness() {
        test("ui text: distance before freshness, always", () -> {
            String line = UiText.meta(false, true, "far", "4 min ago", 0);
            int distance = line.indexOf("far");
            int freshness = line.indexOf("4 min ago");
            assertTrue(distance >= 0 && freshness > distance,
                    "a reader compares distance first, so it comes first");
        });
    }

    private static void sharedIsEmptyWhenNothingIsShared() {
        test("ui text: nothing shared prints nothing", () -> {
            assertEquals("", UiText.shared(Collections.<String>emptyList()));
            assertEquals("", UiText.shared(Arrays.asList("", null)));
        });
    }

    private static void sharedNamesTheFirstThree() {
        test("ui text: three shared interests are all named", () -> {
            assertEquals("shared: tea, running, jazz",
                    UiText.shared(Arrays.asList("tea", "running", "jazz")));
        });
    }

    private static void sharedCountsTheRest() {
        test("ui text: a long match list is capped and counted", () -> {
            assertEquals("shared: a, b, c +2 more",
                    UiText.shared(Arrays.asList("a", "b", "c", "d", "e")));
        });
    }

    private static void sharedSkipsBlankEntries() {
        test("ui text: blank interests do not become empty commas", () -> {
            assertEquals("shared: tea, jazz",
                    UiText.shared(Arrays.asList("tea", "", "jazz", null)));
        });
    }

    private static void sharedHandlesANullOrEmptyCollection() {
        test("ui text: a null interest list is not a crash on a render path", () -> {
            assertEquals("", UiText.shared(null));
        });
    }

    private static void sharedAcceptsASetWithoutReorderingIt() {
        test("ui text: the set the profile holds keeps its own order", () -> {
            LinkedHashSet<String> likes = new LinkedHashSet<String>(
                    Arrays.asList("zebra", "apple"));
            assertEquals("shared: zebra, apple", UiText.shared(likes));
        });
    }

    private static void batterySaysSoWhenTheReadingIsMissing() {
        test("ui text: a missing battery reading says unknown", () -> {
            assertEquals("unknown", UiText.battery(null, null));
        });
    }

    private static void batteryRoundsToWholePercent() {
        test("ui text: the battery percent is rounded, not truncated", () -> {
            assertEquals("62%", UiText.battery(Double.valueOf(0.615d), null));
            assertEquals("100%", UiText.battery(Double.valueOf(1.0d), null));
            assertEquals("0%", UiText.battery(Double.valueOf(0.0d), null));
        });
    }

    private static void batteryClampsImpossibleReadings() {
        test("ui text: a level outside zero to one is clamped, not printed as 170%", () -> {
            assertEquals("100%", UiText.battery(Double.valueOf(1.7d), null));
            assertEquals("0%", UiText.battery(Double.valueOf(-0.4d), null));
        });
    }

    private static void batteryAddsTheRemainingTimeWhenItIsKnown() {
        test("ui text: hours and minutes follow the percent", () -> {
            assertEquals("62% (3h 40m)", UiText.battery(Double.valueOf(0.62d), Integer.valueOf(220)));
        });
    }

    private static void batteryIgnoresANegativeTimeToEmpty() {
        test("ui text: a negative time to empty is not printed as minus one hours", () -> {
            assertEquals("50%", UiText.battery(Double.valueOf(0.5d), Integer.valueOf(-1)));
        });
    }

    private static void batteryPrintsZeroMinutesRatherThanDroppingTheBracket() {
        test("ui text: under an hour still shows the minutes", () -> {
            assertEquals("20% (0h 5m)", UiText.battery(Double.valueOf(0.2d), Integer.valueOf(5)));
        });
    }

    private static void deliveryWordCoversQueuedDeliveredAndSent() {
        test("ui text: a message says queued, delivered or sent", () -> {
            assertEquals("queued", UiText.deliveryWord(MessageRecord.STATE_QUEUED));
            assertEquals("delivered", UiText.deliveryWord(MessageRecord.STATE_DELIVERED));
            assertEquals("sent", UiText.deliveryWord("SOMETHING_ELSE"));
            assertEquals("sent", UiText.deliveryWord(null));
        });
    }

    private static void confirmedAndUnconfirmedKeepTheirTally() {
        test("ui text: the tally follows the word it belongs to", () -> {
            assertEquals("delivered 2 of 5", UiText.confirmed("2 of 5"));
            assertEquals("sent 0 of 5", UiText.unconfirmed("0 of 5"));
        });
    }

    private static void confirmedAndUnconfirmedDoNotPrintADanglingSpace() {
        test("ui text: no tally means no trailing space", () -> {
            assertEquals("delivered", UiText.confirmed(""));
            assertEquals("sent", UiText.unconfirmed(null));
        });
    }

    private static void receiptsSummaryAgreesWithOnePhoneOrMany() {
        test("ui text: one recipient gets a singular verb", () -> {
            assertEquals("1 of 1 phone has confirmed this message.",
                    UiText.receiptsSummary(1, 1));
            assertEquals("0 of 1 phone has confirmed this message.",
                    UiText.receiptsSummary(0, 1));
            assertEquals("2 of 3 phones have confirmed this message.",
                    UiText.receiptsSummary(2, 3));
        });
    }

    private static void receiptsSummaryNeverClaimsMoreThanItExpected() {
        test("ui text: four confirmations out of three recipients is still three", () -> {
            assertEquals("3 of 3 phones have confirmed this message.",
                    UiText.receiptsSummary(4, 3));
        });
    }

    private static void receiptsSummaryNeverClaimsFewerThanNone() {
        test("ui text: a negative count reads as none", () -> {
            assertEquals("0 of 4 phones have confirmed this message.",
                    UiText.receiptsSummary(-1, 4));
        });
    }

    private static void receiptsSummarySaysSoWhenThereAreNoRecipients() {
        test("ui text: a message with no recipients says so instead of dividing by zero", () -> {
            assertEquals("This message has no recipients on this phone yet.",
                    UiText.receiptsSummary(0, 0));
        });
    }

    private static void rowDescriptionReadsTitleThenMetaThenShared() {
        test("ui text: a screen reader hears the name, the facts, then the shared interests", () -> {
            assertEquals("Ruth. direct, near, 12 s ago, 3 interests. shared: tea, running.",
                    UiText.rowDescription("Ruth",
                            "direct \u00b7 near \u00b7 12 s ago \u00b7 3 interests",
                            "shared: tea, running", false));
        });
    }

    private static void rowDescriptionReplacesMiddotsWithCommas() {
        test("ui text: the middot separators become commas before a screen reader says them", () -> {
            String said = UiText.rowDescription("peer 3f9a1c02",
                    "relayed only \u00b7 far \u00b7 2 min ago \u00b7 no interests", "", false);
            assertEquals("peer 3f9a1c02. relayed only, far, 2 min ago, no interests.", said);
            assertTrue(said.indexOf('\u00b7') < 0, "no middots survive into the spoken row");
        });
    }

    private static void rowDescriptionSaysSelectedOnlyWhenSelected() {
        test("ui text: selection is stated, never implied", () -> {
            assertEquals("Ruth. Selected.", UiText.rowDescription("Ruth", "", "", true));
            assertEquals("Ruth.", UiText.rowDescription("Ruth", "", "", false));
        });
    }

    private static void rowDescriptionSkipsEmptyPartsAndKeepsOneFullStop() {
        test("ui text: an empty meta or shared line leaves no empty sentence behind", () -> {
            assertEquals("Ruth.",
                    UiText.rowDescription("Ruth", "   ", null, false));
            assertEquals("Ruth. shared: tea.",
                    UiText.rowDescription("Ruth", "", "shared: tea", false));
        });
    }

    private static void rowDescriptionHandlesEverythingMissing() {
        test("ui text: a row with nothing to say says nothing, without a bare full stop", () -> {
            assertEquals("", UiText.rowDescription(null, null, null, false));
        });
    }

    private static void rowDescriptionNeverDoublesAFullStop() {
        test("ui text: a sentence that already ends in a full stop is not punctuated twice", () -> {
            assertEquals("Ruth. Wait \u2014 ask first.",
                    UiText.rowDescription("Ruth", "Wait \u2014 ask first.", "", false));
        });
    }
}
