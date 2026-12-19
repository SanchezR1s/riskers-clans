package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.peer.LuckPermsPort;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SyncService;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Resolves the leader's effective tier in ONE place (design 5.3): a FULL node worker, every 10 min and when the leader joins, via
 * LuckPermsPort (offline load, async). Everything runs on the DB thread or on LuckPerms own executor; no future is ever awaited.
 * Writes leader_tier, tier_grace_until, selected_by_rank and tag_render only when the result changed (version bump + TAG event).
 * Display nodes never construct a LuckPerms port: they read the stored result.
 */
public final class DefaultTierResolver implements TierResolver {
    private static final long RANK_CACHE_MS = 20 * 60_000L;
    private static final long JOIN_DEBOUNCE_MS = 60_000L;

    private record CachedRank(TierMath.RankInfo rank, long atMs) {}

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final TagCatalog catalog;
    private final LuckPermsPort lp;
    private final SyncService sync;
    private final AuditLog audit;

    private final Map<UUID, CachedRank> rankCache = new ConcurrentHashMap<>();
    private final Map<Long, Integer> leaderTierByClan = new ConcurrentHashMap<>();
    private final Map<Long, Long> lastJoinResolve = new ConcurrentHashMap<>();
    private volatile String tierGroupsRaw = null;
    private volatile Map<String, String> tierGroups = Map.of();

    public DefaultTierResolver(Database db, Daos daos, SettingsHolder settings, TagCatalog catalog, LuckPermsPort lp,
                               SyncService sync, AuditLog audit) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.catalog = catalog;
        this.lp = lp;
        this.sync = sync;
        this.audit = audit;
    }

    // ---------------------------------------------------------------- TierResolver
    @Override
    public CompletableFuture<Integer> resolveAll() {
        if (!lp.available()) return CompletableFuture.completedFuture(0);
        return db.read(tx -> daos.clans().allLive(tx)).thenCompose(rows -> {
            CompletableFuture<Integer> acc = CompletableFuture.completedFuture(0);
            for (ClanRow r : rows) {
                leaderTierByClan.put(r.id(), r.leaderTier());
                final long id = r.id();
                acc = acc.thenCompose(n -> resolveOne(id).handle((changed, err) -> {
                    if (err != null) {
                        ClansMod.LOGGER.warn("[RiskersClans] tier de {} no resuelto: {}", id, err.toString());
                        return n;
                    }
                    return n + (Boolean.TRUE.equals(changed) ? 1 : 0);
                }));
            }
            return acc;
        });
    }

    @Override
    public CompletableFuture<Void> resolveClan(long clanId) {
        if (!lp.available()) return CompletableFuture.completedFuture(null);
        return resolveOne(clanId).handle((changed, err) -> {
            if (err != null) ClansMod.LOGGER.warn("[RiskersClans] tier de {} no resuelto: {}", clanId, err.toString());
            return null;
        });
    }

    @Override
    public void resolveInTx(Tx tx, ClanRow lockedClan, boolean newLeader) throws java.sql.SQLException {
        // Re-read inside the caller's transaction so we see (and keep) the caller's own writes, e.g. the new leader uuid.
        ClanRow row = daos.clans().lockById(tx, lockedClan.id()).orElse(lockedClan);
        TierMath.RankInfo rank = cachedRank(row.leaderUuid()).orElse(TierMath.RankInfo.NONE);
        boolean known = cachedRank(row.leaderUuid()).isPresent();
        ClanRow neu = recompute(row, rank, newLeader, tx.now(), catalog);
        if (neu != row) writeRow(tx, row, neu);
        leaderTierByClan.put(row.id(), neu.leaderTier());
        if (!known && lp.available()) {
            // conservative tier for now (no LuckPerms call inside a transaction); fix it upwards shortly after the commit
            db.executor().later(() -> resolveClan(row.id()), 1500L);
        }
    }

    // ---------------------------------------------------------------- hooks used by the module and the tag service
    /** Leader joined a FULL node: refresh that clan at most once a minute. Called from the server thread, does no work there. */
    public void onLeaderJoin(long clanId) {
        long now = System.currentTimeMillis();
        Long prev = lastJoinResolve.get(clanId);
        if (prev != null && now - prev < JOIN_DEBOUNCE_MS) return;
        lastJoinResolve.put(clanId, now);
        resolveClan(clanId);
    }

    public Optional<TierMath.RankInfo> cachedRank(UUID uuid) {
        CachedRank c = rankCache.get(uuid);
        if (c == null || System.currentTimeMillis() - c.atMs() > RANK_CACHE_MS) return Optional.empty();
        return Optional.of(c.rank());
    }

    public void noteRank(UUID uuid, TierMath.RankInfo rank) { rankCache.put(uuid, new CachedRank(rank, System.currentTimeMillis())); }

    /** Leader rank tier last stored/seen for the clan (snapshot-side read for lock reasons). */
    public OptionalInt knownLeaderTier(long clanId) {
        Integer t = leaderTierByClan.get(clanId);
        return t == null ? OptionalInt.empty() : OptionalInt.of(t);
    }

    public void noteLeaderTier(long clanId, int tier) { leaderTierByClan.put(clanId, tier); }

    /**
     * Async LuckPerms lookup of a player's paid rank step. Unranked players are tier 1; cracked players too unless
     * clan_settings.crackedLeaderRank is true (owner 11-15: cracked accounts do hold paid ranks). Never blocks.
     */
    public CompletableFuture<TierMath.RankInfo> fetchRank(UUID uuid, boolean onlineMode) {
        boolean counts = onlineMode || settings.get().bool(SettingKeys.CRACKED_LEADER_RANK);
        if (!counts || !lp.available()) return CompletableFuture.completedFuture(TierMath.RankInfo.NONE);
        return lp.paidRankGroup(uuid, tierGroups()).thenApply(opt -> {
            TierMath.RankInfo info = opt.map(k -> new TierMath.RankInfo(catalog.tierOfRank(k), k.toLowerCase(java.util.Locale.ROOT)))
                    .orElse(TierMath.RankInfo.NONE);
            noteRank(uuid, info);
            return info;
        });
    }

    // ---------------------------------------------------------------- internals
    private CompletableFuture<Boolean> resolveOne(long clanId) {
        record Loaded(ClanRow row, boolean online) {}
        return db.read(tx -> {
            Optional<ClanRow> c = daos.clans().byId(tx, clanId);
            if (c.isEmpty()) return (Loaded) null;
            Optional<MemberRow> m = daos.members().byUuid(tx, c.get().leaderUuid());
            return new Loaded(c.get(), m.map(MemberRow::onlineMode).orElse(true));
        }).thenCompose(loaded -> {
            if (loaded == null) return CompletableFuture.completedFuture(false);
            UUID leader = loaded.row().leaderUuid();
            leaderTierByClan.put(clanId, loaded.row().leaderTier());
            return fetchRank(leader, loaded.online()).thenCompose(rank ->
                    db.tx(tx -> applyResolved(tx, clanId, leader, rank)).thenCompose(changed -> {
                        if (!changed) return CompletableFuture.completedFuture(false);
                        return sync.refreshClans(List.of(clanId)).thenApply(v -> true);
                    }));
        });
    }

    private boolean applyResolved(Tx tx, long clanId, UUID expectedLeader, TierMath.RankInfo rank) throws java.sql.SQLException {
        Optional<ClanRow> opt = daos.clans().lockById(tx, clanId);
        if (opt.isEmpty()) return false;
        ClanRow row = opt.get();
        if (!row.leaderUuid().equals(expectedLeader)) return false; // leader changed meanwhile; the transfer path already resolved it
        ClanRow neu = recompute(row, rank, false, tx.now(), catalog);
        leaderTierByClan.put(clanId, neu.leaderTier());
        if (neu == row) return false;
        writeRow(tx, row, neu);
        return true;
    }

    private void writeRow(Tx tx, ClanRow before, ClanRow after) throws java.sql.SQLException {
        if (!daos.clans().updateIfVersion(tx, after, before.version())) {
            throw new java.sql.SQLException("tier resolver: version conflict on clan " + before.id(), "40001");
        }
        daos.events().append(tx, before.id(), EventKind.TAG, before.version() + 1);
        if (before.leaderTier() != after.leaderTier() || before.tierGraceUntil() != after.tierGraceUntil()
                || !before.selectedByRank().equals(after.selectedByRank())) {
            JsonObject d = new JsonObject();
            d.addProperty("leaderTier", after.leaderTier());
            d.addProperty("graceUntil", after.tierGraceUntil());
            d.addProperty("selectedByRank", after.selectedByRank());
            audit.appendInTx(tx, ActorKind.SYSTEM, new UUID(0L, 0L), before.id(), "tier_resolved", d.toString());
        }
    }

    /**
     * Pure core: the clan row after applying a freshly resolved leader rank. Returns the SAME instance when nothing changed
     * (tier, grace, selected_by_rank and the rendered strings are all identical), so callers can skip the write.
     */
    static ClanRow recompute(ClanRow row, TierMath.RankInfo rank, boolean leaderChanged, long now, TagCatalog cat) {
        StoredTag st = StoredTag.parse(row.tagSpecJson());
        TierMath.Resolution res = TierMath.resolve(now, st.requiredTier(cat), rank, leaderChanged, row.tierGraceUntil(), row.selectedByRank(), cat);
        int eff = TagPolicy.effectiveTier(row.level(), res.effectiveRankTier());
        TagRender render = st.render(eff, row.state(), cat);
        String renderJson = TagRenderJson.toJson(render);
        String specJson = row.tagSpecJson() == null || row.tagSpecJson().isBlank() ? st.toJson() : row.tagSpecJson();
        if (renderJson.equals(row.tagRenderJson()) && res.leaderTier() == row.leaderTier() && res.graceUntil() == row.tierGraceUntil()
                && res.selectedByRank().equals(row.selectedByRank()) && specJson.equals(row.tagSpecJson())) {
            return row;
        }
        return ClanRows.withTier(row, specJson, renderJson, res.leaderTier(), res.graceUntil(), res.selectedByRank());
    }

    /** clan_settings.tierGroups: {"aprendiz":"<lp group>", ...}; keys starting with an underscore are options (e.g. "_context"). */
    Map<String, String> tierGroups() {
        String raw = settings.get().str(SettingKeys.TIER_GROUPS);
        String ladder = String.join(",", catalog.look().ladder());
        String key = raw + " " + ladder;
        if (key.equals(tierGroupsRaw)) return tierGroups;
        Map<String, String> m = new HashMap<>();
        try {
            JsonElement el = JsonParser.parseString(raw.isBlank() ? "{}" : raw);
            if (el.isJsonObject()) {
                for (Map.Entry<String, JsonElement> e : el.getAsJsonObject().entrySet()) {
                    if (e.getValue().isJsonPrimitive()) m.put(e.getKey().toLowerCase(java.util.Locale.ROOT), e.getValue().getAsString());
                }
            }
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] clan_settings.tierGroups no es JSON valido: {}", e.getMessage());
        }
        m.put(RankLadder.LADDER_KEY, ladder);   // C4: the order comes from tag_catalog.json rankTiers, not from the port
        tierGroups = Map.copyOf(m);
        tierGroupsRaw = key;
        return tierGroups;
    }
}
