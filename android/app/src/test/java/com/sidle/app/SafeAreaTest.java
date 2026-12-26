package com.sidle.app;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import android.graphics.Insets;
import android.view.View;
import android.view.WindowInsets;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

/**
 * The measurements that keep the app's text out from under the status bar.
 *
 * <p>The bug this pins is the one that prompted the class: from Android 15 a window is drawn edge to
 * edge whether the app wants it or not, so the top of the screen landed under the clock and status
 * icons and part of it was unreadable. The numbers come from the system, so what is tested here is that
 * they are read from the right places — all four edges, the notch as well as the bars, and the keyboard
 * as one measurement rather than an addition.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public final class SafeAreaTest {

    private static WindowInsets bars(int left, int top, int right, int bottom) {
        return new WindowInsets.Builder()
                .setInsets(WindowInsets.Type.systemBars(), Insets.of(left, top, right, bottom))
                .build();
    }

    private static WindowInsets withIme(WindowInsets base, int height) {
        return new WindowInsets.Builder(base)
                .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, height))
                .build();
    }

    @Test
    public void theStatusBarAndNavigationBarAreBothMadeRoomFor() {
        assertArrayEquals(new int[] {0, 72, 0, 96}, SafeArea.paddingsFor(bars(0, 72, 0, 96)));
    }

    @Test
    public void aNotchOnEitherSideIsMadeRoomForInLandscape() {
        assertArrayEquals(new int[] {44, 0, 44, 48}, SafeArea.paddingsFor(bars(44, 0, 44, 48)));
    }

    @Test
    public void noInsetsMeansNoPadding() {
        assertArrayEquals(new int[] {0, 0, 0, 0}, SafeArea.paddingsFor(bars(0, 0, 0, 0)));
    }

    @Test
    public void theKeyboardIsOneMeasurementRatherThanAddedToTheNavigationBar() {
        int[] padded = SafeArea.paddingsFor(withIme(bars(0, 72, 0, 96), 800));
        assertEquals(800, padded[3]);
        assertEquals(72, padded[1]);
    }

    @Test
    public void missingInsetsAreTreatedAsNothing() {
        assertArrayEquals(new int[] {0, 0, 0, 0}, SafeArea.paddingsFor(null));
    }

    @Test
    public void applyingItPadsTheViewAndFollowsLaterChanges() {
        android.app.Activity activity = org.robolectric.Robolectric
                .buildActivity(android.app.Activity.class).setup().get();
        View root = new View(activity);
        activity.setContentView(root);
        SafeArea.apply(activity, root);

        root.dispatchApplyWindowInsets(bars(0, 72, 0, 96));
        assertEquals(72, root.getPaddingTop());
        assertEquals(96, root.getPaddingBottom());

        // The keyboard opening and closing is a second set of insets, and the padding has to follow it
        // rather than grow: a transcript that has already made room must make exactly that much room.
        root.dispatchApplyWindowInsets(withIme(bars(0, 72, 0, 96), 800));
        assertEquals(800, root.getPaddingBottom());
        root.dispatchApplyWindowInsets(bars(0, 72, 0, 96));
        assertEquals(96, root.getPaddingBottom());
        assertEquals(72, root.getPaddingTop());
    }

    @Test
    public void whateverIsLeftToDoHappensAfterEveryInsetChange() {
        // The transcript's newest line is put back in view by this action. It has to run on the keyboard
        // opening and on the keyboard closing, because shrinking the list is what pushes the line out.
        android.app.Activity activity = org.robolectric.Robolectric
                .buildActivity(android.app.Activity.class).setup().get();
        View root = new View(activity);
        activity.setContentView(root);
        final int[] runs = {0};
        SafeArea.apply(activity, root, () -> runs[0]++);

        root.dispatchApplyWindowInsets(bars(0, 72, 0, 96));
        assertEquals(1, runs[0]);
        root.dispatchApplyWindowInsets(withIme(bars(0, 72, 0, 96), 800));
        assertEquals(2, runs[0]);
        root.dispatchApplyWindowInsets(bars(0, 72, 0, 96));
        assertEquals(3, runs[0]);

        // The two-argument form is still the ordinary case and needs no action at all.
        View plain = new View(activity);
        activity.setContentView(plain);
        SafeArea.apply(activity, plain);
        plain.dispatchApplyWindowInsets(bars(0, 72, 0, 96));
        assertEquals(72, plain.getPaddingTop());
    }
}
