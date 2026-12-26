package com.sidle.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.Looper;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;

import java.util.Date;

/**
 * The widget kit, under Robolectric.
 *
 * <p>The core is tested by {@code build.sh} with no dependency of any kind, which is what makes it
 * portable. This is the other half of the app: code that needs a real {@code Context} and real widget
 * classes. Robolectric supplies both on the JVM, so {@code ./gradlew testDebugUnitTest} covers them
 * without an emulator — the accepted way to unit-test Android code without a device.
 *
 * <p>These are not decoration. 1.9.0 changed a button from 40 dp to 48 dp because 40 dp was a miss for a
 * thumb, and a row's spoken description because a screen reader read punctuation aloud. Those are the
 * kinds of thing that a JVM test can hold still.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class UiKitTest {

    private Context app() {
        return org.robolectric.RuntimeEnvironment.getApplication();
    }

    private float density() {
        return app().getResources().getDisplayMetrics().density;
    }

    @Test
    public void dpRoundsToWholePixels() {
        assertEquals(48.0f * density(), (float) UiKit.dp(app(), 48f), 0.01f);
        assertEquals(0, UiKit.dp(app(), 0f));
    }

    @Test
    public void theClockIsThePhonesOwnTimeFormat() {
        long moment = 9L * 3600_000L + 5L * 60_000L;
        String expected = java.text.DateFormat.getTimeInstance(
                java.text.DateFormat.SHORT).format(new Date(moment));
        assertEquals(expected, UiKit.clock(moment));
    }

    @Test
    public void aButtonIsAtLeastAFingerTallWhateverTheDensity() {
        Button primary = UiKit.button(app(), "Send", true);
        Button quiet = UiKit.button(app(), "Cancel", false);
        assertTrue(primary.getMinHeight() >= UiKit.dp(app(), 48f));
        assertTrue(quiet.getMinHeight() >= UiKit.dp(app(), 48f));
        assertEquals("Send", String.valueOf(primary.getText()));
        assertNotNull(primary.getBackground());
    }

    @Test
    public void textCarriesItsSizeAndColour() {
        TextView view = UiKit.text(app(), "Nearby", 16f, 0xFF102030, true);
        assertEquals("Nearby", String.valueOf(view.getText()));
        assertEquals(16f, view.getTextSize() / app().getResources().getDisplayMetrics().scaledDensity,
                0.5f);
        assertEquals(0xFF102030, view.getCurrentTextColor());
        assertNotNull(view.getTypeface());
    }

    @Test
    public void aSpaceIsAsTallAsItSays() {
        View space = UiKit.space(app(), 12);
        assertEquals(UiKit.dp(app(), 12f), space.getLayoutParams().height);
    }

    @Test
    public void layoutParametersAreTheOnesTheScreensRelyOn() {
        LinearLayout.LayoutParams wrap = UiKit.matchWrap();
        assertEquals(LinearLayout.LayoutParams.MATCH_PARENT, wrap.width);
        assertEquals(LinearLayout.LayoutParams.WRAP_CONTENT, wrap.height);
        LinearLayout.LayoutParams weighted = UiKit.weighted();
        assertEquals(1f, weighted.weight, 0.001f);
        assertEquals(0, weighted.width);
    }

    @Test
    public void scrollingToTheEndMovesAConversationToItsLastLine() {
        ScrollView view = new ScrollView(app());
        LinearLayout column = new LinearLayout(app());
        column.setOrientation(LinearLayout.VERTICAL);
        for (int i = 0; i < 60; i++) {
            column.addView(UiKit.text(app(), "Line " + i, 14f, 0xFF000000, false));
        }
        view.addView(column);
        Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
        activity.setContentView(view);
        view.measure(View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY));
        view.layout(0, 0, 320, 320);
        UiKit.scrollToEnd(view);
        // The scroll is posted, so the main looper has to run before the result can be read.
        Shadows.shadowOf(Looper.getMainLooper()).idle();
        assertTrue(view.getScrollY() > 0);
    }

    @Test
    public void aPortraitIsDrawnAtSixtyFourDp() {
        // One number for every face on screen: the size a peer's portrait gets on their sheet and the
        // size this phone's own photo gets on the home screen. A face is the most identifying thing the
        // app holds, so it is shown small enough to be glanced at and never large enough to be a
        // billboard.
        assertEquals(64.0f * density(), (float) UiKit.profileSize(app()), 0.01f);
        assertEquals(UiKit.dp(app(), 64f), UiKit.profileSize(app()));
    }
}
