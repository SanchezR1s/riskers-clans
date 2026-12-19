package com.cobblegames.clans.mission;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.peer.CobblemonPort;
import com.cobblegames.clans.week.WeekCalendar;

/**
 * Missions: event hooks (counter bumps only), the flusher (DB thread), the pool file. Loaded only on nodes that count missions (Survival, Survival 2)
 * with missions.enabled. No per-tick work anywhere: the only periodic task is the 5 s flush on the DB thread.
 */
public final class MissionModule implements ClansModule {
    private LongAdderMissionSink sink;
    private DefaultMissionFlusher flusher;
    private DungeonClearsWatcher dungeons;

    @Override public String key() { return "mission"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.missionsActive(); }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) throws Exception {
        JsonMissionPool pool = MissionServices.pool(ctx, services);
        WeekCalendar calendar = MissionServices.calendar(ctx, services);
        MissionCounters counters = new MissionCounters();
        TokenBuckets buckets = new TokenBuckets();
        sink = new LongAdderMissionSink(ctx.snapshot(), ctx.settings(), pool, calendar, ctx.db().clock(), counters, buckets);
        AuditLog audit = services.find(AuditLog.class).orElse(null);
        flusher = new DefaultMissionFlusher(ctx.db(), ctx.daos(), counters, buckets, ctx.settings(), pool, calendar, services, audit, ctx.bootId());
        sink.readOnly(() -> ctx.cfg().readOnly);
        services.put(MissionEventSink.class, sink);
        services.put(MissionFlusher.class, flusher);
        java.nio.file.Path gameDir;
        try { gameDir = net.fabricmc.loader.api.FabricLoader.getInstance().getGameDir(); } catch (Throwable t) { gameDir = java.nio.file.Path.of("."); }
        dungeons = new DungeonClearsWatcher(sink, pool, gameDir.resolve(DungeonClearsWatcher.FILE));
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        flusher.start();
        MissionApi.install(sink);
        if (ctx.db().executor() != null) dungeons.start(ctx.db().executor());
        CobblemonPort cobblemon = ctx.peers().cobblemon();
        if (cobblemon.available()) {
            // Cobblemon's observables are not documented as thread-safe for subscription: do it on the server thread.
            LongAdderMissionSink s = sink;
            MainThread.post(() -> {
                try {
                    cobblemon.registerMissionHooks(s);
                } catch (Throwable t) {
                    ClansMod.LOGGER.warn("[RiskersClans] hooks de Cobblemon no registrados: {}", t.toString());
                }
            });
        } else {
            ClansMod.LOGGER.info("[RiskersClans] Cobblemon no disponible en este nodo: las misiones solo cuentan por comando / Gyms");
        }
    }

    @Override
    public void stop() {
        MissionApi.clear();
        DungeonClearsWatcher w = dungeons;
        if (w != null) w.stop();
        DefaultMissionFlusher f = flusher;
        if (f != null) {
            try { finalFlush = f.flushNow(); } catch (RuntimeException ignored) { /* executor already closed */ }
        }
    }

    private volatile java.util.concurrent.CompletableFuture<?> finalFlush;

    @Override
    public java.util.concurrent.CompletableFuture<?> stopFuture() {
        java.util.concurrent.CompletableFuture<?> f = finalFlush;
        return f == null ? java.util.concurrent.CompletableFuture.completedFuture(null) : f;
    }
}
