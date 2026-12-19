package com.cobblegames.clans.config;

import com.cobblegames.clans.node.NodeMode;

import java.util.ArrayList;
import java.util.List;

/**
 * config/RiskersClans/config.json. Plain mutable POJO for Gson, treated as IMMUTABLE once published by ConfigManager
 * (a reload parses a NEW instance). Economy numbers are NOT here: they live in clan_settings (design 3.3).
 * Restart-only keys: nodeMode, nodeId, db.*, economy.enabled, missions.enabled (see ConfigManager.keepRestartOnly).
 */
public final class ClansConfig {
    public NodeMode nodeMode = NodeMode.DISPLAY;
    /** Stable id written to clan_nodes, ledger.node, jobs.owner_node. survival | survival2 | minigames | lobby | build */
    public String nodeId = "unset";
    /** Emergency flag: refuse every write on this node. */
    public boolean readOnly = false;
    public String timezone = "America/Santiago";
    public Economy economy = new Economy();
    public Missions missions = new Missions();
    public Db db = new Db();
    public Sync sync = new Sync();
    public Nametag nametag = new Nametag();
    public Courier courier = new Courier();
    public Redis redis = new Redis();
    public Permissions permissions = new Permissions();
    public Chat chat = new Chat();
    public LuckPerms luckperms = new LuckPerms();
    public Node node = new Node();
    public boolean debug = false;

    public static final class Economy { public boolean enabled = false; public String currency = "impactor:dollars"; }
    public static final class Missions { public boolean enabled = false; }
    public static final class Db {
        public String host = "10.0.0.57";
        public int port = 3306;
        public String database = "cobblegames_clans";
        public String user = "clans";
        public String password = "";
        public boolean tls = true;
        /** DISPLAY = 2, FULL = 3 (design 3.1 connection budget). 0 = derive from nodeMode. */
        public int poolSize = 0;
        /** Exactly one node runs migrations (design 10.3). */
        public boolean designatedMigrator = false;
        /** Live pool numbers (applied to the running pool on reload); the rest of db.* is restart-only. */
        public Pool pool = new Pool();
        public int connectTimeoutMs = 5000;
        public int socketTimeoutMs = 20000;
    }
    public static final class Sync {
        public int pollSeconds = 5;
        public int gapRereadSeconds = 30;
        public int reconcileMinutes = 5;
        public boolean snapshotFile = true;
        public int snapshotSeconds = 60;
        public int lastSeenMinIntervalMinutes = 10;
        public int heartbeatSeconds = 30;
        public int maintenanceFirstSeconds = 120;
        public int maintenanceEverySeconds = 600;
        /** 0 = off. Otherwise reload this node when the cluster config hash differs and nobody is reloading (see /clanadmin nodos). */
        public int autoReloadSeconds = 0;
        /** Plan B for Lobby when 3306 is unreachable: poll this snapshot URL instead of the DB (design 3.1). Empty = use the DB. */
        public String remoteSnapshotUrl = "";
    }
    public static final class Pool {
        public int maxLifetimeSeconds = 300;
        public int idleTimeoutSeconds = 120;
        public int connectionTimeoutMs = 5000;
        public int validationTimeoutMs = 3000;
        /** Attempts of a transaction that hits a deadlock / lock timeout (1 = no retry). */
        public int txRetries = 3;

        List<String> problems() {
            List<String> p = new ArrayList<>();
            if (maxLifetimeSeconds < 30 || maxLifetimeSeconds > 1800) p.add("db.pool.maxLifetimeSeconds 30..1800");
            if (idleTimeoutSeconds < 10 || idleTimeoutSeconds >= maxLifetimeSeconds) p.add("db.pool.idleTimeoutSeconds debe estar entre 10 y menos que maxLifetimeSeconds");
            if (connectionTimeoutMs < 1000 || connectionTimeoutMs > 60000) p.add("db.pool.connectionTimeoutMs 1000..60000");
            if (validationTimeoutMs < 500 || validationTimeoutMs >= connectionTimeoutMs) p.add("db.pool.validationTimeoutMs debe estar entre 500 y menos que connectionTimeoutMs");
            if (txRetries < 1 || txRetries > 10) p.add("db.pool.txRetries 1..10");
            return p;
        }
    }
    public static final class Parse {
        public String sentPattern = "sent\\s+preset\\s+\\S+\\s+to\\s+1\\s+player";
        public String limitPattern = "\\b(limit|limited|rate.?limit|too\\s+many|cooldown)\\b";
        public String zeroPlayersPattern = "to\\s+0\\s+player";
        /** Wait for the command output after sending it (ms). */
        public int settleMs = 1500;
        public int retryLimitMinuteSeconds = 90;
        public int retryLimitHourSeconds = 1200;
        public int retryLimitDefaultSeconds = 3600;
        public int retryNoNodeSeconds = 600;
        public int retryOfflineSeconds = 1800;
        private transient volatile java.util.regex.Pattern sent, limit, zero;

        public java.util.regex.Pattern sent() { var p = sent; if (p == null) sent = p = java.util.regex.Pattern.compile(sentPattern, java.util.regex.Pattern.CASE_INSENSITIVE); return p; }
        public java.util.regex.Pattern limit() { var p = limit; if (p == null) limit = p = java.util.regex.Pattern.compile(limitPattern, java.util.regex.Pattern.CASE_INSENSITIVE); return p; }
        public java.util.regex.Pattern zero() { var p = zero; if (p == null) zero = p = java.util.regex.Pattern.compile(zeroPlayersPattern, java.util.regex.Pattern.CASE_INSENSITIVE); return p; }

        List<String> problems() {
            List<String> p = new ArrayList<>();
            for (String[] r : new String[][] {{"sentPattern", sentPattern}, {"limitPattern", limitPattern}, {"zeroPlayersPattern", zeroPlayersPattern}}) {
                if (r[1] == null || r[1].isBlank()) { p.add("courier.parse." + r[0] + " vacio"); continue; }
                try { java.util.regex.Pattern.compile(r[1]); } catch (java.util.regex.PatternSyntaxException e) { p.add("courier.parse." + r[0] + " no es una expresion regular valida (" + e.getDescription() + ")"); }
            }
            if (settleMs < 200 || settleMs > 10000) p.add("courier.parse.settleMs 200..10000");
            for (int[] r : new int[][] {{retryLimitMinuteSeconds, 0}, {retryLimitHourSeconds, 1}, {retryLimitDefaultSeconds, 2}, {retryNoNodeSeconds, 3}, {retryOfflineSeconds, 4}}) {
                if (r[0] < 10 || r[0] > 86400) p.add("courier.parse.retry*Seconds 10..86400");
            }
            return p;
        }
    }
    public static final class Nametag { public boolean enabled = true; }
    /** C9: command permission nodes (live; players get the new command tree after a reload). */
    public static final class Permissions {
        public String use = "riskers_clans.use";
        /** true = everyone may use /clan unless a permission plugin denies the node. */
        public boolean useDefault = true;
        public String admin = "riskers_clans.admin";
        /** OP level that always passes the admin check (0..4). */
        public int adminOpLevel = 2;
        /** Clan chat: may receive every clan's chat (/clanadmin espiar). */
        public String chatSpy = "riskers_clans.chat.spy";
        public int chatSpyOpLevel = 2;
        /** Clan chat: may use & colour codes in a message (everyone else gets them stripped). */
        public String chatFormat = "riskers_clans.chat.format";
        public int chatFormatOpLevel = 4;
    }
    /** Clan chat, boot-time only (command names are registered once). */
    public static final class Chat {
        public java.util.List<String> aliases = new java.util.ArrayList<>(java.util.List.of("cc"));
    }
    public static final class LuckPerms {
        /** Context used to read the leader groups when clan_settings.tierGroups has no _context. */
        public String defaultContext = "server=survival";
    }
    /** C9: node lifecycle waits. */
    public static final class Node {
        public int bootRetrySeconds = 15;
        /** Max wait for queued work on stop (the DB executor then gets 5 s more). */
        public int stopWaitSeconds = 8;
    }
    public static final class Courier {
        public boolean enabled = false;
        /** Console command template. Placeholders: {preset} {node}. One recipient per send (bulk = one shared package). */
        public String sendCommand = "mailadmin preset send {preset} permission {node}";
        public String lpNodePrefix = "riskers.clans.courier.";
        public int perMinute = 5;
        /** C9: how the console output of the send command is read, and how long a deferred prize waits (all live). */
        public Parse parse = new Parse();
    }
    public static final class Redis {
        public boolean enabled = false;
        public String host = "10.0.0.57";
        public int port = 6379;
        public String password = "";
        /** Never 12/13 (LuckyRace). */
        public int database = 14;
        public String channel = "riskers:clans";
    }

    static boolean validNode(String s) { return s != null && s.matches("[a-z0-9._-]{1,64}"); }

    public int effectivePoolSize() {
        if (db.poolSize > 0) return db.poolSize;
        return nodeMode == NodeMode.FULL ? 3 : 2;
    }

    public boolean economyActive() { return nodeMode.allowsEconomy && economy.enabled; }
    public boolean missionsActive() { return nodeMode.countsMissions && missions.enabled; }

    /** @return human-readable problems; empty = valid. A reload with problems is rejected and the old config kept. */
    public List<String> validate() {
        List<String> p = new ArrayList<>();
        if (nodeMode == null) p.add("nodeMode ausente");
        if (economy == null) p.add("economy no puede ser null (borra la clave para usar el defecto)");
        if (missions == null) p.add("missions no puede ser null (borra la clave para usar el defecto)");
        if (nametag == null) p.add("nametag no puede ser null (borra la clave para usar el defecto)");
        if (courier == null) p.add("courier no puede ser null (borra la clave para usar el defecto)");
        if (redis == null) p.add("redis no puede ser null (borra la clave para usar el defecto)");
        if (economy != null && (economy.currency == null || economy.currency.isBlank())) p.add("economy.currency vacio");
        if (courier != null && (courier.sendCommand == null || courier.lpNodePrefix == null)) p.add("courier.sendCommand/lpNodePrefix no pueden ser null");
        if (nodeId == null || nodeId.isBlank() || nodeId.equals("unset")) p.add("nodeId obligatorio");
        if (db == null || db.host == null || db.host.isBlank()) p.add("db.host vacio");
        if (db != null && (db.port < 1 || db.port > 65535)) p.add("db.port invalido");
        if (sync == null || sync.pollSeconds < 1) p.add("sync.pollSeconds >= 1");
        if (sync != null) {
            if (sync.reconcileMinutes < 1) p.add("sync.reconcileMinutes >= 1");
            if (sync.snapshotSeconds < 5) p.add("sync.snapshotSeconds >= 5");
            if (sync.heartbeatSeconds < 5 || sync.heartbeatSeconds > 200) p.add("sync.heartbeatSeconds 5..200 (un nodo callado 600 s se da por muerto)");
            if (sync.maintenanceFirstSeconds < 0) p.add("sync.maintenanceFirstSeconds >= 0");
            if (sync.maintenanceEverySeconds < 30) p.add("sync.maintenanceEverySeconds >= 30");
            if (sync.autoReloadSeconds < 0 || (sync.autoReloadSeconds > 0 && sync.autoReloadSeconds < 30)) p.add("sync.autoReloadSeconds: 0 (apagado) o al menos 30");
        }
        if (db != null) { if (db.pool == null) p.add("db.pool no puede ser null (borra la clave para usar el defecto)"); else p.addAll(db.pool.problems()); }
        if (courier != null && courier.parse == null) p.add("courier.parse no puede ser null (borra la clave para usar el defecto)");
        else if (courier != null) p.addAll(courier.parse.problems());
        if (permissions == null) p.add("permissions no puede ser null (borra la clave para usar el defecto)");
        else {
            if (!validNode(permissions.use)) p.add("permissions.use no es un nodo valido (a-z, 0-9, ., _, -)");
            if (!validNode(permissions.admin)) p.add("permissions.admin no es un nodo valido (a-z, 0-9, ., _, -)");
            if (permissions.adminOpLevel < 0 || permissions.adminOpLevel > 4) p.add("permissions.adminOpLevel 0..4");
            if (!validNode(permissions.chatSpy)) p.add("permissions.chatSpy no es un nodo valido (a-z, 0-9, ., _, -)");
            if (!validNode(permissions.chatFormat)) p.add("permissions.chatFormat no es un nodo valido (a-z, 0-9, ., _, -)");
            if (permissions.chatSpyOpLevel < 0 || permissions.chatSpyOpLevel > 4) p.add("permissions.chatSpyOpLevel 0..4");
            if (permissions.chatFormatOpLevel < 0 || permissions.chatFormatOpLevel > 4) p.add("permissions.chatFormatOpLevel 0..4");
        }
        if (chat == null) p.add("chat no puede ser null (borra la clave para usar el defecto)");
        else {
            if (chat.aliases == null) p.add("chat.aliases no puede ser null");
            else for (String a : chat.aliases) if (a == null || !a.matches("[a-z0-9_-]{1,16}") || a.equals("clan") || a.equals("clanes") || a.equals("clanadmin")) p.add("chat.aliases: nombre de comando invalido: " + a);
        }
        if (luckperms == null) p.add("luckperms no puede ser null (borra la clave para usar el defecto)");
        else if (luckperms.defaultContext == null || !luckperms.defaultContext.matches("[A-Za-z0-9_.-]+=[A-Za-z0-9_.-]+(;[A-Za-z0-9_.-]+=[A-Za-z0-9_.-]+)*")) p.add("luckperms.defaultContext debe ser clave=valor (varios separados por ;)");
        if (node == null) p.add("node no puede ser null (borra la clave para usar el defecto)");
        else {
            if (node.bootRetrySeconds < 5 || node.bootRetrySeconds > 300) p.add("node.bootRetrySeconds 5..300");
            if (node.stopWaitSeconds < 1 || node.stopWaitSeconds > 20) p.add("node.stopWaitSeconds 1..20");
        }
        try { java.time.ZoneId.of(timezone); } catch (Exception e) { p.add("timezone invalida: " + timezone); }
        if (redis != null && (redis.database == 12 || redis.database == 13)) p.add("redis.database 12/13 reservadas por LuckyRace");
        return p;
    }
}
