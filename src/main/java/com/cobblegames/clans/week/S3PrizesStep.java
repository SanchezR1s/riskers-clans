package com.cobblegames.clans.week;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.store.Daos;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * S3 Premios. Per clan, in ONE transaction under the clan row lock: bank prizes as ledger PRIZE rows (idem_key PRIZE:{clan}:{week}:{slot}, money goes
 * to bank_prize and never to a wallet), XP, streak, the weekly crown effect of the division top 3 and the item prizes (PrizeService, best clans
 * first, bounded by itemWeeklyBudget). The marker clans.xp_applied_week makes the whole clan idempotent: a re-run skips clans already paid, and
 * the unique idem_key is the second line of defence.
 * Slots: 100+n completed mission n; 10 all required missions; 11 personal-goal bonus per qualified member; 21/22/23 ranking 1st/2nd/3rd.
 */
final class S3PrizesStep extends AbstractStep {
    static final UUID NIL = new UUID(0L, 0L);
    static final long DAY_S = 86_400L;

    S3PrizesStep(Daos daos) { super(daos); }

    @Override public CloseStep step() { return CloseStep.S3_PRIZES; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        List<ClanWeekRow> rows = new ArrayList<>(daos.weeks().clanWeeks(tx, c.weekId()));
        // best clans first: they get the item budget before the rest
        rows.sort(Comparator.comparing((ClanWeekRow r) -> r.division()).reversed().thenComparingInt(r -> r.rankPos() <= 0 ? Integer.MAX_VALUE : r.rankPos())
                .thenComparingLong(ClanWeekRow::clanId));
        List<Long> ids = new ArrayList<>();
        for (ClanWeekRow r : rows) ids.add(r.clanId());
        return ids;
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        ClanSettings s = c.settings().get();
        for (Long id : batch) payClan(tx, c, s, id);
    }

    private void payClan(Tx tx, CloseContext c, ClanSettings s, long id) throws SQLException {
        int w = c.weekId();
        Optional<ClanRow> locked = daos.clans().lockById(tx, id);
        if (locked.isEmpty()) return;
        ClanRow clan = locked.get();
        if (clan.xpAppliedWeek() >= w) { stat("alreadyPaid", 1); return; }
        if (clan.state() != ClanState.ACTIVE && clan.state() != ClanState.GRACE) return;
        Optional<ClanWeekRow> ocw = daos.weeks().clanWeek(tx, w, id);
        if (ocw.isEmpty()) return;
        ClanWeekRow cw = ocw.get();
        JsonObject json = WeekJson.obj(cw.resultJson());
        List<MissionRow> missions = daos.weeks().missions(tx, id, w);
        XpMath.MissionTally tally = XpMath.tally(missions);
        int nq = WeekJson.getInt(json, "qualified", 0);
        long ptcXp = WeekJson.getLong(json, "ptcXp", 0L);
        boolean rivalWon = WeekJson.getBool(json, "rivalWon", false);
        int rank = cw.rankPos();
        boolean placed = rank >= 1 && rank <= 3 && cw.score() > 0 && nq > 0;

        long missionPrize = WeekTuning.num(s, WeekTuning.MISSION_PRIZE, 15_000L);
        long allBonus = WeekTuning.num(s, WeekTuning.ALL_MISSIONS_BONUS, 25_000L);
        long goalBonus = WeekTuning.num(s, WeekTuning.GOAL_BONUS_PER_MEMBER, 3_000L);
        long money = 0;
        for (MissionRow m : missions) {
            if (m.target() > 0 && m.progress() >= m.target()) money += credit(tx, clan, w, 100 + m.slot(), missionPrize);
        }
        if (tally.allRequiredDone()) money += credit(tx, clan, w, 10, allBonus);
        if (nq > 0) money += credit(tx, clan, w, 11, goalBonus * nq);
        if (placed) money += credit(tx, clan, w, 20 + rank, rankPrize(s, cw.division(), rank, nq, cw.memberSnapshotN()));

        boolean streakWeek = XpMath.streakWeek(tally);
        int newStreak = streakWeek ? clan.streak() + 1 : 0;
        int best = Math.max(clan.bestStreak(), newStreak);
        // 0.1.6: live-aware. Without a ledger (flag never on) this is exactly weeklyXp; with one, Monday pays total minus what was credited live.
        com.cobblegames.clans.xp.LiveXp.Ledger live = com.cobblegames.clans.xp.LiveXp.parse(json);
        long auditT = live.revoked() ? 0L : com.cobblegames.clans.xp.LiveXpLedger.auditMax(daos, tx, id, w);
        if (!c.dryRun() && (live.effectiveT() > 0 || auditT > 0)) {
            var wk = daos.weeks().week(tx, w);
            if (wk.isPresent() && "OPEN".equals(wk.get().status())) throw new IllegalStateException("la semana " + w + " sigue OPEN con XP en vivo: se sella antes de pagar");
        }
        java.util.Map<String, Long> ptcClose = new java.util.LinkedHashMap<>();
        if (json.has("ptcMembers") && json.get("ptcMembers").isJsonObject()) {
            for (var e : json.getAsJsonObject("ptcMembers").entrySet()) ptcClose.put(e.getKey(), WeekJson.getLong(json.getAsJsonObject("ptcMembers"), e.getKey(), 0L));
        }
        XpMath.Monday mx = XpMath.mondayXp(s, ptcXp, ptcClose, live, auditT, missions, tally, placed ? rank : 0, rivalWon, newStreak);
        long xp = mx.monday();
        if (mx.monday() == 0L && mx.total() < mx.live()) {
            com.cobblegames.clans.ClansMod.LOGGER.warn("[RiskersClans] XP_CLAMP clan {} semana {}: total {} < credito en vivo {}", id, w, mx.total(), mx.live());
            stat("xpClamp", 1);
        }
        String effect = clan.weeklyEffect();
        long effectUntil = clan.weeklyEffectUntil();
        if (placed) {
            effect = crown(rank);
            effectUntil = tx.now() + com.cobblegames.clans.config.LiveRules.get().crownDays() * DAY_S;
        }
        ClanRow updated = WeekClanEdit.afterWeek(clan, money, xp, w, newStreak, best, effect, effectUntil);
        if (!daos.clans().updateIfVersion(tx, updated, clan.version())) {
            throw new IllegalStateException("conflicto de version al pagar premios del clan " + id);
        }
        daos.clans().touch(tx, id, EventKind.BANK);

        int items = 0;
        Optional<PrizeService> prizes = c.services().find(PrizeService.class);
        // The budget is derived from the DB on every clan (a resumed or failed-over S3 must not forget what was already enqueued).
        int itemBudget = prizes.isPresent() && (placed || tally.allRequiredDone()) ? remainingItemBudget(tx, c, w) : 0;
        if (prizes.isPresent() && itemBudget > 0 && (placed || tally.allRequiredDone())) {
            List<MemberWeekRow> eligible = new ArrayList<>();
            for (MemberWeekRow m : daos.weeks().members(tx, id, w)) if (m.eligible()) eligible.add(m);
            eligible.sort(Comparator.comparingLong(MemberWeekRow::points).reversed().thenComparing(m -> m.uuid().toString()));
            if (!eligible.isEmpty()) {
                List<MemberWeekRow> limited = eligible.subList(0, Math.min(eligible.size(), itemBudget));
                items = prizes.get().enqueueInTx(tx, clan, w, limited, placed ? "RANK_" + rank : "MISSIONS");
            }
        }
        Optional<AuditLog> audit = c.services().find(AuditLog.class);
        if (audit.isPresent()) {
            audit.get().appendInTx(tx, ActorKind.SYSTEM, NIL, id, "week_prize",
                    "{\"week\":" + w + ",\"money\":" + money + ",\"xp\":" + xp + ",\"rank\":" + rank + ",\"items\":" + items
                            + (mx.live() > 0 ? ",\"live\":" + mx.live() + ",\"monday\":" + mx.monday() + ",\"total\":" + mx.total() : "") + "}");
        }
        stat("clansPaid", 1);
        stat("xp", xp);
        stat("items", items);
    }

    private int remainingItemBudget(Tx tx, CloseContext c, int week) throws SQLException {
        long max = Math.max(0L, c.settings().get().num(SettingKeys.ITEM_WEEKLY_BUDGET));
        long used = 0L;
        try (java.sql.PreparedStatement ps = tx.conn().prepareStatement("SELECT COUNT(*) FROM clan_prizes WHERE week_id=?")) {
            ps.setInt(1, week);
            try (java.sql.ResultSet rs = ps.executeQuery()) { if (rs.next()) used = rs.getLong(1); }
        }
        return (int) Math.max(0L, Math.min(Integer.MAX_VALUE, max - used));
    }

    private long credit(Tx tx, ClanRow clan, int w, int slot, long amount) throws SQLException {
        if (amount <= 0) return 0L;
        String key = "PRIZE:" + clan.id() + ":" + w + ":" + slot;
        LedgerEntry e = new LedgerEntry(0L, key, key, clan.id(), NIL, LedgerKind.PRIZE, amount, LedgerState.APPLIED, 0, "", w, slot, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, e)) {
            stat("duplicateLedger", 1);
            return 0L;
        }
        stat("money", amount);
        return amount;
    }

    static String crown(int rank) {
        return switch (rank) {
            case 1 -> "CROWN_GOLD";
            case 2 -> "CROWN_SILVER";
            default -> "CROWN_BRONZE";
        };
    }

    /** Ranking prize of a division scaled by min(1, qualified / ceil(N/2)). Pure and public for tests. */
    static long rankPrize(ClanSettings s, Division d, int rank, int qualified, int snapshotN) {
        long[] table = switch (d) {
            case GOLD -> WeekTuning.csv(s, WeekTuning.RANK_PRIZE_GOLD, new long[] {250_000, 150_000, 80_000});
            case SILVER -> WeekTuning.csv(s, WeekTuning.RANK_PRIZE_SILVER, new long[] {180_000, 110_000, 60_000});
            case BRONZE -> WeekTuning.csv(s, WeekTuning.RANK_PRIZE_BRONZE, new long[] {100_000, 60_000, 35_000});
        };
        return Math.round(table[Math.max(0, Math.min(2, rank - 1))] * multiplier(qualified, snapshotN));
    }

    static double multiplier(int qualified, int snapshotN) {
        int need = Math.max(1, (int) Math.ceil(Math.max(1, snapshotN) / 2.0));
        return Math.min(1.0, qualified / (double) need);
    }
}
