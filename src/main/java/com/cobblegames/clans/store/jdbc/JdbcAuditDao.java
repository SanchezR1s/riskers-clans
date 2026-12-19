package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.store.AuditDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** clan_audit: append-only. The id field of the entry is ignored on insert (auto increment); ts defaults to the DB clock. */
public final class JdbcAuditDao implements AuditDao {
    @Override
    public void append(Tx tx, AuditEntry e) throws SQLException {
        String action = e.action() == null ? "" : e.action();
        if (action.length() > 48) action = action.substring(0, 48);
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_audit(ts, node, actor_uuid, actor_kind, clan_id, action, detail_json) VALUES(?,?,?,?,?,?,?)")) {
            ps.setLong(1, e.at() > 0 ? e.at() : tx.now());
            ps.setString(2, e.node() == null || e.node().isEmpty() ? tx.node() : e.node());
            ps.setString(3, Sql.str(e.actorUuid()));
            ps.setString(4, (e.actorKind() == null ? ActorKind.SYSTEM : e.actorKind()).name());
            ps.setLong(5, e.clanId());
            ps.setString(6, action);
            ps.setString(7, Sql.nz(e.detailJson()).isEmpty() ? "{}" : e.detailJson());
            ps.executeUpdate();
        }
    }

    @Override
    public List<AuditEntry> byClanActionDetailPrefix(Tx tx, long clanId, String action, String detailPrefix, int limit) throws SQLException {
        List<AuditEntry> out = new ArrayList<>();
        String like = detailPrefix + "%";   // the prefix is built by LiveXpLedger from an int: no LIKE wildcards in it
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id, ts, node, actor_uuid, actor_kind, clan_id, action, detail_json FROM clan_audit WHERE clan_id=? AND action=? AND detail_json LIKE ? "
                        + "ORDER BY id DESC LIMIT ?")) {
            ps.setLong(1, clanId);
            ps.setString(2, action);
            ps.setString(3, like);
            ps.setInt(4, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AuditEntry(rs.getLong(1), rs.getLong(2), Sql.nz(rs.getString(3)), Sql.uuid(rs.getString(4)),
                            Sql.enumOf(ActorKind.class, rs.getString(5), ActorKind.SYSTEM), rs.getLong(6), rs.getString(7), Sql.nz(rs.getString(8))));
                }
            }
        }
        return out;
    }

    @Override
    public List<AuditEntry> byClanAction(Tx tx, long clanId, String action, int limit) throws SQLException {
        List<AuditEntry> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id, ts, node, actor_uuid, actor_kind, clan_id, action, detail_json FROM clan_audit WHERE clan_id=? AND action=? ORDER BY id DESC LIMIT ?")) {
            ps.setLong(1, clanId);
            ps.setString(2, action);
            ps.setInt(3, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AuditEntry(rs.getLong(1), rs.getLong(2), Sql.nz(rs.getString(3)), Sql.uuid(rs.getString(4)),
                            Sql.enumOf(ActorKind.class, rs.getString(5), ActorKind.SYSTEM), rs.getLong(6), rs.getString(7), Sql.nz(rs.getString(8))));
                }
            }
        }
        return out;
    }

    @Override
    public List<AuditEntry> byClan(Tx tx, long clanId, int limit) throws SQLException {
        List<AuditEntry> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT id, ts, node, actor_uuid, actor_kind, clan_id, action, detail_json FROM clan_audit WHERE clan_id=? ORDER BY id DESC LIMIT ?")) {
            ps.setLong(1, clanId);
            ps.setInt(2, Math.max(1, limit));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new AuditEntry(rs.getLong(1), rs.getLong(2), Sql.nz(rs.getString(3)), Sql.uuid(rs.getString(4)),
                            Sql.enumOf(ActorKind.class, rs.getString(5), ActorKind.SYSTEM), rs.getLong(6), rs.getString(7), Sql.nz(rs.getString(8))));
                }
            }
        }
        return out;
    }

    @Override
    public int purgeOlderThan(Tx tx, long ts) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_audit WHERE ts<?")) {
            ps.setLong(1, ts);
            return ps.executeUpdate();
        }
    }
}
