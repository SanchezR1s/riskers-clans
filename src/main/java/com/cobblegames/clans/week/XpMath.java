package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.MissionRow;

import java.util.List;

/** Pure: weekly XP, streak and mission-completion helpers (design 6.6, 7). Level-ups still need the bank payment, so XP only accumulates here. */
public final class XpMath {
    private XpMath() {}

    /** Mission counts split into the set that counts for bonuses/streak (non-optional) and the rest. */
    public record MissionTally(int done, int total, int requiredDone, int requiredTotal) {
        public boolean allRequiredDone() { return requiredTotal > 0 && requiredDone >= requiredTotal; }
    }

    public static MissionTally tally(List<MissionRow> missions) {
        int done = 0, total = 0, rd = 0, rt = 0;
        for (MissionRow m : missions) {
            boolean complete = m.target() > 0 && m.progress() >= m.target();
            total++;
            if (complete) done++;
            if (!m.type().optional) {
                rt++;
                if (complete) rd++;
            }
        }
        return new MissionTally(done, total, rd, rt);
    }

    /** Streak rule: at least 75 % of the required missions (3 of 4, 4 of 5). */
    public static boolean streakWeek(MissionTally t) {
        return t.requiredTotal() > 0 && t.requiredDone() * 100L >= t.requiredTotal() * (long) com.cobblegames.clans.config.LiveRules.get().streakMinDonePct();
    }

    /**
     * XP of one clan-week. ptcXp = sum of min(ptc, 600) of qualified members (1 XP per PtC with the ranking cap); +150 per completed mission; +250 if
     * all required are done; rank 1/2/3 = +600/+400/+250; multiplier +10 % for the rival win and +5 % per streak week (max +20 %).
     */
    public static long weeklyXp(ClanSettings s, long ptcXp, MissionTally t, int rankPos, boolean rivalWon, int streakAfter) {
        long perMission = WeekTuning.num(s, WeekTuning.XP_PER_MISSION, 150);
        long allBonus = WeekTuning.num(s, WeekTuning.XP_ALL_MISSIONS, 250);
        long[] rank = WeekTuning.csv(s, WeekTuning.XP_RANK, new long[] {600, 400, 250});
        long base = Math.max(0, ptcXp) + perMission * t.done() + (t.allRequiredDone() ? allBonus : 0);
        if (rankPos >= 1 && rankPos <= 3) base += rank[rankPos - 1];
        long pct = 100;
        if (rivalWon) pct += WeekTuning.num(s, WeekTuning.XP_RIVAL_PCT, 10);
        pct += Math.min(WeekTuning.num(s, WeekTuning.XP_STREAK_MAX_PCT, 20), WeekTuning.num(s, WeekTuning.XP_STREAK_PCT, 5) * Math.max(0, streakAfter));
        return Math.round(base * (pct / 100.0));
    }

    /** Outcome of the live-aware Monday computation: the full weekly total, what live credit already paid (L) and what the close still adds. */
    public record Monday(long total, long live, long monday) {}

    /**
     * Live-aware weekly XP (0.1.6). {@code ptcClose} = member uuid -> closeValue written by S2 (min(points, cap) when qualified at close, else 0);
     * {@code live} = the ledger; {@code auditT} = highest cumulative t of the XP_LIVE audit rows (second ledger). Components never shrink below what was
     * credited (leavers keep it, mission values are frozen), the multiplier is applied to the whole base exactly as {@link #weeklyXp} does, and Monday
     * pays {@code max(0, total - L)}. With no ledger this returns exactly {@code weeklyXp(...)} and L = 0.
     */
    public static Monday mondayXp(ClanSettings s, long ptcXp, java.util.Map<String, Long> ptcClose, com.cobblegames.clans.xp.LiveXp.Ledger live, long auditT,
                                  List<MissionRow> missions, MissionTally t, int rankPos, boolean rivalWon, int streakAfter) {
        boolean has = !live.revoked() && (live.t() > 0 || auditT > 0 || !live.m().isEmpty() || !live.p().isEmpty());
        if (!has) return new Monday(weeklyXp(s, ptcXp, t, rankPos, rivalWon, streakAfter), 0L, weeklyXp(s, ptcXp, t, rankPos, rivalWon, streakAfter));
        long L = Math.max(live.t(), auditT);
        long perMissionNow = WeekTuning.num(s, WeekTuning.XP_PER_MISSION, 150);
        long allBonus = WeekTuning.num(s, WeekTuning.XP_ALL_MISSIONS, 250);
        long[] rank = WeekTuning.csv(s, WeekTuning.XP_RANK, new long[] {600, 400, 250});
        java.util.Set<String> uuids = new java.util.LinkedHashSet<>(ptcClose.keySet());
        uuids.addAll(live.p().keySet());
        long ptc = 0;
        for (String u : uuids) ptc += Math.max(Math.max(0L, ptcClose.getOrDefault(u, 0L)), live.p().getOrDefault(u, 0L));
        // S2 of a 0.1.5 node (or a close staged before the jar swap) wrote no ptcMembers: fall back to the close total so members without live credit are not underpaid
        if (ptcClose.isEmpty()) ptc = Math.max(Math.max(0L, ptcXp), ptc);
        long missionXp = 0;
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (MissionRow m : missions) {
            if (m.target() > 0 && m.progress() >= m.target()) {
                missionXp += live.m().getOrDefault(m.type().name(), perMissionNow);
                seen.add(m.type().name());
            }
        }
        for (java.util.Map.Entry<String, Long> e : live.m().entrySet()) if (!seen.contains(e.getKey())) missionXp += e.getValue();
        long base = ptc + missionXp + (t.allRequiredDone() ? allBonus : 0);
        if (rankPos >= 1 && rankPos <= 3) base += rank[rankPos - 1];
        long pct = 100;
        if (rivalWon) pct += WeekTuning.num(s, WeekTuning.XP_RIVAL_PCT, 10);
        pct += Math.min(WeekTuning.num(s, WeekTuning.XP_STREAK_MAX_PCT, 20), WeekTuning.num(s, WeekTuning.XP_STREAK_PCT, 5) * Math.max(0, streakAfter));
        long total = Math.round(base * (pct / 100.0));
        return new Monday(total, L, Math.max(0L, total - L));
    }
}
