package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What the Nearby screen is allowed to show, decided here rather than in a layout.
 *
 * <p>Three facts about a phone go on the row: what to call it, whether it can be heard right now, and what
 * it says it likes. The first is a name only when the signature checked out, and otherwise the hash --
 * because a name is a claim and the hash is the identity. The middle is the same 180-second rule the rooms
 * use, so "nearby" means "reachable through this mesh", not "close by": a phone two hops away that keeps
 * answering is nearby, and one that went silent three minutes ago is not, whatever the last signal said.
 *
 * <p>The sort is reachable first, then the phones with a name, then the freshest. That order is a promise
 * about the top of the list, not about the rest: the bottom of it is a list of hashes, and the screen says
 * so instead of pretending otherwise.
 */
public final class NearbyView {

    /** The same silence the rooms use. One rule, one number, wherever range is decided. */
    public static final long STALE_MILLIS = RangeWatch.OUT_OF_RANGE_AFTER_MS;

    /** One row. Immutable, so a list built from it cannot change under the screen. */
    public static final class Entry {
        private final String identityHash;
        private final String name;
        private final boolean verified;
        private final int distanceBucket;
        private final long heardAtMillis;
        private final boolean reachable;
        private final boolean direct;
        private final boolean hasPhoto;
        private final boolean inWatch;
        private final Set<String> likes;

        Entry(String identityHash, String name, boolean verified, int distanceBucket,
                long heardAtMillis, boolean reachable, boolean direct, boolean hasPhoto,
                boolean inWatch, Set<String> likes) {
            this.identityHash = identityHash;
            this.name = name;
            this.verified = verified;
            this.distanceBucket = distanceBucket;
            this.heardAtMillis = heardAtMillis;
            this.reachable = reachable;
            this.direct = direct;
            this.hasPhoto = hasPhoto;
            this.inWatch = inWatch;
            this.likes = Collections.unmodifiableSet(new LinkedHashSet<String>(likes));
        }

        public String identityHash() {
            return identityHash;
        }

        /** The name, or empty when there is none this phone can vouch for. */
        public String name() {
            return name;
        }

        public String shortId() {
            return identityHash.substring(0, 8);
        }

        /** Exactly what a row prints: the signed name, or "peer " and the first eight hex. */
        public String display() {
            return verified && !name.isEmpty() ? name : "peer " + shortId();
        }

        public boolean hasVerifiedName() {
            return verified && !name.isEmpty();
        }

        public int distanceBucket() {
            return distanceBucket;
        }

        public long heardAtMillis() {
            return heardAtMillis;
        }

        public long ageMillis(long nowMillis) {
            return Math.max(0L, nowMillis - heardAtMillis);
        }

        public boolean isReachable() {
            return reachable;
        }

        public boolean isDirect() {
            return direct;
        }

        public boolean hasPhoto() {
            return hasPhoto;
        }

        /** True when the range watch has heard this phone itself, rather than a relay carrying its cell. */
        public boolean inWatch() {
            return inWatch;
        }

        public Set<String> likes() {
            return likes;
        }
    }

    private NearbyView() {
    }

    /**
     * Builds the snapshot. {@code havePhoto} is the set of digests already on this phone, so the sheet can
     * offer to fetch a portrait it announced instead of offering to fetch one it already has.
     */
    public static List<Entry> snapshot(Collection<PeerProfile> profiles, RangeWatch watch,
            Set<String> havePhoto, long nowMillis) {
        if (profiles == null) {
            throw new NullPointerException("Profiles are required");
        }
        Set<String> photos = havePhoto == null ? Collections.<String>emptySet() : havePhoto;
        RangeWatch range = watch == null ? RangeWatch.empty() : watch;
        ArrayList<Entry> entries = new ArrayList<Entry>();
        for (PeerProfile profile : profiles) {
            if (profile == null) {
                continue;
            }
            String hash = profile.identityHash();
            boolean known = range.isReachable(Identity.fromIdentityHash(hash), nowMillis);
            long heard = Math.max(profile.lastSeenMillis(), profile.observedAtMillis());
            boolean reachable = known || nowMillis - heard < STALE_MILLIS;
            boolean verified = profile.hasVerifiedName();
            String digest = profile.photoDigest();
            entries.add(new Entry(hash, profile.username(), verified, profile.distanceBucket(),
                    heard, reachable, profile.direct(), !digest.isEmpty() && photos.contains(digest),
                    known, profile.interests()));
        }
        Collections.sort(entries, new Comparator<Entry>() {
            @Override
            public int compare(Entry left, Entry right) {
                if (left.reachable != right.reachable) {
                    return left.reachable ? -1 : 1;
                }
                if (left.hasVerifiedName() != right.hasVerifiedName()) {
                    return left.hasVerifiedName() ? -1 : 1;
                }
                if (left.heardAtMillis != right.heardAtMillis) {
                    return Long.compare(right.heardAtMillis, left.heardAtMillis);
                }
                return left.identityHash.compareTo(right.identityHash);
            }
        });
        return Collections.unmodifiableList(entries);
    }
}
