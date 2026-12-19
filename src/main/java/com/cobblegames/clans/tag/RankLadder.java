package com.cobblegames.clans.tag;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/** Pure rank pick (C4): the highest rank of the ladder whose LuckPerms group the user inherits. Split out of LuckPermsPortImpl so it is testable without LuckPerms. */
public final class RankLadder {
    private RankLadder() {}

    /** Reserved tierGroups key carrying the ladder (comma separated, lowest first) from the catalogue to the LuckPerms port. */
    public static final String LADDER_KEY = "_ladder";

    public static List<String> ladderOf(Map<String, String> tierGroups, List<String> fallback) {
        String raw = tierGroups == null ? null : tierGroups.get(LADDER_KEY);
        if (raw == null || raw.isBlank()) return fallback;
        return List.of(raw.toLowerCase(Locale.ROOT).split("\s*,\s*"));
    }

    public static Optional<String> pick(Collection<String> groupNamesLower, Map<String, String> tierGroups, List<String> ladder) {
        String best = null;
        int bestIdx = -1;
        for (Map.Entry<String, String> e : tierGroups.entrySet()) {
            String rank = e.getKey();
            if (rank.startsWith("_")) continue;
            if (!groupNamesLower.contains(e.getValue().toLowerCase(Locale.ROOT))) continue;
            int idx = ladder.indexOf(rank);
            if (idx > bestIdx) { bestIdx = idx; best = rank; }
        }
        return Optional.ofNullable(best);
    }
}
