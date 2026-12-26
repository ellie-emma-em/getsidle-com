package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.content.Context;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The roster's words, checked where they are assembled.
 *
 * <p>The logic that decides who is in range lives in `RoomRoster` and is tested in the core. What is left
 * on this side is the sentence: the heading has to read "Members · 2 of 4 in range now" rather than
 * "2 / 4 members", the marks have to be distinguishable at a glance, and the note has to keep saying that
 * the marks are this phone's observation — the one thing a reader must not mistake for a fact about the
 * room.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class RosterCopyTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    @Test
    public void theHeadingCountsEverybodyAndEverybodyHeard() {
        String heading = app().getString(R.string.roster_heading_count, 2, 4);
        assertEquals("Members \u00b7 2 of 4 in range now", heading);
    }

    @Test
    public void theTwoMarksAreDifferentAndBothAreAppended() {
        String inRange = app().getString(R.string.roster_in_range);
        String outOfRange = app().getString(R.string.roster_out_of_range);
        assertFalse(inRange.equals(outOfRange));
        assertTrue(inRange.startsWith(" \u00b7 "));
        assertTrue(outOfRange.startsWith(" \u00b7 "));
        assertTrue(inRange.contains("in range"));
        assertTrue(outOfRange.contains("out of range"));
    }

    @Test
    public void theNoteSaysTheMarksAreThisPhonesObservation() {
        String note = app().getString(R.string.roster_note);
        assertTrue(note.contains("this phone"));
        assertTrue(note.contains("changes"));
    }
}
