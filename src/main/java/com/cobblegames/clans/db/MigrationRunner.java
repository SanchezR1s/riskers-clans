package com.cobblegames.clans.db;

import com.cobblegames.clans.model.SettingKeys;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.Map;

/**
 * Applies additive migrations (design 10.3). Runs on the DB thread, once at boot.
 * Only the designated migrator node (config db.designatedMigrator) writes; it holds the named lock GET_LOCK so two nodes can never race.
 * Every other node: DB older than the jar -> WAITING (retry on the next poll); DB newer than the jar -> DB_NEWER (node goes READ_ONLY, T21).
 * MariaDB DDL auto-commits, so every migration file must be idempotent (CREATE TABLE IF NOT EXISTS, ADD COLUMN IF NOT EXISTS).
 */
public final class MigrationRunner {
    public enum Outcome { UP_TO_DATE, MIGRATED, WAITING_FOR_MIGRATOR, DB_NEWER }
    private static final String LOCK = "riskers_clans_migrate";

    private MigrationRunner() {}

    public static Outcome run(Connection c, boolean designated, List<Migration> migrations) throws SQLException {
        int supported = migrations.get(migrations.size() - 1).version();
        // Only the designated migrator creates the table: every other node (DISPLAY grants = SELECT + INSERT/UPDATE on two tables) has no CREATE privilege.
        if (designated) ensureSchemaTable(c);
        int dbVersion = designated ? currentVersion(c) : currentVersionOrZero(c);
        if (dbVersion > supported) return Outcome.DB_NEWER;
        if (dbVersion == supported) return Outcome.UP_TO_DATE;
        if (!designated) return Outcome.WAITING_FOR_MIGRATOR;
        if (!getLock(c)) return Outcome.WAITING_FOR_MIGRATOR;
        try {
            dbVersion = currentVersion(c);
            for (Migration m : migrations) {
                if (m.version() <= dbVersion) continue;
                for (String stmt : SqlSplitter.split(read(m.resource()))) {
                    try (Statement st = c.createStatement()) { st.execute(stmt); }
                }
                try (PreparedStatement ps = c.prepareStatement(
                        "INSERT INTO clan_schema(version, name, applied_at) VALUES(?, ?, UNIX_TIMESTAMP())")) {
                    ps.setInt(1, m.version());
                    ps.setString(2, m.name());
                    ps.executeUpdate();
                }
            }
            seedSettings(c, SettingKeys.defaults());
        } finally {
            releaseLock(c);
        }
        return Outcome.MIGRATED;
    }

    static void ensureSchemaTable(Connection c) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute("CREATE TABLE IF NOT EXISTS clan_schema (version INT NOT NULL PRIMARY KEY, name VARCHAR(64) NOT NULL DEFAULT '', applied_at BIGINT NOT NULL DEFAULT 0) ENGINE=InnoDB");
        }
    }

    /** Non-migrator nodes: a missing clan_schema table (fresh DB, migrator not run yet) is version 0 -> WAITING_FOR_MIGRATOR, not an error. */
    static int currentVersionOrZero(Connection c) throws SQLException {
        try {
            return currentVersion(c);
        } catch (SQLException e) {
            if (e.getErrorCode() == 1146 || "42S02".equals(e.getSQLState())) return 0;
            throw e;
        }
    }

    static int currentVersion(Connection c) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(MAX(version), 0) FROM clan_schema")) {
            rs.next();
            return rs.getInt(1);
        }
    }

    static void seedSettings(Connection c, Map<String, String> defaults) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT IGNORE INTO clan_settings(setting_key, setting_value, version) VALUES(?, ?, 1)")) {
            for (Map.Entry<String, String> e : defaults.entrySet()) {
                ps.setString(1, e.getKey());
                ps.setString(2, e.getValue());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private static boolean getLock(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT GET_LOCK(?, 30)")) {
            ps.setString(1, LOCK);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() && rs.getInt(1) == 1; }
        }
    }

    private static void releaseLock(Connection c) {
        try (PreparedStatement ps = c.prepareStatement("SELECT RELEASE_LOCK(?)")) {
            ps.setString(1, LOCK);
            ps.executeQuery().close();
        } catch (SQLException ignored) { }
    }

    private static String read(String resource) {
        try (InputStream in = MigrationRunner.class.getResourceAsStream(resource)) {
            if (in == null) throw new IllegalStateException("missing migration resource " + resource);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (java.io.IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
