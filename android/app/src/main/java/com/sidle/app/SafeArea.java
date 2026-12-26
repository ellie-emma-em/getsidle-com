package com.sidle.app;

import android.app.Activity;
import android.os.Build;
import android.view.View;
import android.view.WindowInsets;

/**
 * Keeps the app's own drawing out of the status bar, the notch and the navigation bar.
 *
 * <p>From Android 15 the system draws every app edge to edge whether it asks to or not, and ignores
 * `statusBarColor` while doing it. An app targeting that version therefore gets its content laid out
 * underneath the clock and status icons unless it makes room itself, which is exactly what happened
 * here: the top of the screen was covered. There is no opt-out that survives — the flag that used to
 * allow one is deprecated — so the app makes room instead, by padding its root view by the insets the
 * system reports and reporting the same paddings again whenever they change.
 *
 * <p>The keyboard is included in the same measurement, because a window drawn edge to edge no longer
 * gets resized for the keyboard by the system: without it the message box would sit under the keys on
 * the very phones that force this layout.
 */
final class SafeArea {

    private SafeArea() {
    }

    /**
     * Makes this window edge to edge from API 30 up, where that is a choice, and pads the given root by
     * the bars so the choice costs nothing visible. Below 30 the system still lays the window out
     * between the bars, so nothing is changed there.
     */
    static void apply(Activity activity, View root) {
        apply(activity, root, null);
    }

    /**
     * The same, and then runs the given action. A transcript uses it to stay at its last line: the padding
     * changes whenever the keyboard opens, which moves the message box, and without a second scroll the
     * newest line ends up below the fold.
     */
    static void apply(Activity activity, View root, Runnable afterInsets) {
        if (Build.VERSION.SDK_INT >= 30) {
            activity.getWindow().setDecorFitsSystemWindows(false);
        }
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            int[] paddings = paddingsFor(insets);
            view.setPadding(paddings[0], paddings[1], paddings[2], paddings[3]);
            if (afterInsets != null) {
                afterInsets.run();
            }
            return insets;
        });
        root.requestApplyInsets();
    }

    /**
     * Left, top, right and bottom of what the system bars and the keyboard are covering, in pixels.
     *
     * <p>One union rather than four separate sums: the keyboard sits on top of the navigation bar, and
     * adding both would leave a gap the height of the bar above the keys.
     */
    @SuppressWarnings("deprecation")
    static int[] paddingsFor(WindowInsets insets) {
        if (insets == null) {
            return new int[] {0, 0, 0, 0};
        }
        if (Build.VERSION.SDK_INT >= 30) {
            android.graphics.Insets bars = insets.getInsets(
                    WindowInsets.Type.systemBars()
                            | WindowInsets.Type.displayCutout()
                            | WindowInsets.Type.ime());
            return new int[] {bars.left, bars.top, bars.right, bars.bottom};
        }
        // Below 30 the keyboard is handled by the window being resized, so only the bars apply.
        return new int[] {insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom()};
    }
}
