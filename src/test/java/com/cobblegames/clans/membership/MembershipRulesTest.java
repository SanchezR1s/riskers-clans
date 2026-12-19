package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MembershipRulesTest {
    private static final long DAY = 86_400L;

    private static MemberRow m(int n, ClanRole role, long joinedAt) {
        return new MemberRow(new UUID(0L, n), 1L, role, joinedAt, 0L, "p" + n, true, 0L);
    }

    @Test
    void kickMatrix() {
        assertTrue(MembershipRules.canKick(ClanRole.LEADER, ClanRole.OFFICER));
        assertTrue(MembershipRules.canKick(ClanRole.LEADER, ClanRole.MEMBER));
        assertTrue(MembershipRules.canKick(ClanRole.OFFICER, ClanRole.MEMBER));
        assertFalse(MembershipRules.canKick(ClanRole.OFFICER, ClanRole.OFFICER));
        assertFalse(MembershipRules.canKick(ClanRole.OFFICER, ClanRole.LEADER));
        assertFalse(MembershipRules.canKick(ClanRole.LEADER, ClanRole.LEADER));
        assertFalse(MembershipRules.canKick(ClanRole.MEMBER, ClanRole.MEMBER));
    }

    @Test
    void roleCapabilities() {
        assertTrue(MembershipRules.canInvite(ClanRole.OFFICER));
        assertFalse(MembershipRules.canInvite(ClanRole.MEMBER));
        assertTrue(MembershipRules.canManageRoles(ClanRole.LEADER));
        assertFalse(MembershipRules.canManageRoles(ClanRole.OFFICER));
        assertTrue(MembershipRules.canCancelDisband(ClanRole.OFFICER));
        assertFalse(MembershipRules.canCancelDisband(ClanRole.MEMBER));
        assertFalse(MembershipRules.canLeave(ClanRole.LEADER));
        assertTrue(MembershipRules.canLeave(ClanRole.OFFICER));
    }

    @Test
    void slotsAndOfficerCap() {
        assertTrue(MembershipRules.hasFreeSlot(9, 10));
        assertFalse(MembershipRules.hasFreeSlot(10, 10));
        assertFalse(MembershipRules.hasFreeSlot(0, 0)); // unknown level slots never admit
        assertTrue(MembershipRules.officerSlotFree(2));
        assertFalse(MembershipRules.officerSlotFree(3));
    }

    @Test
    void designCooldownConstants() {
        assertEquals(3 * DAY, MembershipRules.LEAVE_COOLDOWN_S);
        assertEquals(7 * DAY, MembershipRules.KICK_REINVITE_S);
        assertEquals(7 * DAY, MembershipRules.LEADER_XFER_COOLDOWN_S);
        assertEquals(300L, MembershipRules.INVITE_TTL_S);
        assertEquals(72 * 3600L, MembershipRules.DISBAND_DELAY_S);
        assertEquals(21 * DAY, MembershipRules.INACTIVE_LEADER_S);
    }

    @Test
    void disbandDueAfterExactly72Hours() {
        assertFalse(MembershipRules.disbandDue(0, 10_000_000L));
        assertFalse(MembershipRules.disbandDue(1_000L, 1_000L + 72 * 3600L - 1));
        assertTrue(MembershipRules.disbandDue(1_000L, 1_000L + 72 * 3600L));
        assertEquals(1_000L + 72 * 3600L, MembershipRules.disbandDueAt(1_000L));
    }

    @Test
    void secondOfficerOnlyAboveThreshold() {
        assertFalse(MembershipRules.needsSecondOfficer(100_000L, 100_000L));
        assertTrue(MembershipRules.needsSecondOfficer(100_001L, 100_000L));
    }

    @Test
    void soloLeaderNeverNeedsASecondOfficer() {
        assertFalse(MembershipRules.needsSecondOfficer(162_000L, 100_000L, 1), "10-31 'sky': leader alone, rich bank");
        assertTrue(MembershipRules.needsSecondOfficer(162_000L, 100_000L, 2));
        assertFalse(MembershipRules.needsSecondOfficer(50_000L, 100_000L, 5));
    }

    @Test
    void leaderInactivityBoundaryAndFallbacks() {
        long now = 100 * DAY;
        assertFalse(MembershipRules.leaderInactive(now - 21 * DAY + 1, now));
        assertTrue(MembershipRules.leaderInactive(now - 21 * DAY, now));
        // member.last_seen and clan_players.last_seen: the newest wins; joinedAt is only a fallback
        assertEquals(500L, MembershipRules.lastActivity(100L, 500L, 50L));
        assertEquals(100L, MembershipRules.lastActivity(100L, 0L, 50L));
        assertEquals(50L, MembershipRules.lastActivity(0L, 0L, 50L));
        assertFalse(MembershipRules.leaderInactive(0L, now), "no information at all is never 'inactive'");
    }

    @Test
    void successorIsOldestEligibleOfficerNeverAMember() {
        long now = 100 * DAY;
        List<MemberRow> all = new ArrayList<>();
        all.add(m(1, ClanRole.LEADER, now - 90 * DAY));
        all.add(m(2, ClanRole.MEMBER, now - 80 * DAY));       // oldest of all but a plain member
        all.add(m(3, ClanRole.OFFICER, now - 13 * DAY));      // too new
        all.add(m(4, ClanRole.OFFICER, now - 30 * DAY));
        all.add(m(5, ClanRole.OFFICER, now - 40 * DAY));      // oldest eligible officer
        Optional<MemberRow> s = MembershipRules.successor(all, now);
        assertTrue(s.isPresent());
        assertEquals(new UUID(0L, 5), s.get().uuid());
    }

    @Test
    void noSuccessorWhenNoOfficerIsEligible() {
        long now = 100 * DAY;
        List<MemberRow> all = List.of(m(1, ClanRole.LEADER, now - 90 * DAY), m(2, ClanRole.MEMBER, now - 80 * DAY), m(3, ClanRole.OFFICER, now - 14 * DAY + 1));
        assertTrue(MembershipRules.successor(all, now).isEmpty());
        // exactly 14 days is eligible
        assertTrue(MembershipRules.successor(List.of(m(3, ClanRole.OFFICER, now - 14 * DAY)), now).isPresent());
    }

    @Test
    void successorTieBreaksOnUuid() {
        long now = 100 * DAY;
        List<MemberRow> all = List.of(m(9, ClanRole.OFFICER, now - 30 * DAY), m(2, ClanRole.OFFICER, now - 30 * DAY));
        assertEquals(new UUID(0L, 2), MembershipRules.successor(all, now).orElseThrow().uuid());
    }

    @Test
    void reclaimWindowIsSevenDays() {
        long at = 1_000L;
        assertTrue(MembershipRules.canReclaim(at, at + 7 * DAY));
        assertFalse(MembershipRules.canReclaim(at, at + 7 * DAY + 1));
        assertFalse(MembershipRules.canReclaim(0L, 10L));
        assertFalse(MembershipRules.canReclaim(at, at - 1));
    }

    @Test
    void steppedDownLeaderTakesAFreeOfficerSeatOtherwiseMember() {
        assertEquals(ClanRole.OFFICER, MembershipRules.roleAfterStepDown(2));
        assertEquals(ClanRole.MEMBER, MembershipRules.roleAfterStepDown(3));
    }

    @Test
    void durationsReadInSpanish() {
        assertEquals("30 s", MembershipRules.formatDuration(30));
        assertEquals("5 min", MembershipRules.formatDuration(300));
        assertEquals("1 h 1 min", MembershipRules.formatDuration(3_660));
        assertEquals("3 d", MembershipRules.formatDuration(3 * DAY));
        assertEquals("6 d 23 h", MembershipRules.formatDuration(7 * DAY - 1));
        assertEquals("0 s", MembershipRules.formatDuration(-5));
    }

    @Test
    void detailEncoding() {
        String d = MembershipRules.detail("leave", 259_200L);
        assertEquals("leave", MembershipRules.detailSub(d));
        assertEquals("259200", MembershipRules.detailArg(d));
        assertEquals("closed", MembershipRules.detailSub("closed"));
        assertEquals("", MembershipRules.detailArg("closed"));
        assertEquals("", MembershipRules.detailSub(null));
    }

    @Test
    void remainingNeverNegative() {
        assertEquals(0L, MembershipRules.remaining(5L, 10L));
        assertEquals(5L, MembershipRules.remaining(15L, 10L));
        assertTrue(MembershipRules.active(11L, 10L));
        assertFalse(MembershipRules.active(10L, 10L));
    }

    // ---- directory

    private static ClanView view(long id, String name, int level, int members, int max, ClanState st, Recruiting r) {
        return new ClanView(id, name, TagRender.EMPTY, st, level, 0L, max, members, 0L, 0L, new UUID(0L, id), "L", r, "", 0,
                Division.BRONZE, 0, 0L, List.of(), List.of(), 1L);
    }

    @Test
    void directoryListsOnlyRecruitingClansWithRoomSortedByLevelThenSize() {
        List<ClanView> all = List.of(
                view(1, "Zeta", 2, 5, 15, ClanState.ACTIVE, Recruiting.OPEN),
                view(2, "Alfa", 2, 5, 15, ClanState.ACTIVE, Recruiting.REQUEST),
                view(3, "Beta", 3, 1, 20, ClanState.GRACE, Recruiting.OPEN),
                view(4, "Lleno", 5, 30, 30, ClanState.ACTIVE, Recruiting.OPEN),
                view(5, "Cerrado", 5, 3, 30, ClanState.ACTIVE, Recruiting.CLOSED),
                view(6, "Helado", 5, 3, 30, ClanState.FROZEN, Recruiting.OPEN),
                view(7, "Muerto", 5, 3, 30, ClanState.DISBANDED, Recruiting.OPEN),
                view(8, "Medio", 2, 9, 15, ClanState.ACTIVE, Recruiting.OPEN));
        List<ClanView> out = ClanDirectory.recruiting(all);
        assertEquals(List.of("Beta", "Medio", "Alfa", "Zeta"), out.stream().map(ClanView::name).toList());
    }

    @Test
    void directoryPaging() {
        List<Integer> l = new ArrayList<>();
        for (int i = 0; i < 20; i++) l.add(i);
        assertEquals(3, ClanDirectory.pages(20));
        assertEquals(1, ClanDirectory.pages(0));
        assertEquals(8, ClanDirectory.page(l, 1).size());
        assertEquals(4, ClanDirectory.page(l, 3).size());
        assertEquals(ClanDirectory.page(l, 3), ClanDirectory.page(l, 99), "out of range clamps to the last page");
        assertEquals(1, ClanDirectory.clampPage(20, -4));
    }
}
