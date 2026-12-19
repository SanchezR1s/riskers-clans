package com.cobblegames.clans.sync;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Migrations;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.store.NodeDao;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.util.Periodic;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * clan_nodes heartbeat every 30 s on the DB thread (works on DISPLAY nodes). config_hash covers the HOT catalog files only
 * (every *.json in the config dir except config.json, which differs per node by design, and cache-snapshot.json, which is generated),
 * so /clanadmin nodos can warn when two nodes run different catalogs.
 */
public final class NodeHeartbeat {
    static final String SNAPSHOT_FILE = "cache-snapshot.json";
    static final String NODE_CONFIG = "config.json";

    private final Database db;
    private final NodeDao nodes;
    private final Supplier<ClansConfig> cfg;
    private final Path configDir;
    private final String version;
    private volatile Periodic task;
    private volatile ConfigManager configManager;
    private volatile AuditLog audit;
    // DB-thread state
    private boolean tokenSeen;
    private String lastToken = "";
    private String appliedLocalHash = "";
    private long lastAutoMs;

    /** C12: lets the heartbeat apply "recargar todos" requests and (autoReloadSeconds) changed files by reloading this node. */
    public void bindConfig(ConfigManager cm, AuditLog audit) {
        this.configManager = cm;
        this.audit = audit;
        cm.afterApply(() -> appliedLocalHash = localHash(configDir));
    }

    public NodeHeartbeat(Database db, NodeDao nodes, Supplier<ClansConfig> cfg, Path configDir, String version) {
        this.db = db;
        this.nodes = nodes;
        this.cfg = cfg;
        this.configDir = configDir;
        this.version = version;
    }

    public void start() {
        stop();
        appliedLocalHash = localHash(configDir);
        task = db.executor().periodic(this::beat, 1_000L, () -> Math.max(5, cfg.get().sync.heartbeatSeconds) * 1000L, 5_000L, 200_000L);
    }

    public void stop() {
        Periodic t = task;
        if (t != null) t.stop();
        task = null;
    }

    /** DB thread. */
    void beat() {
        String hash = configHash(configDir);
        NodeRow row = new NodeRow(cfg.get().nodeId, version, Migrations.latest(), hash, 0L);
        db.tx(tx -> {
            nodes.heartbeat(tx, row);
            return nodes.reloadToken(tx);
        }).whenComplete((tok, t) -> {
            if (t != null) { ClansMod.LOGGER.debug("[RiskersClans] latido no guardado: {}", t.toString()); return; }
            db.executor().run(() -> afterBeat(tok));   // always on the DB thread: reload() reads files
        });
    }

    /** C12, DB thread: apply a cluster reload request, or (autoReloadSeconds) notice that the files on disk changed. */
    void afterBeat(Optional<String> token) {
        ConfigManager cm = configManager;
        if (cm == null) return;
        String v = token == null ? "" : token.orElse("");
        if (!tokenSeen) { tokenSeen = true; lastToken = v; }
        else if (!v.equals(lastToken)) {
            lastToken = v;
            if (v.equals(cm.ownReloadToken())) return;   // this node already reloaded when the owner ran "recargar todos"
            reloadNow(cm, "peticion de recargar todos");
            return;
        }
        int auto = cfg.get().sync.autoReloadSeconds;
        long now = System.currentTimeMillis();
        if (auto > 0 && now - lastAutoMs >= auto * 1000L) {
            lastAutoMs = now;
            if (!localHash(configDir).equals(appliedLocalHash)) reloadNow(cm, "ficheros cambiados en disco");
        }
    }

    private void reloadNow(ConfigManager cm, String why) {
        List<String> lines = cm.reload();
        boolean bad = ConfigManager.hasErrors(lines);
        appliedLocalHash = localHash(configDir);   // a rejected file must not retrigger every beat: the owner fixes it and the hash changes again
        ClansMod.LOGGER.info("[RiskersClans] recarga automatica ({}): {}", why, String.join(" | ", lines));
        AuditLog a = audit;
        if (a != null && cfg.get().nodeMode.allowsWrites) {
            String detail = "{\"why\":\"" + why + "\",\"ok\":" + !bad + ",\"node\":\"" + cfg.get().nodeId + "\"}";
            a.append(ActorKind.SYSTEM, new UUID(0L, 0L), 0L, "config.reload", detail).exceptionally(e -> null);
        }
    }

    /** First 16 hex chars of SHA-256 over the sorted hot-config files (name + bytes). Empty string when there are none. */
    static String configHash(Path dir) { return hashOf(dir, true); }

    /** Same but INCLUDING tuning.json (node-local on purpose): what autoReloadSeconds watches. */
    static String localHash(Path dir) { return hashOf(dir, false); }

    private static String hashOf(Path dir, boolean clusterComparable) {
        try (Stream<Path> s = Files.list(dir)) {
            List<Path> files = s.filter(p -> p.getFileName().toString().endsWith(".json"))
                    .filter(p -> !p.getFileName().toString().equals(SNAPSHOT_FILE) && (!clusterComparable || !p.getFileName().toString().equals(NODE_CONFIG)))
                    .filter(p -> !(clusterComparable && p.getFileName().toString().equals("tuning.json")))
                    .sorted().toList();
            if (files.isEmpty()) return "";
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            for (Path f : files) {
                md.update(f.getFileName().toString().getBytes(StandardCharsets.UTF_8));
                md.update((byte) 0);
                md.update(Files.readAllBytes(f));
                md.update((byte) 0);
            }
            return hex(md.digest()).substring(0, 16);
        } catch (IOException | NoSuchAlgorithmException | RuntimeException e) {
            return "";
        }
    }

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) sb.append(Character.forDigit((x >> 4) & 0xF, 16)).append(Character.forDigit(x & 0xF, 16));
        return sb.toString();
    }
}
