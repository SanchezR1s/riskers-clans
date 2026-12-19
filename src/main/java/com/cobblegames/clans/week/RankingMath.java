package com.cobblegames.clans.week;

import com.cobblegames.clans.model.Division;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Pure (design 6.6): score = sum(min(ptc_i, 600)) over QUALIFIED members x 1/sqrt(Nq/10); divisions Bronze(1-2) Silver(3-4) Gold(5+), merge when under 4 clans,
 * forced promotion after 2 wins; rival by nearest previous score.
 */
public final class RankingMath {
    private RankingMath() {}

    public static final long MEMBER_CAP = 600L;
    public static final int MIN_CLANS_PER_DIVISION = 4;
    public static final int WINS_FOR_PROMOTION = 2;

    public record Entry(long clanId, int level, double score, long reachedAtTs, int previousWins) {}

    /** Ranking points of one clan from the PtC of its QUALIFIED members only. */
    public static double score(List<Long> qualifiedMemberPoints) {
        if (qualifiedMemberPoints == null || qualifiedMemberPoints.isEmpty()) return 0.0;
        long sum = 0;
        for (Long p : qualifiedMemberPoints) if (p != null && p > 0) sum += Math.min(p, com.cobblegames.clans.config.LiveRules.get().rankMemberCap());
        double nq = qualifiedMemberPoints.size();
        return sum / Math.sqrt(nq / com.cobblegames.clans.config.LiveRules.get().rankNormalizeN());
    }

    /** Division by level: Bronze 1-2, Silver 3-4, Gold 5+. */
    public static Division baseDivision(int level) {
        return Division.values()[Math.min(Division.values().length - 1, com.cobblegames.clans.config.LiveRules.divisionIndex(level))];
    }

    /** Division after the forced promotion (two consecutive wins push one division up, capped at Gold). */
    public static Division effectiveDivision(int level, int previousWins) {
        Division base = baseDivision(level);
        if (previousWins >= com.cobblegames.clans.config.LiveRules.get().rankWinsForPromotion() && base != Division.GOLD) return Division.values()[base.ordinal() + 1];
        return base;
    }

    /** True when the forced promotion applies, i.e. the effective division is higher than the one the level gives. */
    public static boolean promoted(int level, int previousWins) {
        return effectiveDivision(level, previousWins) != baseDivision(level);
    }

    /**
     * Groups clans by effective division, merges a division with fewer than 4 clans into the superior one (Bronze into Silver, then Silver into Gold;
     * Gold has no superior and stays as it is) and sorts each list: score desc, then earlier reachedAtTs (0 = unknown, last), then clanId.
     * Empty divisions are omitted. The map iterates BRONZE, SILVER, GOLD.
     */
    public static Map<Division, List<Entry>> rank(List<Entry> entries) {
        EnumMap<Division, List<Entry>> groups = new EnumMap<>(Division.class);
        for (Division d : Division.values()) groups.put(d, new ArrayList<>());
        for (Entry e : entries) groups.get(effectiveDivision(e.level(), e.previousWins())).add(e);
        Division[] all = Division.values();
        for (int i = 0; i < all.length - 1; i++) {
            List<Entry> g = groups.get(all[i]);
            if (!g.isEmpty() && g.size() < com.cobblegames.clans.config.LiveRules.get().rankMinClans()) {
                groups.get(all[i + 1]).addAll(g);
                g.clear();
            }
        }
        Comparator<Entry> cmp = Comparator.comparingDouble(Entry::score).reversed()
                .thenComparingLong(e -> e.reachedAtTs() <= 0 ? Long.MAX_VALUE : e.reachedAtTs())
                .thenComparingLong(Entry::clanId);
        Map<Division, List<Entry>> out = new LinkedHashMap<>();
        for (Division d : all) {
            List<Entry> g = groups.get(d);
            if (g.isEmpty()) continue;
            g.sort(cmp);
            out.put(d, List.copyOf(g));
        }
        return out;
    }

    /**
     * Rival pairing for the NEXT week: inside each division, neighbours by previous score are paired (1st with 2nd, 3rd with 4th ...). With an odd
     * count the last clan is paired with the one just above it. The map is symmetric except for that odd one out.
     */
    public static Map<Long, Long> pairRivals(Map<Division, List<Entry>> ranked) {
        Map<Long, Long> out = new LinkedHashMap<>();
        for (List<Entry> list : ranked.values()) {
            int n = list.size();
            for (int i = 0; i + 1 < n; i += 2) {
                out.put(list.get(i).clanId(), list.get(i + 1).clanId());
                out.put(list.get(i + 1).clanId(), list.get(i).clanId());
            }
            if (n % 2 == 1 && n >= 2) out.put(list.get(n - 1).clanId(), list.get(n - 2).clanId());
        }
        return out;
    }
}
