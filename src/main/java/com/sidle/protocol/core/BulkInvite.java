package com.sidle.protocol.core;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;

/**
 * Turns "these five people" into the invitations that actually have to be sent, and no more.
 *
 * <p>The rule is boring on purpose: everybody in the group, in the order the group lists them, minus this
 * phone, minus anybody already in the room, minus anybody already holding a live invitation. An invitation
 * is still one message to one person and still needs an answer; a bulk invite is a convenience for the
 * person tapping, not a different protocol.
 *
 * <p>The ceiling exists because "invite everybody" is how a room becomes a broadcast. Twenty people is
 * already more than a mesh holds comfortably, and the caller is told how many were left out rather than
 * being allowed to believe everybody was invited.
 */
public final class BulkInvite {

    /** Invitations one tap may produce. */
    public static final int MAX_INVITES = 20;

    /** The plan, plus the fact that some people were left out. */
    public static final class Plan {
        private final List<String> invitees;
        private final int skipped;

        Plan(List<String> invitees, int skipped) {
            this.invitees = Collections.unmodifiableList(invitees);
            this.skipped = skipped;
        }

        public List<String> invitees() {
            return invitees;
        }

        public int size() {
            return invitees.size();
        }

        /** Group members not invited: already members, already invited, or over the ceiling. */
        public int skipped() {
            return skipped;
        }

        public boolean isEmpty() {
            return invitees.isEmpty();
        }
    }

    private BulkInvite() {
    }

    public static Plan plan(AffinityGroup group, Set<String> inRoom, Set<String> invited,
            String selfIdentityHash, int limit) {
        if (group == null) {
            throw new NullPointerException("A group is required");
        }
        int cap = Math.max(1, Math.min(limit, MAX_INVITES));
        ArrayList<String> chosen = new ArrayList<String>();
        int skipped = 0;
        for (String member : group.memberList()) {
            if (member.equals(selfIdentityHash)) {
                skipped++;
                continue;
            }
            if (inRoom != null && inRoom.contains(member)) {
                skipped++;
                continue;
            }
            if (invited != null && invited.contains(member)) {
                skipped++;
                continue;
            }
            if (chosen.size() >= cap) {
                skipped++;
                continue;
            }
            chosen.add(member);
        }
        return new Plan(chosen, skipped);
    }
}
