package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.SettingRow;
import com.cobblegames.clans.store.SettingsDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * clan_settings. Versions come from a serialised counter (clan_meta.settings_version), so they are strictly increasing in COMMIT order and a
 * {@code version > watermark} read can never skip a row. Every set() also appends a clan_events SETTINGS row (clan_id 0) carrying that version.
 */
public final class JdbcSettingsDao implements SettingsDao {
    static final String VERSION_KEY = "settings_version";

    @Override
    public List<SettingRow> all(Tx tx) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT setting_key, setting_value, version FROM clan_settings ORDER BY setting_key")) {
            return list(ps);
        }
    }

    @Override
    public List<SettingRow> changedSince(Tx tx, long version) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT setting_key, setting_value, version FROM clan_settings WHERE version>? ORDER BY version, setting_key")) {
            ps.setLong(1, version);
            return list(ps);
        }
    }

    @Override
    public void set(Tx tx, String key, String value) throws SQLException {
        long floor = 0L;
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(version), 0) FROM clan_settings");
             ResultSet rs = ps.executeQuery()) {
            if (rs.next()) floor = rs.getLong(1);
        }
        long v = Meta.next(tx, VERSION_KEY, floor);
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_settings(setting_key, setting_value, version) VALUES(?,?,?) "
                        + "ON DUPLICATE KEY UPDATE setting_value=VALUES(setting_value), version=VALUES(version)")) {
            ps.setString(1, key);
            ps.setString(2, value == null ? "" : value);
            ps.setLong(3, v);
            ps.executeUpdate();
        }
        Events.append(tx, 0L, EventKind.SETTINGS, v);
    }

    /** Insert-only seed: INSERT IGNORE, so a row another node wrote between the read and this statement is never overwritten (and no event is emitted for it). */
    @Override
    public List<String> seedMissing(Tx tx, java.util.Map<String, String> defaults) throws SQLException {
        List<String> added = new ArrayList<>();
        for (java.util.Map.Entry<String, String> e : defaults.entrySet()) {
            long floor = 0L;
            try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(version), 0) FROM clan_settings");
                 ResultSet rs = ps.executeQuery()) {
                if (rs.next()) floor = rs.getLong(1);
            }
            long v = Meta.next(tx, VERSION_KEY, floor);
            int n;
            try (PreparedStatement ps = tx.conn().prepareStatement("INSERT IGNORE INTO clan_settings(setting_key, setting_value, version) VALUES(?,?,?)")) {
                ps.setString(1, e.getKey());
                ps.setString(2, e.getValue() == null ? "" : e.getValue());
                ps.setLong(3, v);
                n = ps.executeUpdate();
            }
            if (n > 0) { Events.append(tx, 0L, EventKind.SETTINGS, v); added.add(e.getKey()); }
        }
        return added;
    }

    private static List<SettingRow> list(PreparedStatement ps) throws SQLException {
        List<SettingRow> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(new SettingRow(rs.getString(1), Sql.nz(rs.getString(2)), rs.getLong(3)));
        }
        return out;
    }
}
