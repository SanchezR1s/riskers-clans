package com.cobblegames.clans.membership;

import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.MemberRow;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Pure membership rules (design 8.1, 8.2, 8.3): who may do what, cooldown lengths, successor selection, duration text.
 * No IO, no Minecraft classes, no clock: callers pass DB time (epoch seconds). Unit-tested in MembershipRulesTest.
 */
public final class MembershipRules {
    private MembershipRules() {}

    /** Actor uuid written to the audit log for system decisions. */
    public static final java.util.UUID SYSTEM = new java.util.UUID(0L, 0L);

    public static final int MAX_OFFICERS = 3;
    /** Invitations live 5 minutes (design 8.1), DB time. */
    public static final long INVITE_TTL_S = 300L;
    /** A join request stays open 7 days. */
    public static final long REQUEST_TTL_S = 7L * 86_400L;
    /** After leaving a clan the player cannot join another for 3 days. */
    public static final long LEAVE_COOLDOWN_S = 3L * 86_400L;
    /** A kicked player cannot be re-invited (nor request) to the same clan for 7 days. */
    public static final long KICK_REINVITE_S = 7L * 86_400L;
    /** Per-clan cooldown between leader transfers (anti rank-laundering). */
    public static final long LEADER_XFER_COOLDOWN_S = 7L * 86_400L;
    /** The leader's /clan disolver executes after 72 h unless an officer or the leader cancels. */
    public static final long DISBAND_DELAY_S = 72L * 3_600L;
    /** Leader not seen for 21 days: hand-over to the oldest eligible officer. */
    public static final long INACTIVE_LEADER_S = 21L * 86_400L;
    /** An officer must have been in the clan 14 days to inherit the leadership automatically. */
    public static final long OFFICER_ELIGIBLE_S = 14L * 86_400L;
    /** The former leader may take the clan back within 7 days of an automatic hand-over. */
    public static final long RECLAIM_WINDOW_S = 7L * 86_400L;
    /** Disbanded clans keep name and tag reserved 30 days. */
    public static final long NAME_RESERVATION_S = 30L * 86_400L;
    /** Owner ruling 10-24 (round 4): NO cooldown to found a clan after disbanding one. 0 = the CREATE_AFTER_DISBAND cooldown row is never written. */
    public static final long CREATE_AFTER_DISBAND_S = 0L;
    /** name_key/tag_key of a DISBANDED clan past the reservation window become this prefix + id, freeing the UNIQUE keys. */
    public static final String RELEASED_KEY_PREFIX = "~";
    public static final int MOTTO_MAX = 48;
    public static final int REQUEST_MESSAGE_MAX = 96;

    /** Live rule values (C3), rebuilt from clan_settings by {@link #apply}. The constants above are the defaults. */
    public record Params(int maxOfficers, long inviteTtlS, long requestTtlS, long leaveCooldownS, long kickReinviteS, long leaderXferCooldownS,
                         long disbandDelayS, long inactiveLeaderS, long officerEligibleS, long reclaimWindowS, long nameReservationS,
                         long createAfterDisbandS, int mottoMax, int requestMessageMax) {
        public static final Params DEFAULT = new Params(MAX_OFFICERS, INVITE_TTL_S, REQUEST_TTL_S, LEAVE_COOLDOWN_S, KICK_REINVITE_S,
                LEADER_XFER_COOLDOWN_S, DISBAND_DELAY_S, INACTIVE_LEADER_S, OFFICER_ELIGIBLE_S, RECLAIM_WINDOW_S, NAME_RESERVATION_S,
                CREATE_AFTER_DISBAND_S, MOTTO_MAX, REQUEST_MESSAGE_MAX);
    }

    /** Live values only message text needs ({nivel_max}, {semanas_gratis}, {segundos}, {meta_ptc}...). Defaults = the old literals. */
    public record Extra(int maxLevel, long founderWeeks, int confirmSeconds, long goalPtc, int goalMinTypes, long goalPerType) {
        public static final Extra DEFAULT = new Extra(5, 2, 30, 200, 2, 40);
    }

    private static volatile Params live = Params.DEFAULT;
    private static volatile Extra liveExtra = Extra.DEFAULT;

    /** Volatile read, no IO. */
    public static Extra liveExtra() { return liveExtra; }

    /** Volatile read, no IO: safe on any thread. */
    public static Params live() { return live; }

    /** Called by SettingsHolder.publish on every settings change; a missing/invalid key keeps its default. */
    public static void apply(com.cobblegames.clans.config.ClanSettings s) {
        Params d = Params.DEFAULT;
        Extra e = Extra.DEFAULT;
        int levels = e.maxLevel();
        String ls = s.raw().get("levelSlots");
        if (ls != null && !ls.isBlank()) { int n = ls.split(",", -1).length; if (n >= 1 && n <= 50) levels = n; }
        liveExtra = new Extra(levels, pick(s, "founderTaxFreeWeeks", e.founderWeeks(), 1),
                (int) Math.max(5, Math.min(300, pick(s, "confirmSeconds", e.confirmSeconds(), 1))),
                pick(s, "personalGoalPtc", e.goalPtc(), 1), (int) pick(s, "personalGoalMinTypes", e.goalMinTypes(), 1),
                pick(s, "personalGoalPerType", e.goalPerType(), 1));
        live = new Params(
                (int) pick(s, "maxOfficers", d.maxOfficers(), 1), pick(s, "inviteTtlSeconds", d.inviteTtlS(), 1),
                pick(s, "requestTtlDays", d.requestTtlS(), 86_400L), pick(s, "leaveCooldownDays", d.leaveCooldownS(), 86_400L),
                pick(s, "kickReinviteDays", d.kickReinviteS(), 86_400L), pick(s, "leaderXferCooldownDays", d.leaderXferCooldownS(), 86_400L),
                pick(s, "disbandDelayHours", d.disbandDelayS(), 3_600L), pick(s, "inactiveLeaderDays", d.inactiveLeaderS(), 86_400L),
                pick(s, "officerEligibleDays", d.officerEligibleS(), 86_400L), pick(s, "reclaimWindowDays", d.reclaimWindowS(), 86_400L),
                pick(s, "nameReservationDays", d.nameReservationS(), 86_400L), pick(s, "createAfterDisbandHours", d.createAfterDisbandS(), 3_600L),
                (int) Math.min(96, pick(s, "mottoMaxLen", d.mottoMax(), 1)), (int) Math.min(96, pick(s, "requestMessageMaxLen", d.requestMessageMax(), 1)));
    }

    /** Reads {@code key}; {@code unit} converts to seconds (1 = already the stored unit); a row that is not a number keeps {@code def}. */
    private static long pick(com.cobblegames.clans.config.ClanSettings s, String key, long def, long unit) {
        String v = s.raw().get(key);
        if (v == null || v.isBlank()) return def;
        try { return Long.parseLong(v.trim()) * (unit); } catch (NumberFormatException e) { return def; }
    }

    public static boolean canInvite(ClanRole r) { return r == ClanRole.LEADER || r == ClanRole.OFFICER; }
    public static boolean canAnswerRequests(ClanRole r) { return canInvite(r); }
    public static boolean canEditMottoAndRecruiting(ClanRole r) { return r == ClanRole.LEADER || r == ClanRole.OFFICER; }
    public static boolean canCancelDisband(ClanRole r) { return r == ClanRole.LEADER || r == ClanRole.OFFICER; }
    public static boolean canManageRoles(ClanRole r) { return r == ClanRole.LEADER; }

    /** Leader kicks officers and members; officer kicks members only; nobody kicks the leader. */
    public static boolean canKick(ClanRole actor, ClanRole target) {
        if (target == ClanRole.LEADER) return false;
        if (actor == ClanRole.LEADER) return true;
        return actor == ClanRole.OFFICER && target == ClanRole.MEMBER;
    }

    /** Can this member leave right now? The leader must transfer (or disband) first. */
    public static boolean canLeave(ClanRole r) { return r != ClanRole.LEADER; }

    public static boolean hasFreeSlot(int memberCount, int slots) { return slots > 0 && memberCount < slots; }

    public static boolean officerSlotFree(int officerCount) { return officerCount < live.maxOfficers(); }

    public static long remaining(long untilTs, long now) { return Math.max(0L, untilTs - now); }

    public static boolean active(long untilTs, long now) { return untilTs > now; }

    public static boolean disbandDue(long requestedAt, long now) { return requestedAt > 0 && now - requestedAt >= live.disbandDelayS(); }

    public static long disbandDueAt(long requestedAt) { return requestedAt + live.disbandDelayS(); }

    /** Does a disband need a second officer's confirmation (bank above the threshold)? */
    public static boolean needsSecondOfficer(long bankTotal, long threshold) { return threshold >= 0 && bankTotal > threshold; }

    /**
     * Same, for a clan with {@code memberCount} members (leader included). A clan where the leader is alone never needs it:
     * nobody else's money is at stake and nobody could give the confirmation (10-31: the solo clan "sky" waited forever).
     * Counted by members, not officers, so a leader cannot skip the check by demoting every officer.
     */
    public static boolean needsSecondOfficer(long bankTotal, long threshold, int memberCount) {
        return memberCount > 1 && needsSecondOfficer(bankTotal, threshold);
    }

    /** Last time the member was seen on ANY node. lastSeen of the player row (clan_players) wins when newer; joinedAt is the fallback. */
    public static long lastActivity(long memberLastSeen, long playerLastSeen, long joinedAt) {
        long seen = Math.max(memberLastSeen, playerLastSeen);
        return seen > 0 ? seen : joinedAt;
    }

    public static boolean leaderInactive(long lastActivity, long now) {
        return lastActivity > 0 && now - lastActivity >= live.inactiveLeaderS();
    }

    /** Oldest OFFICER (joined at least 14 days ago, tie broken by uuid). NEVER a plain member (design 8.3). */
    public static Optional<MemberRow> successor(List<MemberRow> members, long now) {
        return members.stream()
                .filter(m -> m.role() == ClanRole.OFFICER)
                .filter(m -> m.joinedAt() > 0 && now - m.joinedAt() >= live.officerEligibleS())
                .min(Comparator.comparingLong(MemberRow::joinedAt).thenComparing(m -> m.uuid().toString()));
    }

    /** True while the former leader may still reclaim a clan handed over automatically at {@code transferAt}. */
    public static boolean canReclaim(long transferAt, long now) {
        return transferAt > 0 && now >= transferAt && now - transferAt <= live.reclaimWindowS();
    }

    /** Role an outgoing leader keeps after a transfer: officer when a seat is free, else member. */
    public static ClanRole roleAfterStepDown(int officersAfterPromotion) {
        return officersAfterPromotion < live.maxOfficers() ? ClanRole.OFFICER : ClanRole.MEMBER;
    }

    /** Terse Spanish duration (unit words come from the catalogue, see MembershipMessages#durationShort). */
    public static String formatDuration(long seconds) { return MembershipMessages.durationShort(seconds); }

    /** Detail strings are "subkey" or "subkey:arg"; helpers keep the encoding in one place. */
    public static String detail(String sub, long arg) { return sub + ":" + arg; }

    public static String detailSub(String detail) {
        if (detail == null) return "";
        int i = detail.indexOf(':');
        return i < 0 ? detail : detail.substring(0, i);
    }

    public static String detailArg(String detail) {
        if (detail == null) return "";
        int i = detail.indexOf(':');
        return i < 0 ? "" : detail.substring(i + 1);
    }
}
