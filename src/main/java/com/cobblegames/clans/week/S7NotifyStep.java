package com.cobblegames.clans.week;

import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanWeekRow;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.Notice;
import com.cobblegames.clans.store.Daos;
import com.google.gson.JsonObject;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * S7 Notificar. Writes one login notice per member ("Resumen semanal", shown at the first login after the close, literal text) and, once the last
 * transaction committed, broadcasts the winners per division to the players online on this node. A result_json flag "notified" makes the notices
 * idempotent across re-runs. The broadcast uses the Notifier (server thread, Component, never a section sign) and is skipped in dry runs.
 */
final class S7NotifyStep extends AbstractStep {
    private final WeekCalendar calendar;
    private final List<String> winners = new CopyOnWriteArrayList<>();

    S7NotifyStep(Daos daos, WeekCalendar calendar) {
        super(daos);
        this.calendar = calendar;
    }

    @Override public CloseStep step() { return CloseStep.S7_NOTIFY; }

    @Override
    protected List<Long> targets(Tx tx, CloseContext c) throws SQLException {
        winners.clear();
        List<Long> ids = new ArrayList<>();
        for (ClanWeekRow r : daos.weeks().clanWeeks(tx, c.weekId())) ids.add(r.clanId());
        return ids;
    }

    @Override
    protected void process(Tx tx, CloseContext c, List<Long> batch) throws SQLException {
        int w = c.weekId();
        for (Long id : batch) {
            Optional<ClanWeekRow> ocw = daos.weeks().clanWeek(tx, w, id);
            Optional<ClanRow> oc = daos.clans().byId(tx, id);
            if (ocw.isEmpty() || oc.isEmpty()) continue;
            ClanWeekRow cw = ocw.get();
            ClanRow clan = oc.get();
            JsonObject json = WeekJson.obj(cw.resultJson());
            if (WeekJson.getBool(json, "notified", false)) continue;
            if (cw.rankPos() == 1 && cw.score() > 0) winners.add(MembershipMessages.line("week.winner_entry", "division", divisionName(cw.division()), "clan", clan.name()));
            Map<java.util.UUID, MemberWeekRow> mine = new HashMap<>();
            for (MemberWeekRow m : daos.weeks().members(tx, id, w)) mine.put(m.uuid(), m);
            String head = summary(clan.name(), cw, json);
            for (MemberRow m : daos.members().byClan(tx, id)) {
                MemberWeekRow mw = mine.get(m.uuid());
                String personal = mw == null ? MembershipMessages.line("week.personal_none")
                        : MembershipMessages.line("week.personal", "puntos", mw.points(),
                                "meta", MembershipMessages.word(mw.quotaMet() ? "week.personal_met" : "week.personal_unmet", ""),
                                "cualificacion", MembershipMessages.word(mw.eligible() ? "week.qualified" : "week.unqualified", ""));
                daos.social().addNotice(tx, new Notice(0L, id, m.uuid(),
                        MembershipMessages.line("week.summary_notice", "resumen", head, "personal", personal), tx.now(), 0L));
            }
            JsonObject patch = new JsonObject();
            patch.addProperty("notified", true);
            daos.weeks().mergeResultJson(tx, w, id, patch);   // row-locked merge: never rewrites keys it did not read (0.1.6 liveXp ledger)
            stat("notices", 1);
        }
    }

    @Override
    protected void afterCommit(CloseContext c) {
        if (winners.isEmpty()) return;
        Optional<Notifier> notifier = c.services().find(Notifier.class);
        if (notifier.isEmpty()) return;
        Text line = Text.literal(MembershipMessages.word("week.winners_broadcast", "Clanes: resultados de la semana. Ganadores por division:") + " ").formatted(Formatting.GOLD)
                .append(Text.literal(String.join(" | ", new ArrayList<>(winners))).formatted(Formatting.YELLOW));
        notifier.get().broadcast(line);
    }

    static String divisionName(Division d) { return MembershipMessages.division(d); }

    static String summary(String clanName, ClanWeekRow cw, JsonObject json) {
        int done = WeekJson.getInt(json, "missionsDone", 0);
        int total = WeekJson.getInt(json, "missionsTotal", 0);
        String pos = cw.rankPos() > 0 ? MembershipMessages.line("week.position", "pos", cw.rankPos(), "division", divisionName(cw.division()).toLowerCase(Locale.ROOT))
                : MembershipMessages.line("week.no_position");
        String rival = cw.rivalId() != 0L ? MembershipMessages.word(WeekJson.getBool(json, "rivalWon", false) ? "week.rival_won" : "week.rival_lost", "") : "";
        return MembershipMessages.line("week.summary", "clan", clanName, "puesto", pos, "hechas", done, "total", total, "rival", rival);
    }
}
