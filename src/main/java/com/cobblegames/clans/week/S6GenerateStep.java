package com.cobblegames.clans.week;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.mission.MissionSeeding;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.WeekRow;
import com.cobblegames.clans.store.Daos;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * S6 Generar misiones de W+1 y snapshot de apertura. Per clan: the seeded mission set (only when the clan has none for W+1: the flusher may have
 * seeded it already after midnight) and the W+1 clan_week_clan skeleton with the opening member count (the tax of W+1 reads it) and the rival
 * paired from the W ranking (neighbours by score inside the division). Finally the W+1 week row is opened (existing rows keep their opened_at).
 */
final class S6GenerateStep extends AbstractStep {
    private final WeekCalendar calendar;
    private final MissionGenerator generator;
    private final MissionPool pool;
    private Map<Long, Long> rivals = Map.of();

    S6GenerateStep(Daos daos, WeekCalendar calendar, MissionGenerator generator, MissionPool pool) {
        super(daos);
        this.calendar = calendar;
        this.generator = generator;
        this.pool = pool;
    }

    @Override public CloseStep step() { return CloseStep.S6_GENERATE; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        rivals = pairFromRows(daos.weeks().clanWeeks(tx, c.weekId()));
        List<Long> ids = new ArrayList<>();
        for (ClanRow r : daos.clans().allLive(tx)) {
            if (r.state() == ClanState.ACTIVE || r.state() == ClanState.GRACE) ids.add(r.id());
        }
        ids.sort(Long::compare);
        return ids;
    }

    /** Rival pairing for the next week from the settled W rows (neighbours by score in each division). Pure over the rows. */
    static Map<Long, Long> pairFromRows(List<ClanWeekRow> rows) {
        Map<Division, List<ClanWeekRow>> byDiv = new EnumMap<>(Division.class);
        for (ClanWeekRow r : rows) byDiv.computeIfAbsent(r.division(), d -> new ArrayList<>()).add(r);
        Map<Division, List<RankingMath.Entry>> ranked = new EnumMap<>(Division.class);
        for (Map.Entry<Division, List<ClanWeekRow>> e : byDiv.entrySet()) {
            List<ClanWeekRow> list = new ArrayList<>(e.getValue());
            list.sort(Comparator.comparingInt((ClanWeekRow r) -> r.rankPos() <= 0 ? Integer.MAX_VALUE : r.rankPos()).thenComparingLong(ClanWeekRow::clanId));
            List<RankingMath.Entry> entries = new ArrayList<>();
            for (ClanWeekRow r : list) entries.add(new RankingMath.Entry(r.clanId(), 0, r.score(), 0L, 0));
            ranked.put(e.getKey(), entries);
        }
        return RankingMath.pairRivals(ranked);
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        int next = calendar.next(c.weekId());
        Map<Long, ClanWeekRow> prev = new HashMap<>();
        for (ClanWeekRow r : daos.weeks().clanWeeks(tx, c.weekId())) prev.put(r.clanId(), r);
        for (Long id : batch) {
            boolean seeded = MissionSeeding.seed(tx, daos, generator, pool, id, next);
            if (seeded) stat("seeded", 1);
            Optional<ClanWeekRow> existing = daos.weeks().clanWeek(tx, next, id);
            long rival = rivals.getOrDefault(id, 0L);
            if (existing.isPresent() && existing.get().rivalId() == rival && existing.get().memberSnapshotN() > 0) continue;
            ClanRow clan = daos.clans().byId(tx, id).orElse(null);
            if (clan == null) continue;
            int consec = Optional.ofNullable(prev.get(id)).map(p -> WeekJson.getInt(WeekJson.obj(p.resultJson()), "consecWins", 0)).orElse(0);
            int n = existing.map(ClanWeekRow::memberSnapshotN).filter(x -> x > 0).orElse(daos.members().count(tx, id));
            JsonObject json = existing.map(e -> WeekJson.obj(e.resultJson())).orElseGet(JsonObject::new);
            daos.weeks().upsertClanWeek(tx, new ClanWeekRow(next, id, RankingMath.effectiveDivision(clan.level(), consec), n,
                    existing.map(ClanWeekRow::taxDue).orElse(0L), existing.map(ClanWeekRow::score).orElse(0.0),
                    existing.map(ClanWeekRow::rankPos).orElse(0), rival, json.toString()));
            stat("opened", 1);
        }
    }

    @Override
    protected void finish(Tx tx, CloseContext c) throws SQLException {
        int next = calendar.next(c.weekId());
        Optional<WeekRow> cur = daos.weeks().week(tx, next);
        String set = DefaultMissionGenerator.missionSetJson(next, pool);
        if (cur.isEmpty()) {
            daos.weeks().upsertWeek(tx, new WeekRow(next, set, "OPEN", tx.now(), 0L, 0L));
        } else if (!"OPEN".equals(cur.get().status()) || "[]".equals(cur.get().missionSetJson())) {
            WeekRow w = cur.get();
            daos.weeks().upsertWeek(tx, new WeekRow(next, "[]".equals(w.missionSetJson()) ? set : w.missionSetJson(), w.status(),
                    w.openedAt() == 0L ? tx.now() : w.openedAt(), w.closedAt(), w.sealedAt()));
        }
        stat("weekOpened", 1);
    }
}
