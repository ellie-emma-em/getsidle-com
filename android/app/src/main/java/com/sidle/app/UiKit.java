package com.sidle.app;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

/**
 * Small, dependency-free programmatic UI helpers for the two screens.
 *
 * <p>The shapes here are the page's shapes: paper behind, white cards with a hairline rule, ink for
 * anything this phone said out loud, and one green dot for the mesh being alive. A bubble belongs to
 * whoever sent it — the corner nearest the sender is squared off — so a transcript reads as a
 * conversation rather than a list of paragraphs.
 *
 * <p>Nothing in here loads a font file: headings use the platform serif and everything else the
 * platform sans, which keeps the whole app at the size it claims to be.
 */
final class UiKit {
    private UiKit() {
    }

    /** Platform serif, for anything that is a heading rather than a message. */
    private static final Typeface SERIF = Typeface.create("serif", Typeface.NORMAL);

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
        view.setLineSpacing(0f, 1.18f);
        if (bold) {
            view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        }
        return view;
    }

    /** An eyebrow: the small tracked line that names a section before its heading. */
    static TextView eyebrow(Context context, CharSequence value) {
        TextView view = text(context, value, 10.5f, color(context, R.color.fn_faint), false);
        view.setLetterSpacing(0.14f);
        view.setAllCaps(true);
        view.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return view;
    }

    /** A card heading, in the serif the page uses for the same job. */
    static TextView heading(Context context, CharSequence value) {
        TextView view = text(context, value, 20f, color(context, R.color.fn_text), false);
        view.setTypeface(SERIF);
        return view;
    }

    /** The quiet line under a heading. */
    static TextView sub(Context context, CharSequence value) {
        return text(context, value, 12.5f, color(context, R.color.fn_muted), false);
    }

    /** The app bar's second line: a green dot, then what the dot means right now. */
    static TextView liveSub(Context context, CharSequence value) {
        TextView view = text(context, live(context, value), 12f, color(context, R.color.fn_muted),
                false);
        return view;
    }

    /**
     * The same line, as text: a green dot and what it means. Kept apart from the view because the
     * line is rewritten every time the mesh changes, and the dot has to survive the rewrite.
     */
    static CharSequence live(Context context, CharSequence value) {
        String dot = "\u25cf ";
        SpannableString spanned = new SpannableString(dot + value);
        spanned.setSpan(new ForegroundColorSpan(color(context, R.color.fn_accent)), 0, 1,
                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return spanned;
    }

    /** The name of the app, in the serif the page sets it in. */
    static TextView wordmark(Context context, CharSequence value) {
        TextView view = text(context, value, 28f, color(context, R.color.fn_text), false);
        view.setTypeface(SERIF);
        return view;
    }

    static LinearLayout card(Context context) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(context, 16), dp(context, 15), dp(context, 16), dp(context, 15));
        card.setBackground(rounded(context, color(context, R.color.fn_surface), 12,
                color(context, R.color.fn_border)));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(context, 10);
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

    /**
     * A bubble, with one corner squared towards whoever spoke: bottom-left for a message that
     * arrived, bottom-right for one this phone sent. The hairline only ever sits on white.
     */
    static GradientDrawable bubble(Context context, boolean outgoing) {
        GradientDrawable drawable = new GradientDrawable();
        float big = dp(context, 11);
        float small = dp(context, 3);
        drawable.setColor(color(context, outgoing ? R.color.fn_me : R.color.fn_surface));
        if (outgoing) {
            drawable.setCornerRadii(new float[] {big, big, big, big, small, small, big, big});
        } else {
            drawable.setCornerRadii(new float[] {big, big, big, big, big, big, small, small});
            drawable.setStroke(dp(context, 1), color(context, R.color.fn_border));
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
        button.setMinHeight(dp(context, 46));
        button.setMinimumHeight(dp(context, 46));
        button.setPadding(dp(context, 14), dp(context, 4), dp(context, 14), dp(context, 4));
        button.setStateListAnimator(null);
        if (primary) {
            button.setTextColor(color(context, R.color.fn_on_me));
            button.setBackground(rounded(context, color(context, R.color.fn_me), 10,
                    Color.TRANSPARENT));
        } else {
            button.setTextColor(color(context, R.color.fn_text));
            button.setBackground(rounded(context, color(context, R.color.fn_surface), 10,
                    color(context, R.color.fn_border)));
        }
        return button;
    }

    /** A text action in a bar: no fill, no border, the colour does the talking. */
    static TextView barAction(Context context, String label, int colorResource) {
        TextView view = text(context, label, 13f, color(context, colorResource), false);
        view.setPadding(dp(context, 10), dp(context, 10), dp(context, 2), dp(context, 10));
        return view;
    }

    static TextView chip(Context context, CharSequence label) {
        TextView view = text(context, label, 12f, color(context, R.color.fn_muted), false);
        view.setPadding(dp(context, 11), dp(context, 5), dp(context, 11), dp(context, 5));
        view.setBackground(pill(context, color(context, R.color.fn_rule_soft)));
        view.setGravity(Gravity.CENTER_VERTICAL);
        return view;
    }

    static View space(Context context, int heightDp) {
        View view = new View(context);
        view.setLayoutParams(new LinearLayout.LayoutParams(1, dp(context, heightDp)));
        return view;
    }

    /** A hairline that runs the width of whatever holds it. */
    static View rule(Context context) {
        View view = new View(context);
        view.setBackgroundColor(color(context, R.color.fn_border));
        view.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 0.6f))));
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
     * A presence marker: the time, then what happened, centred and quiet. The phone wrote this line
     * rather than receiving it, so it is the one line in a transcript with no bubble around it.
     */
    static View marker(Context context, String when, CharSequence what) {
        SpannableString spanned = new SpannableString(when + " \u00b7 " + what);
        spanned.setSpan(new ForegroundColorSpan(color(context, R.color.fn_ink_soft)),
                when.length() + 3, spanned.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView view = text(context, spanned, 11.5f, color(context, R.color.fn_faint), false);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(context, 16), dp(context, 9), dp(context, 16), dp(context, 9));
        return view;
    }

    /**
     * One message. The bubble answers the only question a transcript has to answer at a glance —
     * who said it — and everything else about the line lives inside it, under the words, right
     * aligned, the way a receipt belongs to the message it is about.
     */
    static View bubbleView(Context context, CharSequence body, boolean outgoing, String who,
                           String meta, int maxWidthPx, View.OnClickListener onMeta) {
        LinearLayout bubble = new LinearLayout(context);
        bubble.setOrientation(LinearLayout.VERTICAL);
        bubble.setBackground(bubble(context, outgoing));
        bubble.setPadding(dp(context, 12), dp(context, 8), dp(context, 12), dp(context, 8));

        if (who != null && !who.isEmpty()) {
            TextView label = text(context, who, 10.5f, color(context, R.color.fn_faint), false);
            label.setLetterSpacing(0.06f);
            label.setText(who.toUpperCase(java.util.Locale.US));
            label.setPadding(0, 0, 0, dp(context, 2));
            bubble.addView(label);
        }

        TextView message = text(context, body, 14.5f,
                color(context, outgoing ? R.color.fn_on_me : R.color.fn_text), false);
        message.setMaxWidth(Math.max(dp(context, 80), maxWidthPx));
        bubble.addView(message);

        if (meta != null && !meta.isEmpty()) {
            TextView status = text(context, meta, 10.5f,
                    color(context, outgoing ? R.color.fn_on_me_meta : R.color.fn_faint), false);
            status.setGravity(Gravity.END);
            status.setPadding(0, dp(context, 3), 0, 0);
            if (onMeta != null) {
                status.setOnClickListener(onMeta);
            }
            bubble.addView(status);
        }

        LinearLayout holder = new LinearLayout(context);
        holder.setOrientation(LinearLayout.VERTICAL);
        holder.setGravity(outgoing ? Gravity.END : Gravity.START);
        holder.setPadding(0, dp(context, 3), 0, dp(context, 3));
        holder.addView(bubble);
        return holder;
    }

    /**
     * A portrait placeholder: the letter the name starts with, in the serif, on paper. It is only
     * ever shown where a photo is not, so it says nothing that is not already known.
     */
    static TextView avatar(Context context, String initial, int sizeDp) {
        TextView view = new TextView(context);
        view.setText(initial == null || initial.isEmpty() ? "\u00b7"
                : initial.substring(0, 1).toUpperCase(java.util.Locale.US));
        view.setTextSize(sizeDp * 0.44f);
        view.setTextColor(color(context, R.color.fn_avatar_ink));
        view.setTypeface(SERIF);
        view.setGravity(Gravity.CENTER);
        GradientDrawable shape = new GradientDrawable(GradientDrawable.Orientation.TL_BR,
                new int[] {color(context, R.color.fn_avatar_hi),
                        color(context, R.color.fn_avatar_mid),
                        color(context, R.color.fn_avatar_lo)});
        shape.setShape(GradientDrawable.OVAL);
        shape.setStroke(dp(context, 1), color(context, R.color.fn_border));
        view.setBackground(shape);
        view.setLayoutParams(new LinearLayout.LayoutParams(dp(context, sizeDp),
                dp(context, sizeDp)));
        return view;
    }

    /**
     * One fact about a phone, in a table where the label is quiet and the value is not. Facts are
     * separated by the same hairline the rest of the screen uses, so nothing here looks like a
     * setting that can be changed.
     */
    static LinearLayout facts(Context context) {
        LinearLayout table = new LinearLayout(context);
        table.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable shape = rounded(context, color(context, R.color.fn_surface), 10,
                color(context, R.color.fn_border));
        table.setBackground(shape);
        table.setClipToOutline(true);
        return table;
    }

    static void addFact(Context context, LinearLayout table, CharSequence label,
                        CharSequence value, boolean accent) {
        if (table.getChildCount() > 0) {
            View divider = new View(context);
            divider.setBackgroundColor(color(context, R.color.fn_border));
            table.addView(divider, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, dp(context, 0.6f))));
        }
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(context, 12), dp(context, 10), dp(context, 12), dp(context, 10));

        TextView key = text(context, label, 13f, color(context, R.color.fn_ink_soft), false);
        row.addView(key, weighted());

        TextView val = text(context, value, 13f,
                color(context, accent ? R.color.fn_accent : R.color.fn_text), true);
        val.setGravity(Gravity.END);
        row.addView(val);
        table.addView(row);
    }

    /** The last line of a sheet: a sentence, not a control. */
    static TextView note(Context context, CharSequence value) {
        TextView view = text(context, value, 11f, color(context, R.color.fn_faint), false);
        view.setGravity(Gravity.CENTER);
        view.setPadding(dp(context, 8), dp(context, 16), dp(context, 8), dp(context, 10));
        return view;
    }

    /**
     * The send control: a disc of ink with a paper arrow in it, the same one the page draws in its
     * composer. Drawn rather than assembled from a glyph so it looks the same on every phone.
     */
    static View sendDisc(Context context) {
        View view = new View(context);
        int size = dp(context, 38);
        view.setLayoutParams(new LinearLayout.LayoutParams(size, size));
        view.setBackground(new SendDisc(color(context, R.color.fn_me),
                color(context, R.color.fn_on_me)));
        view.setContentDescription(context.getString(R.string.send));
        view.setClickable(true);
        view.setFocusable(true);
        return view;
    }

    /** Circle, then arrow. One drawable, so the control has no padding of the platform's own. */
    private static final class SendDisc extends Drawable {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path arrow = new Path();
        private final int disc;
        private final int glyph;

        SendDisc(int disc, int glyph) {
            this.disc = disc;
            this.glyph = glyph;
        }

        @Override
        public void draw(Canvas canvas) {
            float half = Math.min(getBounds().width(), getBounds().height()) / 2f;
            float cx = getBounds().exactCenterX();
            float cy = getBounds().exactCenterY();
            paint.setColor(disc);
            canvas.drawCircle(cx, cy, half, paint);
            arrow.reset();
            arrow.moveTo(cx - half * 0.24f, cy - half * 0.36f);
            arrow.lineTo(cx + half * 0.38f, cy);
            arrow.lineTo(cx - half * 0.24f, cy + half * 0.36f);
            arrow.close();
            paint.setColor(glyph);
            canvas.drawPath(arrow, paint);
        }

        @Override
        public void setAlpha(int alpha) {
            paint.setAlpha(alpha);
        }

        @Override
        public void setColorFilter(ColorFilter filter) {
            paint.setColorFilter(filter);
        }

        @Override
        public int getOpacity() {
            return PixelFormat.TRANSLUCENT;
        }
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
