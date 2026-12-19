package com.cobblegames.clans.week;

import com.cobblegames.clans.mission.MissionPool;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Random;

/**
 * Pure and deterministic. The set of TYPES is seeded by hash(weekId) so every clan of the same level class gets the same missions (fair ranking):
 * 1 Gran Meta + 3 specialities, +1 extra at level 4+, plus one optional BONUS mission when the pool launches an optional type. At least one of the
 * three specialities is always-doable. SALVAJES (kill wild) feeds the Gran Meta but is never a speciality ("no cuenta para el set obligatorio").
 * Goal = base x (min(N, 20) / 10)^0.8 with N = active members of the last 14 days, minimum 5.
 */
public final class DefaultMissionGenerator implements MissionGenerator {
    public static final int MIN_ACTIVE = 5;
    public static final int MAX_ACTIVE = 20;

    @Override
    public List<MissionRow> generate(int weekId, ClanRow clan, int activeMembers, MissionPool pool) {
        MissionPool.Generator g = pool.generator();
        double scale = scale(activeMembers, g);
        List<MissionRow> rows = new ArrayList<>();
        int slot = 0;
        Optional<MissionPool.Def> gm = pool.def(MissionType.GRAN_META);
        if (gm.isEmpty() || !gm.get().launchEnabled()) return List.of();
        rows.add(row(clan.id(), weekId, slot++, gm.get(), scale));
        List<MissionPool.Def> order = orderedSpecialities(weekId, pool);
        int specialities = Math.min(g.specialities(), order.size());
        for (int i = 0; i < specialities; i++) rows.add(row(clan.id(), weekId, slot++, order.get(i), scale));
        if (clan.level() >= com.cobblegames.clans.config.LiveRules.get().extraMissionFromLevel() && order.size() > specialities) rows.add(row(clan.id(), weekId, slot++, order.get(specialities), scale));
        for (MissionPool.Def bonus : bonusMissions(weekId, pool)) rows.add(row(clan.id(), weekId, slot++, bonus, scale));
        return rows;
    }

    @Override
    public Optional<MissionRow> replacementFor(int weekId, MissionRow stale, MissionPool pool) {
        List<MissionPool.Def> candidates = new ArrayList<>();
        for (MissionPool.Def d : pool.enabled()) {
            if (d.alwaysDoable() && d.isSpeciality() && d.type() != stale.type()) candidates.add(d);
        }
        if (candidates.isEmpty()) return Optional.empty();
        candidates.sort(Comparator.comparingInt(d -> d.type().ordinal()));
        int idx = (int) Math.floorMod(mix(weekId * 31L + stale.slot()), (long) candidates.size());
        MissionPool.Def pick = candidates.get(idx);
        double ratio = 1.0;
        Optional<MissionPool.Def> old = pool.def(stale.type());
        if (old.isPresent() && old.get().baseTarget() > 0) ratio = stale.target() / (double) old.get().baseTarget();
        long target = Math.max(1L, Math.round(pick.baseTarget() * ratio));
        return Optional.of(new MissionRow(stale.clanId(), weekId, stale.slot(), pick.type(), target, 0L, pick.pointsPerEvent()));
    }

    // ------------------------------------------------------------------ pure helpers (unit tested)

    /** (min(max(N,5),20)/10)^0.8 */
    public static double scale(int activeMembers) { return scale(activeMembers, MissionPool.Generator.DEFAULT); }

    public static double scale(int activeMembers, MissionPool.Generator g) {
        int n = Math.max(g.minActive(), Math.min(g.maxActive(), activeMembers));
        return Math.pow(n / g.scaleDivisor(), g.scaleExponent());
    }

    public static long target(long baseTarget, double scale) { return Math.max(1L, Math.round(baseTarget * scale)); }

    static boolean isSpecialityType(MissionType t) {
        return t != MissionType.GRAN_META && t != MissionType.SALVAJES && !t.optional;
    }

    /** The seeded order of speciality types: the first three are the specialities, the fourth is the level 4+ extra. */
    public static List<MissionPool.Def> orderedSpecialities(int weekId, MissionPool pool) {
        List<MissionPool.Def> list = new ArrayList<>();
        for (MissionPool.Def d : pool.enabled()) if (d.isSpeciality()) list.add(d);
        list.sort(Comparator.comparingInt(d -> d.type().ordinal()));
        Collections.shuffle(list, new Random(mix(weekId)));
        int first = Math.min(pool.generator().specialities(), list.size());
        boolean hasDoable = false;
        for (int i = 0; i < first; i++) if (list.get(i).alwaysDoable()) hasDoable = true;
        if (!hasDoable && first > 0) {
            for (int j = first; j < list.size(); j++) {
                if (list.get(j).alwaysDoable()) {
                    Collections.swap(list, first - 1, j);
                    break;
                }
            }
        }
        return List.copyOf(list);
    }

    /** One optional bonus mission (does not count for the all-missions bonus nor the streak), seeded too. */
    public static Optional<MissionPool.Def> bonusMission(int weekId, MissionPool pool) {
        List<MissionPool.Def> all = bonusMissions(weekId, pool);
        return all.isEmpty() ? Optional.empty() : Optional.of(all.get(0));
    }

    /** The first generator.bonusMissions entries of the seeded bonus order (default 1 = the old single bonus). */
    public static List<MissionPool.Def> bonusMissions(int weekId, MissionPool pool) {
        List<MissionPool.Def> list = new ArrayList<>();
        for (MissionPool.Def d : pool.enabled()) if (d.type().optional && !d.isSpeciality()) list.add(d);
        if (list.isEmpty()) return List.of();
        list.sort(Comparator.comparingInt(d -> d.type().ordinal()));
        Collections.shuffle(list, new Random(mix(weekId) ^ 0x5DEECE66DL));
        return List.copyOf(list.subList(0, Math.min(pool.generator().bonusMissions(), list.size())));
    }

    /** Compact description of the week's set for clan_weeks.mission_set. */
    public static String missionSetJson(int weekId, MissionPool pool) {
        List<MissionPool.Def> order = orderedSpecialities(weekId, pool);
        StringBuilder sb = new StringBuilder("{\"week\":").append(weekId).append(",\"specialities\":[");
        int sp = pool.generator().specialities();
        for (int i = 0; i < Math.min(sp, order.size()); i++) sb.append(i == 0 ? "" : ",").append('"').append(order.get(i).type().name()).append('"');
        sb.append("],\"extra\":\"").append(order.size() > sp ? order.get(sp).type().name() : "").append("\",\"bonus\":\"")
                .append(bonusMission(weekId, pool).map(d -> d.type().name()).orElse("")).append("\"}");
        return sb.toString();
    }

    private static MissionRow row(long clanId, int weekId, int slot, MissionPool.Def d, double scale) {
        return new MissionRow(clanId, weekId, slot, d.type(), target(d.baseTarget(), scale), 0L, d.pointsPerEvent());
    }

    static long mix(long x) {
        long z = x * 0x9E3779B97F4A7C15L + 0x632BE59BD9B4E019L;
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }
}
