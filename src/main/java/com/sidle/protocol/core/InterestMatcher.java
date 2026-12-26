package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.TreeSet;

/** Stateless, deterministic interest intersection. */
public final class InterestMatcher {
    public Set<String> match(InterestSet local, InterestSet observed) {
        if (local == null || observed == null) {
            throw new NullPointerException("Interest sets must not be null");
        }
        if (local.size() == 0 || observed.size() == 0) {
            return Collections.emptySet();
        }
        TreeSet<String> sorted = new TreeSet<String>();
        for (String key : local.keys()) {
            if (observed.contains(key)) {
                sorted.add(key);
            }
        }
        if (sorted.isEmpty()) {
            return Collections.emptySet();
        }
        return Collections.unmodifiableSet(
                new LinkedHashSet<String>(new ArrayList<String>(sorted)));
    }

    public Set<String> match(InterestSet local, Beacon observed) {
        if (observed == null) {
            throw new NullPointerException("observed");
        }
        return match(local, observed.interests());
    }
}
