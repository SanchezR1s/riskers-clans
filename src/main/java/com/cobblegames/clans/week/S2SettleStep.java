package com.cobblegames.clans.week;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.store.Daos;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * S2 Liquidar: member eligibility flags, clan score, provisional division (per-clan batches) and then, in the final transaction, the ranking of all
 * clans per division (merge when under 4 clans), rank positions, consecutive-win counters and the rival result. Only clans that were ACTIVE or GRACE
 * take part (FROZEN clans earn nothing, design 6.2). Ties: older clan first (reachedAtTs = createdAt; the exact moment a score was reached is not
 * stored). The opening snapshot size (written by S6 of the previous week) is preserved: the tax uses it.
 */
final class S2SettleStep extends AbstractStep {
    private final WeekCalendar calendar;

    S2SettleStep(Daos daos, WeekCalendar calendar) {
        super(daos);
        this.calendar = calendar;
    }

    @Override public CloseStep step() { return CloseStep.S2_SETTLE; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        List<Long> ids = new ArrayList<>();
        for (ClanRow r : daos.clans().allLive(tx)) {
            if (r.state() == ClanState.ACTIVE || r.state() == ClanState.GRACE) ids.add(r.id());
        }
        ids.sort(Long::compare);
        return ids;
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        ClanSettings s = c.settings().get();
        int w = c.weekId();
        long start = calendar.startOf(w);
        long end = calendar.endOf(w);
        for (Long id : batch) settleClan(tx, s, w, start, end, id);
    }

    private void settleClan(Tx tx, ClanSettings s, int w, long start, long end, long id) throws SQLException {
        // 0.1.6: the clan row lock comes first (lock order clan -> week rows) so a live-XP reconcile cannot interleave with this read-modify-write
        Optional<ClanRow> oc = daos.clans().lockById(tx, id);
        if (oc.isEmpty()) return;
        ClanRow clan = oc.get();
        if (clan.state() != ClanState.ACTIVE && clan.state() != ClanState.GRACE) return;
        Map<UUID, MemberRow> members = new HashMap<>();
        for (MemberRow m : daos.members().byClan(tx, id)) members.put(m.uuid(), m);

        List<Long> qualifiedPoints = new ArrayList<>();
        long ptcXp = 0;
        JsonObject ptcMembers = new JsonObject();
        for (MemberWeekRow r : daos.weeks().members(tx, id, w)) {
            MemberRow m = members.get(r.uuid());
            Map<MissionType, Long> byType = WeekJson.byType(r.pointsByTypeJson());
            boolean goal = Eligibility.personalGoalMet(byType, s);
            boolean qualified = false;
            if (m != null) {
                PlayerRow pr = daos.players().byUuid(tx, r.uuid()).orElse(null);
                long playtime = Math.max(pr == null ? 0L : pr.playtimeS(), m.playtimeS());
                boolean online = pr == null ? m.onlineMode() : pr.onlineMode();
                Eligibility.Inputs in = new Eligibility.Inputs(playtime, Math.max(0L, end - m.joinedAt()), m.joinedAt() <= start, byType, online);
                qualified = Eligibility.qualified(in, s);
            }
            if (r.quotaMet() != goal || r.eligible() != qualified) {
                daos.weeks().upsertMemberWeek(tx, new MemberWeekRow(r.clanId(), r.weekId(), r.uuid(), r.points(), r.pointsByTypeJson(), goal, qualified));
            }
            long closeValue = 0L;
            if (qualified) {
                qualifiedPoints.add(r.points());
                closeValue = Math.min(r.points(), com.cobblegames.clans.config.LiveRules.get().rankMemberCap());
                ptcXp += closeValue;
            }
            ptcMembers.addProperty(r.uuid().toString(), closeValue);
        }
        double score = RankingMath.score(qualifiedPoints);
        List<MissionRow> missions = daos.weeks().missions(tx, id, w);
        XpMath.MissionTally tally = XpMath.tally(missions);
        int prevWins = daos.weeks().clanWeek(tx, calendar.previous(w), id)
                .map(p -> WeekJson.getInt(WeekJson.obj(p.resultJson()), "consecWins", 0)).orElse(0);
        Optional<ClanWeekRow> existing = daos.weeks().clanWeek(tx, w, id);
        int snapshotN = existing.map(ClanWeekRow::memberSnapshotN).filter(n -> n > 0).orElse(members.size());
        Division division = RankingMath.effectiveDivision(clan.level(), prevWins);

        JsonObject json = existing.map(e -> WeekJson.obj(e.resultJson())).orElseGet(JsonObject::new);
        json.addProperty("qualified", qualifiedPoints.size());
        json.addProperty("members", members.size());
        json.addProperty("ptcXp", ptcXp);
        json.add("ptcMembers", ptcMembers);   // 0.1.6: per-member close value, read by S3 to net the live credit (0.1.5 ignores the key)
        json.addProperty("missionsDone", tally.done());
        json.addProperty("missionsTotal", tally.total());
        json.addProperty("requiredDone", tally.requiredDone());
        json.addProperty("requiredTotal", tally.requiredTotal());
        json.addProperty("prevWins", prevWins);
        json.addProperty("level", clan.level());
        daos.weeks().upsertClanWeek(tx, new ClanWeekRow(w, id, division, snapshotN, existing.map(ClanWeekRow::taxDue).orElse(0L), score,
                0, existing.map(ClanWeekRow::rivalId).orElse(0L), json.toString()));
        stat("clans", 1);
        stat("qualified", qualifiedPoints.size());
    }

    /** Ranking of every settled clan: positions per (merged) division, win counters and the rival result. */
    @Override
    protected void finish(Tx tx, CloseContext c) throws SQLException {
        int w = c.weekId();
        List<ClanWeekRow> rows = daos.weeks().clanWeeks(tx, w);
        if (rows.isEmpty()) return;
        List<Long> ids = new ArrayList<>();
        for (ClanWeekRow r : rows) ids.add(r.clanId());
        Map<Long, ClanRow> clans = new HashMap<>();
        for (ClanRow r : daos.clans().byIds(tx, ids)) clans.put(r.id(), r);
        Map<Long, ClanWeekRow> byClan = new HashMap<>();
        List<RankingMath.Entry> entries = new ArrayList<>();
        for (ClanWeekRow r : rows) {
            ClanRow clan = clans.get(r.clanId());
            if (clan == null) continue;
            byClan.put(r.clanId(), r);
            int prevWins = WeekJson.getInt(WeekJson.obj(r.resultJson()), "prevWins", 0);
            entries.add(new RankingMath.Entry(r.clanId(), clan.level(), r.score(), clan.createdAt(), prevWins));
        }
        Map<Division, List<RankingMath.Entry>> ranked = RankingMath.rank(entries);
        for (Map.Entry<Division, List<RankingMath.Entry>> div : ranked.entrySet()) {
            List<RankingMath.Entry> list = div.getValue();
            for (int i = 0; i < list.size(); i++) {
                RankingMath.Entry e = list.get(i);
                ClanWeekRow r = byClan.get(e.clanId());
                int pos = i + 1;
                boolean won = pos == 1 && list.size() >= 2;
                boolean promoted = RankingMath.promoted(e.level(), e.previousWins());
                int consec = won ? (promoted ? 1 : e.previousWins() + 1) : 0;
                boolean rivalWon = false;
                if (r.rivalId() != 0L && byClan.containsKey(r.rivalId())) rivalWon = r.score() > byClan.get(r.rivalId()).score();
                JsonObject json = WeekJson.obj(r.resultJson());
                json.addProperty("divisionSize", list.size());
                json.addProperty("consecWins", consec);
                json.addProperty("promoted", promoted);
                json.addProperty("rivalWon", rivalWon);
                daos.weeks().upsertClanWeek(tx, new ClanWeekRow(w, r.clanId(), div.getKey(), r.memberSnapshotN(), r.taxDue(), r.score(), pos,
                        r.rivalId(), json.toString()));
                daos.clans().touch(tx, r.clanId(), EventKind.CLAN);
                stat("ranked", 1);
            }
        }
    }
}
