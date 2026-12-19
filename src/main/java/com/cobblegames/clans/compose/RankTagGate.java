package com.cobblegames.clans.compose;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.tag.RankLadder;
import com.google.gson.JsonElement;
import com.google.gson.JsonParser;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;

/**
 * Owner 10-26: the clan tag next to a player's NAME (Carbon nickname, TAB tablist and nametag placeholders) is a paid-rank perk. Keeps one
 * boolean per online player: does he inherit a group of {@code clan_settings.tierGroups} (the aprendiz..titan ladder)? Filled by an async
 * LuckPerms read on join and on every {@link #recheckAll} (online users come from LuckPerms memory, never storage), so {@link #allows} is a
 * map lookup that is safe from any thread (TAB, Carbon, composer). Unknown = not allowed. Kill switch: {@code tagNeedsRank false} = everyone.
 * Clan menus, /clan info and the tag editor are not affected.
 */
public final class RankTagGate {
    private final LuckPermsPort lp;
    private final SettingsHolder settings;
    private final Supplier<List<String>> ladder;
    /** online players; value = has a paid rank (false until the first LuckPerms answer) */
    private final Map<UUID, Boolean> paid = new ConcurrentHashMap<>();
    private final List<Runnable> listeners = new CopyOnWriteArrayList<>();
    private volatile String groupsRaw;
    private volatile java.util.concurrent.ScheduledExecutorService ex;
    private volatile com.cobblegames.clans.util.Periodic task;
    private volatile Map<String, String> groups = Map.of();

    public RankTagGate(LuckPermsPort lp, SettingsHolder settings, Supplier<List<String>> ladder) {
        this.lp = lp;
        this.settings = settings;
        this.ladder = ladder;
    }

    /** Periodic recheck on a private daemon thread (the LuckPerms reads themselves are async; this thread only starts them). */
    public void start() {
        if (ex != null) return;
        var e = java.util.concurrent.Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "RiskersClans-RankGate");
            t.setDaemon(true);
            return t;
        });
        ex = e;
        java.util.function.LongSupplier period = () -> com.cobblegames.clans.config.Tuning.current().ms(com.cobblegames.clans.config.Tuning.RANK_GATE_REFRESH);
        task = new com.cobblegames.clans.util.Periodic(e, this::recheckAll, period, 10_000L, 3_600_000L).start(period.getAsLong());
    }

    public void stop() {
        var t = task;
        if (t != null) t.stop();
        var e = ex;
        if (e != null) e.shutdownNow();
        paid.clear();
    }

    /** Called (on a LuckPerms or gate thread) whenever a player's answer changed. */
    public void addListener(Runnable r) { listeners.add(r); }

    public boolean allows(UUID u) {
        if (u == null) return false;
        if (!settings.get().bool(SettingKeys.TAG_NEEDS_RANK)) return true;
        return Boolean.TRUE.equals(paid.get(u));
    }

    /** Server thread: O(1); the LuckPerms read completes on LuckPerms' own executor (or at once for a loaded user). */
    public void onJoin(UUID u) {
        if (u == null) return;
        paid.putIfAbsent(u, Boolean.FALSE);
        check(u);
    }

    public void onQuit(UUID u) {
        if (u != null) paid.remove(u);
    }

    /** Periodic pass: a rank bought or lost while online shows up within one period. */
    public void recheckAll() {
        for (UUID u : paid.keySet()) check(u);
    }

    private void check(UUID u) {
        if (!lp.available()) return;
        try {
            lp.paidRankGroupLoaded(u, tierGroups()).whenComplete((opt, err) -> {
                if (err != null) {
                    ClansMod.LOGGER.debug("[RiskersClans] rango de {} no resuelto: {}", u, err.toString());
                    return;
                }
                boolean now = opt != null && opt.isPresent();
                Boolean before = paid.computeIfPresent(u, (k, v) -> v);   // left meanwhile: do not re-add
                if (before == null || before == now) return;
                if (paid.replace(u, before, now)) fire();
            });
        } catch (Throwable t) {
            ClansMod.LOGGER.debug("[RiskersClans] rango de {} no resuelto: {}", u, t.toString());
        }
    }

    private void fire() {
        for (Runnable r : listeners) {
            try {
                r.run();
            } catch (Throwable ignored) { /* one bad listener never blocks the others */ }
        }
    }

    /** clan_settings.tierGroups parsed like DefaultTierResolver does (same ladder from tag_catalog.json). */
    Map<String, String> tierGroups() {
        String raw = settings.get().str(SettingKeys.TIER_GROUPS);
        List<String> l = ladder.get();
        String lad = l == null ? "" : String.join(",", l);
        String key = raw + "\n" + lad;
        if (key.equals(groupsRaw)) return groups;
        Map<String, String> m = new HashMap<>();
        try {
            JsonElement el = JsonParser.parseString(raw == null || raw.isBlank() ? "{}" : raw);
            if (el.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonPrimitive()) m.put(e.getKey().toLowerCase(Locale.ROOT), e.getValue().getAsString());
                }
            }
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] clan_settings.tierGroups no es JSON valido: {}", e.getMessage());
        }
        if (!lad.isEmpty()) m.put(RankLadder.LADDER_KEY, lad);
        groups = Map.copyOf(m);
        groupsRaw = key;
        return groups;
    }

    /** Diagnostics: online players known to have a paid rank. */
    public long paidOnline() { return paid.values().stream().filter(Boolean::booleanValue).count(); }

    Optional<Boolean> known(UUID u) { return Optional.ofNullable(paid.get(u)); }
}
