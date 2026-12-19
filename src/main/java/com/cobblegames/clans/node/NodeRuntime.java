package com.cobblegames.clans.node;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.JdbcDatabase;
import com.cobblegames.clans.db.MariaDbPool;
import com.cobblegames.clans.db.MigrationRunner;
import com.cobblegames.clans.db.Migrations;
import com.cobblegames.clans.peer.PeerLoader;
import com.cobblegames.clans.peer.Peers;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.jdbc.JdbcDaos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.zaxxer.hikari.HikariDataSource;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Lifecycle of one node. start() returns immediately; everything runs on the RiskersClans-DB thread:
 * pool -> clock -> migrations -> peers -> DAOs -> modules init (ModuleList order) -> modules start.
 * A DB that is down at boot leaves the node in DB_DOWN and retries every 15 s; a stubbed module is logged once and skipped.
 */
public final class NodeRuntime {
    private final ConfigManager config;
    private final DbExecutor dbExec = new DbExecutor();
    private final DbClock clock = new DbClock();
    private final SnapshotHolder snapshot = new SnapshotHolder();
    private final SettingsHolder settings = new SettingsHolder();
    private final ServiceRegistry services = new ServiceRegistry();
    private final AtomicReference<NodeState> state = new AtomicReference<>(NodeState.BOOTING);
    private final List<ClansModule> running = new ArrayList<>();
    private final String bootId = UUID.randomUUID().toString();
    private volatile HikariDataSource pool;
    private volatile JdbcDatabase db;

    private final long startedAtMs = System.currentTimeMillis();
    /** Milliseconds since this runtime was created (server start). */
    public long uptimeMs() { return System.currentTimeMillis() - startedAtMs; }

    private final com.cobblegames.clans.menus.MenuConfRenderer menuRenderer;

    public NodeRuntime(ConfigManager config) {
        this.config = config;
        // menu texts as data: lang/menus_text_es.json + jar templates -> config/ceremony/guis/clan_*.conf (command nodes only)
        if (config.current().nodeMode.registersCommands) {
            menuRenderer = new com.cobblegames.clans.menus.MenuConfRenderer(com.cobblegames.clans.menus.MenuConfRenderer.serverRoot(config.dir()),
                    com.cobblegames.clans.command.ClanMenus::config, com.cobblegames.clans.menus.MenusText::current, settings::get,
                    com.cobblegames.clans.command.ClanMenus::ceremonyLoaded, com.cobblegames.clans.menus.MenuConfRenderer::dispatchOnMain,
                    com.cobblegames.clans.command.ClanMenus::setVerified);
            config.register(new com.cobblegames.clans.menus.MenusText.File(settings::get));
            config.afterApplyLines(menuRenderer::reloadLines);
            settings.onPublish(() -> dbExec.run(menuRenderer::onSettings));   // queued behind the poller's transaction, never inside it
            services.put(com.cobblegames.clans.menus.MenuConfRenderer.class, menuRenderer);
            com.cobblegames.clans.xp.LiveXpState.onChange(() -> dbExec.run(menuRenderer::onSettings));   // live-XP wording flips with the gate
        } else {
            menuRenderer = null;
        }
        // C9: db.pool numbers are applied to the running pool after every successful reload (no rebuild)
        config.afterApply(() -> {
            HikariDataSource p = pool;
            ClansConfig c = config.current();
            if (p == null || c == null) return;
            List<String> ch = MariaDbPool.apply(p, c.db.pool);
            if (!ch.isEmpty()) ClansMod.LOGGER.info("[RiskersClans] pool de BD actualizado en caliente: {}", ch);
        });
    }

    private long bootRetryMs() { return config.current().node.bootRetrySeconds * 1000L; }

    public ServiceRegistry services() { return services; }
    /** Boot/schema state, refined by the sync service once READY (DB_DOWN, READ_ONLY on frozen_all, stale snapshot). */
    public NodeState state() {
        NodeState s = state.get();
        if (s != NodeState.READY) return s;
        return services.find(com.cobblegames.clans.sync.SyncService.class).map(com.cobblegames.clans.sync.SyncService::state).orElse(s);
    }
    /** The boot/schema state only, never refined by the sync service (BOOTING before the first poll, DB_DOWN during an outage stay out of it). */
    public NodeState bootState() { return state.get(); }
    public SnapshotHolder snapshot() { return snapshot; }
    public SettingsHolder settings() { return settings; }
    public void setState(NodeState s) { state.set(s); }

    public void start() {
        dbExec.run(this::boot).whenComplete((v, e) -> {
            if (e != null) {
                state.set(NodeState.DISABLED);   // terminal: nothing retries, so Gyms must not wait for a composer that will never exist
                ClansMod.LOGGER.error("[RiskersClans] boot fallido: {}", e.toString());
            }
        });
    }

    private void bootRetry() {
        try { boot(); }
        catch (Exception ex) {
            state.set(NodeState.DISABLED);
            ClansMod.LOGGER.warn("[RiskersClans] reintento fallido: {}", ex.toString());
        }
    }

    private boolean filesPreloaded;
    private boolean tuningLoaded;

    /** messages_es.json + menus.json, on the DB executor and BEFORE the database, so a DB outage or a waiting migrator never hides the owner's edits. */
    private void preloadFiles(ClansConfig cfg) {
        if (filesPreloaded || !cfg.nodeMode.registersCommands) return;
        filesPreloaded = true;
        try { com.cobblegames.clans.membership.MembershipMessages.prepare(config.dir()).run(); }
        catch (Exception e) { ClansMod.LOGGER.warn("[RiskersClans] messages_es.json no valido, uso el texto por defecto: {}", e.getMessage()); }
        try {
            new com.cobblegames.clans.command.MenusConfig.File(com.cobblegames.clans.command.ClanMenus::setConfig,
                    com.cobblegames.clans.command.ClanMenus::setVerified).prepare(config.dir()).run();
        } catch (Exception e) { ClansMod.LOGGER.warn("[RiskersClans] menus.json no valido, uso los menus por defecto: {}", e.getMessage()); }
        if (menuRenderer == null) return;
        try {
            new com.cobblegames.clans.menus.MenusText.File(settings::get).prepare(config.dir()).run();
        } catch (Exception e) {
            // keep the confs on disk (the owner's last good render): nothing is rendered until a /clanadmin recargar succeeds
            menuRenderer.markTextsInvalid(e.getMessage());
            ClansMod.LOGGER.warn("[RiskersClans] menus_text_es.json no valido, NO se toca ningun menu hasta corregirlo (/clanadmin recargar): {}", e.getMessage());
            return;
        }
        try { ClansMod.LOGGER.info("[RiskersClans] {}", menuRenderer.render(true, false).line()); }
        catch (RuntimeException e) { ClansMod.LOGGER.warn("[RiskersClans] menus_render fallo: {}", e.toString()); }
    }

    private void boot() throws Exception {
        ClansConfig cfg = config.current();
        if (!tuningLoaded) { tuningLoaded = true; config.loadTuningOnDbThread(); }
        preloadFiles(cfg);
        if (pool == null) {
            pool = MariaDbPool.create(cfg);
            db = new JdbcDatabase(pool, dbExec, clock, cfg.nodeId);
        }
        MigrationRunner.Outcome outcome;
        try (Connection c = pool.getConnection()) {
            clock.measure(c);
            outcome = MigrationRunner.run(c, cfg.db.designatedMigrator, Migrations.ALL);
        } catch (Exception e) {
            state.set(NodeState.DB_DOWN);
            ClansMod.LOGGER.warn("[RiskersClans] base de datos no disponible ({}), reintento en {} s", e.toString(), config.current().node.bootRetrySeconds);
            dbExec.later(this::bootRetry, bootRetryMs());
            return;
        }
        switch (outcome) {
            case DB_NEWER -> { config.forceReadOnly(); state.set(NodeState.READ_ONLY); ClansMod.LOGGER.warn("[RiskersClans] esquema de BD mas nuevo que este jar: solo lectura (T21)"); }
            case WAITING_FOR_MIGRATOR -> {
                state.set(NodeState.BOOTING);
                ClansMod.LOGGER.info("[RiskersClans] esperando al nodo que migra el esquema");
                dbExec.later(this::bootRetry, bootRetryMs());
                return;
            }
            default -> { }
        }

        Peers peers = PeerLoader.detect(cfg);
        Daos daos = null;
        try { daos = JdbcDaos.create(); }
        catch (UnsupportedOperationException stub) { ClansMod.LOGGER.warn("[RiskersClans] store: {}", stub.getMessage()); }

        if (daos != null && cfg.nodeMode.allowsWrites && !config.readOnly()) seedSettings(daos);
        ModuleContext ctx = new ModuleContext(config, db, daos, snapshot, settings, peers, bootId);
        for (ClansModule m : ModuleList.all()) {
            if (!m.enabledFor(cfg)) continue;
            try {
                m.init(ctx, services);
                running.add(m);
            } catch (UnsupportedOperationException stub) {
                ClansMod.LOGGER.warn("[RiskersClans] {}", stub.getMessage());
            } catch (Exception e) {
                ClansMod.LOGGER.error("[RiskersClans] modulo {} fallo al iniciar: {}", m.key(), e.toString());
            }
        }
        for (ClansModule m : running) {
            try { m.start(ctx, services); }
            catch (Exception e) { ClansMod.LOGGER.error("[RiskersClans] modulo {} fallo al arrancar: {}", m.key(), e.toString()); }
        }
        if (outcome != MigrationRunner.Outcome.DB_NEWER && config.current().readOnly) state.set(NodeState.READ_ONLY);
        else if (outcome != MigrationRunner.Outcome.DB_NEWER) state.set(NodeState.READY);
        ClansMod.LOGGER.info("[RiskersClans] nodo {} listo ({} modulos activos, estado {})", cfg.nodeId, running.size(), state.get());
    }

    /** F4: inserts the registry defaults for keys with no row (never overwrites) and lists rows no spec knows. Async on the DB executor. */
    private void seedSettings(Daos daos) {
        db.tx(tx -> {
            java.util.List<String> added = daos.settings().seedMissing(tx, com.cobblegames.clans.config.SettingSpecs.defaults());
            java.util.Map<String, String> have = new java.util.HashMap<>();
            for (var r : daos.settings().all(tx)) have.put(r.key(), r.value());
            return new Object[] {added, com.cobblegames.clans.config.SettingSpecs.unknown(have)};
        }).whenComplete((res, e) -> {
            if (e != null) { ClansMod.LOGGER.warn("[RiskersClans] no se pudieron sembrar los ajustes: {}", e.toString()); return; }
            @SuppressWarnings("unchecked") java.util.List<String> added = (java.util.List<String>) res[0];
            if (!added.isEmpty()) ClansMod.LOGGER.info("[RiskersClans] ajustes sembrados con su defecto: {}", added);
            @SuppressWarnings("unchecked") java.util.Set<String> unknown = (java.util.Set<String>) res[1];
            if (!unknown.isEmpty()) ClansMod.LOGGER.info("[RiskersClans] ajustes en la BD sin especificacion (se respetan): {}", unknown);
        });
    }

    /**
     * Server thread, SERVER_STOPPING: never blocks. Modules only QUEUE their last work (final mission flush, last_seen writes); a daemon
     * RiskersClans-Stop thread waits for it (max 8 s), then closes the DB executor and the pool.
     */
    public void stop() {
        List<java.util.concurrent.CompletableFuture<?>> pendingStops = new ArrayList<>();
        for (int i = running.size() - 1; i >= 0; i--) {
            try {
                running.get(i).stop();
                pendingStops.add(running.get(i).stopFuture());
            } catch (Exception ignored) { }
        }
        Thread t = new Thread(() -> {
            try {
                java.util.concurrent.CompletableFuture.allOf(pendingStops.toArray(new java.util.concurrent.CompletableFuture[0]))
                        .exceptionally(e -> null).get(config.current().node.stopWaitSeconds, java.util.concurrent.TimeUnit.SECONDS);
            } catch (Exception ignored) { }
            dbExec.closeAndWait(5_000L);
            if (pool != null) pool.close();
        }, "RiskersClans-Stop");
        t.setDaemon(true);
        t.start();
    }
}
