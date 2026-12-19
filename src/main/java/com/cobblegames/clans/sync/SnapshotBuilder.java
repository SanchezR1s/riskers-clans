package com.cobblegames.clans.sync;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.PlayerClanView;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Working set of the sync service: the loaded rows of every live clan, from which an immutable {@link ClanSnapshot} is derived by
 * copy-and-swap. NOT thread-safe by design: only the RiskersClans-DB thread touches an instance (the published snapshot is what other
 * threads read). Free of I/O, so it is unit-tested directly.
 */
public final class SnapshotBuilder {

    /** Everything loaded for one clan. Immutable; equal inputs compare equal, which is how unchanged reloads are detected. */
    public record Loaded(ClanRow row, List<MemberRow> members, List<MissionRow> missions, List<MemberWeekRow> weekMembers) {
        public Loaded {
            members = List.copyOf(members);
            missions = List.copyOf(missions);
            weekMembers = List.copyOf(weekMembers);
        }
        public Loaded withWeekData(List<MissionRow> newMissions, List<MemberWeekRow> newWeekMembers) {
            return new Loaded(row, members, newMissions, newWeekMembers);
        }
    }

    private final Map<Long, Loaded> clans = new HashMap<>();

    public int size() { return clans.size(); }
    public Set<Long> ids() { return Set.copyOf(clans.keySet()); }
    public Loaded get(long id) { return clans.get(id); }

    /** Cached clans.version, or -1 when the clan is not cached. */
    public long versionOf(long id) {
        Loaded l = clans.get(id);
        return l == null ? -1L : l.row().version();
    }

    /**
     * Stores the clan. A row OLDER than the cached one never replaces it (a stale read cannot roll the cache back), but its week data still applies.
     * DISBANDED rows remove the clan.
     * @return true when the working set changed
     */
    public boolean put(Loaded fresh) {
        long id = fresh.row().id();
        if (fresh.row().state() == ClanState.DISBANDED) return clans.remove(id) != null;
        Loaded old = clans.get(id);
        Loaded next = fresh;
        if (old != null && fresh.row().version() < old.row().version()) next = old.withWeekData(fresh.missions(), fresh.weekMembers());
        if (Objects.equals(old, next)) return false;
        clans.put(id, next);
        return true;
    }

    /** Week data only (progress events). @return true when something changed; false also when the clan is not cached. */
    public boolean putWeekData(long id, List<MissionRow> missions, List<MemberWeekRow> weekMembers) {
        Loaded old = clans.get(id);
        if (old == null) return false;
        Loaded next = old.withWeekData(missions, weekMembers);
        if (old.equals(next)) return false;
        clans.put(id, next);
        return true;
    }

    public boolean remove(long id) { return clans.remove(id) != null; }

    public void replaceAll(Map<Long, Loaded> fresh) {
        clans.clear();
        for (Loaded l : fresh.values()) {
            if (l.row().state() != ClanState.DISBANDED) clans.put(l.row().id(), l);
        }
    }

    /**
     * Derives the snapshot.
     * Ranking order: GOLD, then SILVER, then BRONZE (by clan level), inside a division by the provisional live score (descending), then clan id.
     * FROZEN clans are unranked (rankPos 0, absent from the list). ClanView.rankPos is the 1-based position INSIDE the clan's own division.
     */
    private static List<ClanView.MemberView> memberViews(Loaded l, Map<UUID, String> names, double score) {
        Map<UUID, MemberWeekRow> wk = new HashMap<>();
        for (MemberWeekRow w : l.weekMembers()) wk.put(w.uuid(), w);
        List<ClanView.MemberView> out = new ArrayList<>();
        for (MemberRow m : DefaultViewAssembler.ordered(l.members())) {
            MemberWeekRow w = wk.get(m.uuid());
            out.add(new ClanView.MemberView(m.uuid(), names.getOrDefault(m.uuid(), ""), m.role(), m.lastSeen(),
                    w == null ? 0L : w.points(), w != null && w.eligible()));
        }
        return out;
    }

    public ClanSnapshot build(ViewAssembler assembler, ClanSettings settings, long lastSeq, long builtAtMs, boolean stale) {
        Map<Long, Double> scores = new HashMap<>();
        List<Loaded> rankable = new ArrayList<>();
        for (Loaded l : clans.values()) {
            double sc = LiveScore.score(l.weekMembers(), settings);
            scores.put(l.row().id(), sc);
            if (l.row().state() == ClanState.ACTIVE || l.row().state() == ClanState.GRACE) rankable.add(l);
        }
        rankable.sort(Comparator
                .comparing((Loaded l) -> DefaultViewAssembler.divisionOf(l.row().level())).reversed()
                .thenComparing(l -> -scores.get(l.row().id()))
                .thenComparingLong(l -> l.row().id()));
        Map<Long, Integer> rankPos = new HashMap<>();
        Map<Division, Integer> counters = new HashMap<>();
        List<Long> ranking = new ArrayList<>(rankable.size());
        for (Loaded l : rankable) {
            Division d = DefaultViewAssembler.divisionOf(l.row().level());
            int pos = counters.merge(d, 1, Integer::sum);
            rankPos.put(l.row().id(), pos);
            ranking.add(l.row().id());
        }

        Map<Long, ClanView> views = new HashMap<>();
        Map<UUID, PlayerClanView> players = new HashMap<>();
        Map<String, Long> byName = new HashMap<>();
        for (Loaded l : clans.values()) {
            ClanRow row = l.row();
            Map<UUID, String> names = l.members().stream()
                    .filter(m -> m.nameCache() != null && !m.nameCache().isEmpty())
                    .collect(Collectors.toMap(MemberRow::uuid, MemberRow::nameCache, (a, b) -> a));
            ClanView v = assembler.assemble(row, l.members(), l.missions(), rankPos.getOrDefault(row.id(), 0), settings, names);
            v = v.withExtras(memberViews(l, names, scores.getOrDefault(row.id(), 0.0)), scores.getOrDefault(row.id(), 0.0), row.dissolveRequestedAt(), row.unpaidWeeks());
            views.put(row.id(), v);
            byName.put(row.nameKey(), row.id());
            for (PlayerClanView p : assembler.playerViews(row, l.members(), v.tag())) {
                PlayerClanView prev = players.get(p.uuid());
                // a player listed in two clans (a move caught mid-flight) resolves to the NEWER clan version
                if (prev == null || p.clanVersion() >= prev.clanVersion()) players.put(p.uuid(), p);
            }
        }
        return new ClanSnapshot(Map.copyOf(players), Map.copyOf(views), Map.copyOf(byName), List.copyOf(ranking), lastSeq, builtAtMs, stale);
    }
}
