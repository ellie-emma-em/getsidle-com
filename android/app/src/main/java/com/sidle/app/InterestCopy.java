package com.sidle.app;

import android.content.Context;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a profile says about what a person is into.
 *
 * <p>Interests travel only over a direct connection, so this is what this phone has actually been told —
 * never what somebody must be interested in. The lines are sorted and de-duplicated so that the same
 * person reads the same way every time, and a shared interest is marked rather than merely listed, because
 * the question a person is really asking is "is there anything to talk about?".
 */
final class InterestCopy {

    private InterestCopy() {
    }

    /** "Interests". */
    static String heading(Context context) {
        return context.getString(R.string.peer_interests_heading);
    }

    /**
     * One line per interest, sorted, with the ones this phone shares marked; or a single line saying
     * nothing has been heard yet.
     */
    static List<String> lines(Context context, Set<String> theirs, Set<String> mine) {
        List<String> lines = new ArrayList<String>();
        if (theirs == null || theirs.isEmpty()) {
            lines.add(context.getString(R.string.peer_interests_unknown));
            return lines;
        }
        TreeSet<String> sorted = new TreeSet<String>(String.CASE_INSENSITIVE_ORDER);
        for (String key : theirs) {
            if (key != null && !key.trim().isEmpty()) {
                sorted.add(key.trim());
            }
        }
        for (String key : sorted) {
            lines.add(shared(mine, key)
                    ? context.getString(R.string.peer_interests_shared, key)
                    : key);
        }
        if (lines.isEmpty()) {
            lines.add(context.getString(R.string.peer_interests_unknown));
        }
        return lines;
    }

    /** True when this phone has the same interest, compared without case or surrounding spaces. */
    static boolean shared(Set<String> mine, String key) {
        if (mine == null || key == null) {
            return false;
        }
        for (String held : mine) {
            if (held != null && held.trim().equalsIgnoreCase(key.trim())) {
                return true;
            }
        }
        return false;
    }
}
