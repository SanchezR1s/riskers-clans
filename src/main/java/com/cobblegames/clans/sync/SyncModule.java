package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.admin.DefaultAuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import net.fabricmc.loader.api.FabricLoader;

import java.util.function.Supplier;

/**
 * Module 2 (storage-sync). Registers SyncService, ViewAssembler, SnapshotFile, LastSeenWriter, RedisNotifier and AuditLog, so every
 * later module can require them at init. init() and start() run on the DB thread (NodeRuntime), so reading cache-snapshot.json here is
 * not server-thread I/O; nothing in either blocks on the database.
 */
public final class SyncModule implements ClansModule {
    private DefaultSyncService sync;
    private DefaultLastSeenWriter lastSeen;
    private NodeHeartbeat heartbeat;
    private RedisNotifier redis;
    private ClansConfig bootCfg;

    @Override public String key() { return "sync"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        Daos daos = ctx.daos();
        if (daos == null) throw new IllegalStateException("sync: sin DAOs (store no esta disponible)");
        Supplier<ClansConfig> cfg = ctx.config()::current;
        bootCfg = cfg.get();

        DefaultViewAssembler assembler = new DefaultViewAssembler(ctx.db().clock()::nowSeconds);
        SnapshotFile file = new JsonSnapshotFile(ctx.config().dir().resolve(NodeHeartbeat.SNAPSHOT_FILE));
        redis = bootCfg.redis.enabled ? new RespRedisNotifier() : new NoopRedisNotifier();
        sync = new DefaultSyncService(ctx.db(), daos, ctx.snapshot(), ctx.settings(), cfg, assembler, file, redis,
                bootCfg.nodeMode.runsWorkers);
        lastSeen = new DefaultLastSeenWriter(ctx.db(), daos.players(), cfg);
        heartbeat = new NodeHeartbeat(ctx.db(), daos.nodes(), cfg, ctx.config().dir(), modVersion());

        services.put(ViewAssembler.class, assembler);
        services.put(SnapshotFile.class, file);
        services.put(RedisNotifier.class, redis);
        services.put(SyncService.class, sync);
        services.put(LastSeenWriter.class, lastSeen);
        AuditLog auditLog = new DefaultAuditLog(ctx.db(), daos.audit());
        services.put(AuditLog.class, auditLog);
        heartbeat.bindConfig(ctx.config(), auditLog);

        // Display something immediately if the DB is slow or down; the full load below replaces it.
        sync.loadSnapshotFile();
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        sync.fullLoad();
        sync.startPolling();
        heartbeat.start();
        if (bootCfg.redis.enabled) {
            DefaultSyncService s = sync;
            redis.start(bootCfg, clanId -> s.nudge());
        }
    }

    @Override
    public void stop() {
        if (sync != null) { sync.stop(); sync.flushSnapshotFileAsync(); }
        if (heartbeat != null) heartbeat.stop();
        if (redis != null) redis.close();
        if (lastSeen != null) lastSeen.flushAllAsync();
    }

    private static String modVersion() {
        try {
            return FabricLoader.getInstance().getModContainer(ClansMod.MOD_ID)
                    .map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("dev");
        } catch (Throwable t) {
            return "dev";
        }
    }
}
