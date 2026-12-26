package com.sidle.protocol.test;

import static com.sidle.protocol.test.Harness.assertEquals;
import static com.sidle.protocol.test.Harness.assertFalse;
import static com.sidle.protocol.test.Harness.assertThrows;
import static com.sidle.protocol.test.Harness.assertTrue;
import static com.sidle.protocol.test.Harness.test;

import com.sidle.protocol.core.AffinityGroup;
import com.sidle.protocol.core.BulkInvite;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * A saved selection of people, and the one thing it turns into: invitations.
 *
 * <p>There is no wire format here, and the tests say so: a group is local state whose only effect is an
 * ordinary one-to-one invite per member. What can go wrong is arithmetic -- a duplicate member, a full
 * group, a name that a list row could not show -- so that is what is tested. The bulk invite is tested for
 * the two ways it could become a broadcast: inviting the same person twice, and inviting far more people
 * than a room should hold.
 */
public final class AffinityGroupTests {

    private static final String SELF = hash(1);

    private AffinityGroupTests() {
    }

    public static void register() {
        test("A group keeps its name, members and id", () -> aGroupKeepsItsNameMembersAndId());
        test("Adding the same member twice changes nothing", () -> addingTheSameMemberTwiceChangesNothing());
        test("A name that cannot be shown is refused", () -> aNameThatCannotBeShownIsRefused());
        test("A member is a lowercase identity hash", () -> aMemberIsALowercaseIdentityHash());
        test("A group holds at most thirty-two people", () -> aGroupHoldsAtMostThirtyTwoPeople());
        test("A group can be taken without this phone", () -> aGroupCanBeTakenWithoutThisPhone());
        test("Renaming keeps the id and the members", () -> renamingKeepsTheIdAndTheMembers());
        test("A plan invites everybody in order except the ones already there", () -> aPlanInvitesEverybodyInOrderExceptTheOnesAlreadyThere());
        test("The ceiling is twenty and the plan says what's left out", () -> theCeilingIsTwentyAndThePlanSaysWhatsLeftOut());
        test("A plan refuses an empty group rather than planning nothing quietly", () -> aPlanRefusesNothingRatherThanPlanningNothing());
    }

    private static void aGroupKeepsItsNameMembersAndId() {
        AffinityGroup group = AffinityGroup.create(id(1), "  Tea people  ",
                asList(hash(2), hash(3), hash(2)), 1_000L);
        assertEquals(id(1), group.id());
        assertEquals("Tea people", group.name());
        assertEquals(2, group.size());
        assertEquals(hash(2), group.memberList().get(0));
        assertEquals(1_000L, group.createdAtMillis());
        assertTrue(group.contains(hash(3)));
        assertFalse(group.equals(AffinityGroup.create(id(2), "Tea people",
                Collections.<String>emptyList(), 1_000L)));
    }

    private static void addingTheSameMemberTwiceChangesNothing() {
        AffinityGroup group = AffinityGroup.create(id(3), "Friends",
                asList(hash(4)), 1_000L);
        AffinityGroup again = group.withMember(hash(4));
        assertEquals(1, again.size());
        assertEquals(group, again);
    }

    private static void aNameThatCannotBeShownIsRefused() {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(4), "  ", Collections.<String>emptyList(), 1_000L);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(4), "a|b", Collections.<String>emptyList(), 1_000L);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(4), "line\nbreak", Collections.<String>emptyList(), 1_000L);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(4), repeat('n', 33),
                        Collections.<String>emptyList(), 1_000L);
            }
        });
    }

    private static void aMemberIsALowercaseIdentityHash() {
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(5), "Friends", asList("abc"), 1_000L);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create(id(5), "Friends",
                        asList(hash(6).replace('0', 'a').toUpperCase()), 1_000L);
            }
        });
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                AffinityGroup.create("not-an-id", "Friends", Collections.<String>emptyList(), 1_000L);
            }
        });
    }

    private static void aGroupHoldsAtMostThirtyTwoPeople() {
        ArrayList<String> members = new ArrayList<String>();
        for (int i = 0; i < AffinityGroup.MAX_MEMBERS; i++) {
            members.add(hash(100 + i));
        }
        AffinityGroup full = AffinityGroup.create(id(6), "Crowd", members, 1_000L);
        assertEquals(AffinityGroup.MAX_MEMBERS, full.size());
        assertThrows(IllegalArgumentException.class, new Harness.CheckedRunnable() {
            public void run() {
                full.withMember(hash(999));
            }
        });
        assertEquals(AffinityGroup.MAX_MEMBERS, full.withMember(hash(100)).size());
    }

    private static void aGroupCanBeTakenWithoutThisPhone() {
        AffinityGroup group = AffinityGroup.create(id(7), "Friends",
                asList(SELF, hash(8)), 1_000L);
        AffinityGroup others = group.without(SELF);
        assertEquals(1, others.size());
        assertFalse(others.contains(SELF));
        assertEquals(2, group.size(), "the original is unchanged");
    }

    private static void renamingKeepsTheIdAndTheMembers() {
        AffinityGroup group = AffinityGroup.create(id(8), "Friends", asList(hash(9)), 1_000L);
        AffinityGroup renamed = group.renamed("Climbing");
        assertEquals(id(8), renamed.id());
        assertEquals("Climbing", renamed.name());
        assertEquals(group.memberList(), renamed.memberList());
    }

    private static void aPlanInvitesEverybodyInOrderExceptTheOnesAlreadyThere() {
        AffinityGroup group = AffinityGroup.create(id(9), "Friends",
                asList(SELF, hash(10), hash(11), hash(12), hash(13)), 1_000L);
        Set<String> invited = new HashSet<String>();
        invited.add(hash(11));
        Set<String> inRoom = new HashSet<String>();
        inRoom.add(hash(13));
        BulkInvite.Plan plan = BulkInvite.plan(group, inRoom, invited, SELF,
                BulkInvite.MAX_INVITES);
        assertEquals(2, plan.size());
        assertEquals(hash(10), plan.invitees().get(0));
        assertEquals(hash(12), plan.invitees().get(1));
        assertEquals(3, plan.skipped());
        assertFalse(plan.isEmpty());
    }

    private static void theCeilingIsTwentyAndThePlanSaysWhatsLeftOut() {
        ArrayList<String> members = new ArrayList<String>();
        for (int i = 0; i < AffinityGroup.MAX_MEMBERS; i++) {
            members.add(hash(200 + i));
        }
        AffinityGroup group = AffinityGroup.create(id(10), "Big", members, 1_000L);
        BulkInvite.Plan plan = BulkInvite.plan(group, null, null, SELF, 100);
        assertEquals(BulkInvite.MAX_INVITES, plan.size());
        assertEquals(AffinityGroup.MAX_MEMBERS - BulkInvite.MAX_INVITES, plan.skipped());
        BulkInvite.Plan small = BulkInvite.plan(group, null, null, SELF, 3);
        assertEquals(3, small.size());
        assertEquals(hash(200), small.invitees().get(0));
    }

    private static void aPlanRefusesNothingRatherThanPlanningNothing() {
        AffinityGroup empty = AffinityGroup.create(id(11), "Nobody",
                Collections.<String>emptyList(), 1_000L);
        BulkInvite.Plan plan = BulkInvite.plan(empty, null, null, SELF, 5);
        assertTrue(plan.isEmpty());
        assertEquals(0, plan.size());
        assertEquals(Collections.<String>emptyList(), plan.invitees());
        assertThrows(NullPointerException.class, new Harness.CheckedRunnable() {
            public void run() {
                BulkInvite.plan(null, null, null, SELF, 5);
            }
        });
    }

    private static List<String> asList(String... values) {
        ArrayList<String> list = new ArrayList<String>();
        Collections.addAll(list, values);
        return list;
    }

    private static String hash(int value) {
        return String.format("%064x", Integer.valueOf(value));
    }

    private static String id(int value) {
        return String.format("%032x", Integer.valueOf(value));
    }

    private static String repeat(char c, int count) {
        StringBuilder out = new StringBuilder(count);
        for (int i = 0; i < count; i++) {
            out.append(c);
        }
        return out.toString();
    }
}
