package com.sidle.app;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/** Small, dependency-free programmatic UI helpers for the two screens. */
final class UiKit {
    private UiKit() {
    }

    /**
     * The one size a portrait is drawn at, wherever a face is shown: the size on this phone and the
     * size on a peer's sheet are the same number, so the same photo looks the same in both places.
     */
    static int profileSize(Context context) {
        return dp(context, 64);
    }

    static int dp(Context context, float value) {
        return Math.round(value * context.getResources().getDisplayMetrics().density);
    }

    static int color(Context context, int resource) {
        return context.getColor(resource);
    }

    static TextView text(Context context, CharSequence value, float sizeSp, int color,
                         boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sizeSp);
        view.setTextColor(color);
        view.setLineSpacing(0f, 1.15f);
        if (bold) {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return view;
    }

    static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(context, 16), dp(context, 14), dp(context, 16), dp(context, 14));
        card.setBackground(rounded(context, color(context, R.color.fn_surface), 16,
                color(context, R.color.fn_border)));
        card.setElevation(dp(context, 1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 12);
        card.setLayoutParams(params);
        return card;
    }

    static GradientDrawable rounded(Context context, int fill, float radiusDp, int stroke) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, radiusDp));
        if (stroke != Color.TRANSPARENT) {
            drawable.setStroke(dp(context, 1), stroke);
        }
        return drawable;
    }

    static GradientDrawable pill(Context context, int fill) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(context, 999));
        return drawable;
    }

    static Button button(Context context, String label, boolean primary) {
        Button button = new Button(context);
        button.setText(label);
        button.setAllCaps(false);
        button.setTextSize(14f);
        // 48 dp is the smallest touch target that stays reachable with one thumb; 40 dp was a miss.
        button.setMinHeight(dp(context, 48));
        button.setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6));
        if (primary) {
            button.setTextColor(color(context, R.color.fn_background));
            button.setBackground(rounded(context, color(context, R.color.fn_accent), 12,
                    Color.TRANSPARENT));
        } else {
            button.setTextColor(color(context, R.color.fn_text));
            button.setBackground(rounded(context, Color.TRANSPARENT, 12,
                    color(context, R.color.fn_border)));
        }
        return button;
    }

    static TextView chip(Context context, CharSequence label) {
        TextView view = text(context, label, 13f, color(context, R.color.fn_text), false);
        view.setPadding(dp(context, 11), dp(context, 6), dp(context, 11), dp(context, 6));
        view.setBackground(pill(context, color(context, R.color.fn_accent_soft)));
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    static View space(Context context, int heightDp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, dp(context, heightDp)));
        return view;
    }

    static LinearLayout row(Context context) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        return row;
    }

    static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    static LinearLayout.LayoutParams weighted() {
        return new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
    }

    /**
     * Puts a transcript at its newest line. When the system animations are off -- the first setting people
     * with motion sensitivity turn off -- the list jumps instead of sliding, because an eased scroll is
     * movement the reader did not ask for and cannot stop.
     */
    static void scrollToEnd(final ScrollView view) {
        view.post(new Runnable() {
            @Override
            public void run() {
                View child = view.getChildAt(0);
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    view.smoothScrollTo(0, child == null ? 0 : child.getBottom());
                } else {
                    view.fullScroll(View.FOCUS_DOWN);
                }
            }
        });
    }

    static String clock(long millis) {
        java.text.DateFormat format = java.text.DateFormat.getTimeInstance(
                java.text.DateFormat.SHORT);
        return format.format(new java.util.Date(millis));
    }
}
