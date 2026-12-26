package com.sidle.app;

import android.content.Context;

/**
 * The words for "who else is here".
 *
 * <p>One number, one sentence, and the sentence counts other phones rather than every phone in the
 * room. Counting this phone in is arithmetically true and conversationally wrong: "1 phone in range" on
 * an empty street reads as somebody nearby, when all it means is that this phone is here. So zero gets
 * its own plain sentence instead of a number, and the plural starts at one other phone.
 */
final class NearbyCopy {

    private NearbyCopy() {
    }

    /** "no one else nearby", "1 other phone nearby", "3 other phones nearby". */
    static String othersNearby(Context context, int others) {
        if (others <= 0) {
            return context.getString(R.string.no_one_else_nearby);
        }
        return context.getResources().getQuantityString(R.plurals.others_nearby, others,
                Integer.valueOf(others));
    }
}
