package com.sidle.protocol.core;

import com.sidle.protocol.extension.InterestStore;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Immutable key-to-timestamp interest snapshot with deterministic iteration order. */
public final class InterestSet {
    private static final InterestSet EMPTY = new InterestSet(Collections.<Interest>emptyList());

    private final Map<String, Interest> byKey;
    private final Set<String> keys;

    public InterestSet(Collection<Interest> interests) {
        if (interests == null) {
            throw new NullPointerException("interests");
        }
        TreeMap<String, Interest> sorted = new TreeMap<String, Interest>();
        for (Interest interest : interests) {
            if (interest == null) {
                throw new NullPointerException("Interest must not be null");
            }
            Interest previous = sorted.get(interest.key());
            if (previous == null || interest.tsMillis() > previous.tsMillis()) {
                sorted.put(interest.key(), interest);
            }
        }
        this.byKey = Collections.unmodifiableMap(sorted);
        this.keys = Collections.unmodifiableSet(
                new LinkedHashSet<String>(new ArrayList<String>(sorted.keySet())));
    }

    public InterestSet(Interest... interests) {
        this(asList(interests));
    }

    public static InterestSet empty() {
        return EMPTY;
    }

    public static InterestSet of(Interest... interests) {
        return interests.length == 0 ? EMPTY : new InterestSet(interests);
    }

    public static InterestSet fromKeys(Set<String> keys, long tsMillis) {
        if (keys == null) {
            throw new NullPointerException("keys");
        }
        ArrayList<Interest> interests = new ArrayList<Interest>();
        for (String key : keys) {
            interests.add(new Interest(key, tsMillis));
        }
        return interests.isEmpty() ? EMPTY : new InterestSet(interests);
    }

    /** Takes a deterministic snapshot of an injected local store. */
    public static InterestSet fromStore(InterestStore store, long tsMillis) {
        if (store == null) {
            throw new NullPointerException("store");
        }
        return fromKeys(store.all(), tsMillis);
    }

    public Set<String> keys() {
        return keys;
    }

    public boolean contains(String key) {
        return key != null && byKey.containsKey(key);
    }

    public int size() {
        return byKey.size();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof InterestSet && byKey.equals(((InterestSet) other).byKey);
    }

    @Override
    public int hashCode() {
        return byKey.hashCode();
    }

    @Override
    public String toString() {
        return "InterestSet" + byKey.values();
    }

    private static Collection<Interest> asList(Interest[] interests) {
        if (interests == null) {
            throw new NullPointerException("interests");
        }
        ArrayList<Interest> list = new ArrayList<Interest>();
        Collections.addAll(list, interests);
        return list;
    }
}
