package com.sidle.protocol.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Who may reach this phone, and whose messages this phone chooses not to show.
 *
 * <p>Two different acts, deliberately modelled apart:
 *
 * <ul>
 *   <li><b>Blocking</b> — "do not broadcast to me and do not interact with me". The blocked identity
 *       is refused at the door: their frames are not stored, not delivered to the UI and not
 *       relayed for them. Blocking is local. There is no central list to consult and no one to tell,
 *       which is the only kind of blocking a decentralised system can honestly offer.
 *   <li><b>Hiding</b> — "your messages still arrive, I just do not want to read them in this room".
 *       The message is stored normally and shows in an export with {@code hidden: true}; only the
 *       transcript filters it. Unhiding is instant and loses nothing.
 * </ul>
 *
 * <p>Both are per-phone decisions that never travel on the wire, so neither can be used to infer
 * anything about the people who made them.
 */
public final class VisibilityRules {
    private final Map<Identity, String> blocked;
    private final Map<Identity, String> hidden;

    private VisibilityRules(Map<Identity, String> blocked, Map<Identity, String> hidden) {
        this.blocked = blocked;
        this.hidden = hidden;
    }

    public static VisibilityRules none() {
        return new VisibilityRules(
                Collections.<Identity, String>emptyMap(),
                Collections.<Identity, String>emptyMap());
    }

    /**
     * Blocks an identity. Any local hide is dropped at the same time: a blocked identity is refused
     * outright, so keeping a "hidden" flag for them would be dead state.
     */
    public VisibilityRules withBlocked(Identity member) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        Map<Identity, String> newBlocked = new LinkedHashMap<Identity, String>(blocked);
        newBlocked.put(member, member.identityHash());
        Map<Identity, String> newHidden = new LinkedHashMap<Identity, String>(hidden);
        newHidden.remove(member);
        return new VisibilityRules(
                Collections.unmodifiableMap(newBlocked), Collections.unmodifiableMap(newHidden));
    }

    public VisibilityRules withoutBlocked(Identity member) {
        if (!blocked.containsKey(member)) {
            return this;
        }
        Map<Identity, String> newBlocked = new LinkedHashMap<Identity, String>(blocked);
        newBlocked.remove(member);
        return new VisibilityRules(
                Collections.unmodifiableMap(newBlocked), hidden);
    }

    public VisibilityRules withHidden(Identity member) {
        if (member == null) {
            throw new NullPointerException("Member must not be null");
        }
        if (blocked.containsKey(member)) {
            throw new IllegalStateException("A blocked identity is already unreadable");
        }
        Map<Identity, String> newHidden = new LinkedHashMap<Identity, String>(hidden);
        newHidden.put(member, member.identityHash());
        return new VisibilityRules(blocked, Collections.unmodifiableMap(newHidden));
    }

    public VisibilityRules withoutHidden(Identity member) {
        if (!hidden.containsKey(member)) {
            return this;
        }
        Map<Identity, String> newHidden = new LinkedHashMap<Identity, String>(hidden);
        newHidden.remove(member);
        return new VisibilityRules(blocked, Collections.unmodifiableMap(newHidden));
    }

    /** Refused at the door: nothing from this identity is stored or shown. */
    public boolean isBlocked(Identity member) {
        return blocked.containsKey(member);
    }

    /** Stored and exported, but filtered out of the transcript. */
    public boolean isHidden(Identity member) {
        return hidden.containsKey(member);
    }

    /** True when a message from this identity belongs in the transcript. */
    public boolean isVisible(Identity member) {
        return !isBlocked(member) && !hidden.containsKey(member);
    }

    public int blockedCount() {
        return blocked.size();
    }

    public int hiddenCount() {
        return hidden.size();
    }

    @Override
    public boolean equals(Object other) {
        if (!(other instanceof VisibilityRules)) {
            return false;
        }
        VisibilityRules that = (VisibilityRules) other;
        return blocked.equals(that.blocked) && hidden.equals(that.hidden);
    }

    @Override
    public int hashCode() {
        return 31 * blocked.hashCode() + hidden.hashCode();
    }

    @Override
    public String toString() {
        return "VisibilityRules(blocked=" + blocked.size() + ", hidden=" + hidden.size() + ")";
    }
}
