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
 * What the screen says when nobody else is there.
 *
 * <p>The bug this pins was a real one a person hit: an empty street, and the room row claiming "1 phone
 * in range" because the count included the phone doing the reading. These tests hold the sentence to
 * the phone's own point of view — zero other phones is said in words rather than as a number, and the
 * number that does appear always means somebody else.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class NearbyCopyTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    @Test
    public void nobodyElseIsSaidInWordsRatherThanAsANumber() {
        assertEquals("no one else nearby", NearbyCopy.othersNearby(app(), 0));
    }

    @Test
    public void oneOtherPhoneIsSingularAndMoreThanOneIsPlural() {
        assertEquals("1 other phone nearby", NearbyCopy.othersNearby(app(), 1));
        assertEquals("3 other phones nearby", NearbyCopy.othersNearby(app(), 3));
    }

    @Test
    public void theSentenceNeverCountsThisPhone() {
        for (int others = 0; others <= 4; others++) {
            String said = NearbyCopy.othersNearby(app(), others);
            assertFalse("must not promise a phone in range for " + others, said.contains(" in range"));
            if (others == 0) {
                assertTrue(said, said.startsWith("no one else"));
            } else {
                assertTrue(said, said.startsWith(others + " other"));
            }
        }
    }

    @Test
    public void aNegativeCountIsTreatedAsNobody() {
        assertEquals("no one else nearby", NearbyCopy.othersNearby(app(), -1));
    }

    @Test
    public void theOpenRoomRowAndSubtitleBothUseIt() {
        String summary = NearbyCopy.othersNearby(app(), 0);
        assertTrue(app().getString(R.string.open_room_subtitle, summary)
                .startsWith("no one else nearby"));
        assertTrue(app().getString(R.string.open_room_row_subtitle, summary)
                .contains("open to everyone nearby"));
    }
}
