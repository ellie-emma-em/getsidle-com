package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What a profile says about what a person is into.
 *
 * <p>The bug this pins: tapping somebody's profile showed their name, hash and what they're into,
 * but nothing about the thing the app asks everyone to type in — the interests typed on the home
 * screen were invisible on the one screen that could have used them. These tests hold the sheet's
 * lines to three promises: an empty list is explained rather than left blank, the order does not
 * depend on the order things arrived in, and an interest the two phones share is marked as shared.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class InterestCopyTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    private static Set<String> set(String... keys) {
        return new LinkedHashSet<String>(Arrays.asList(keys));
    }

    @Test
    public void headingIsTheSheetSectionTitle() {
        assertEquals("Interests", InterestCopy.heading(app()));
        assertFalse(InterestCopy.heading(app()).isEmpty());
    }

    @Test
    public void nothingHeardIsOneSentenceAndNotAnEmptyList() {
        List<String> lines = InterestCopy.lines(app(), Collections.<String>emptySet(),
                Collections.<String>emptySet());
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("direct connection"));
    }

    @Test
    public void aMissingProfileIsExplainedTheSameWayAsAnEmptyOne() {
        assertEquals(InterestCopy.lines(app(), Collections.<String>emptySet(), null),
                InterestCopy.lines(app(), null, null));
    }

    @Test
    public void linesAreSortedAndTrailingSpacesDoNotReorderThem() {
        List<String> lines = InterestCopy.lines(app(), set("running", " Cycling ", "books"), null);
        assertEquals(Arrays.asList("books", "Cycling", "running"), lines);
    }

    @Test
    public void aSharedInterestIsMarkedAndTheOthersAreNot() {
        List<String> lines = InterestCopy.lines(app(), set("cycling", "books"), set("Cycling"));
        assertEquals(2, lines.size());
        assertTrue(lines.get(0).startsWith("books"));
        assertFalse(lines.get(0).contains("you share this"));
        assertTrue(lines.get(1).startsWith("cycling"));
        assertTrue(lines.get(1).contains("you share this"));
    }

    @Test
    public void sharingIgnoresCaseAndSurroundingSpace() {
        assertTrue(InterestCopy.shared(set(" Cycling "), "cycling"));
        assertFalse(InterestCopy.shared(set("cycling"), "cinema"));
        assertFalse(InterestCopy.shared(null, "cycling"));
        assertFalse(InterestCopy.shared(set("cycling"), null));
    }

    @Test
    public void aProfileHoldingOnlyBlanksIsTreatedAsNobodyKnowingAnything() {
        List<String> lines = InterestCopy.lines(app(), set("   ", ""), set("cycling"));
        assertEquals(1, lines.size());
        assertTrue(lines.get(0).contains("direct connection"));
    }
}
