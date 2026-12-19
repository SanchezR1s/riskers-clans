package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.NodeRow;
import com.cobblegames.clans.store.NodeDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** clan_nodes: one heartbeat row per node. DISPLAY nodes have INSERT/UPDATE on this table. */
public final class JdbcNodeDao implements NodeDao {
    @Override
    public void heartbeat(Tx tx, NodeRow r) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_nodes(node, version, schema_version, config_hash, last_seen) VALUES(?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE version=VALUES(version), schema_version=VALUES(schema_version), "
                        + "config_hash=VALUES(config_hash), last_seen=VALUES(last_seen)")) {
            ps.setString(1, clip(r.node(), 24));
            ps.setString(2, clip(r.version(), 24));
            ps.setInt(3, r.schemaVersion());
            ps.setString(4, clip(r.configHash(), 16));
            ps.setLong(5, r.lastSeen() > 0 ? r.lastSeen() : tx.now());
            ps.executeUpdate();
        }
    }


    static final String RELOAD_KEY = "config_reload";

    @Override
    public java.util.Optional<String> reloadToken(Tx tx) throws SQLException { return Meta.get(tx, RELOAD_KEY); }

    @Override
    public void requestReload(Tx tx, String token) throws SQLException { Meta.set(tx, RELOAD_KEY, clip(token, 64)); }
    @Override
    public List<NodeRow> all(Tx tx) throws SQLException {
        List<NodeRow> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT node, version, schema_version, config_hash, last_seen FROM clan_nodes ORDER BY node");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(new NodeRow(rs.getString(1), Sql.nz(rs.getString(2)), rs.getInt(3), Sql.nz(rs.getString(4)), rs.getLong(5)));
        }
        return out;
    }

    private static String clip(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }
}
