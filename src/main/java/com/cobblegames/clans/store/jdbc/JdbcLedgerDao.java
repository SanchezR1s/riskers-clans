package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.store.LedgerDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** clan_ledger: the money audit trail. The UNIQUE keys op_id and idem_key are the idempotency guard (design 6.9). */
public final class JdbcLedgerDao implements LedgerDao {
    private static final String COLS = "id, op_id, idem_key, clan_id, uuid, kind, amount, state, step, audit_flag, week_id, slot, node, ts";

    /** @return false when op_id OR idem_key already exists. Callers carrying money roll the whole transaction back on false. */
    @Override
    public boolean insert(Tx tx, LedgerEntry e) throws SQLException {
        long ts = e.at() > 0 ? e.at() : tx.now();
        String node = e.node() == null || e.node().isEmpty() ? tx.node() : e.node();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_ledger(op_id, idem_key, clan_id, uuid, kind, amount, state, step, audit_flag, week_id, slot, node, ts) "
                        + "VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?)")) {
            ps.setString(1, e.opId());
            ps.setString(2, e.idemKey());
            ps.setLong(3, e.clanId());
            ps.setString(4, Sql.str(e.uuid()));
            ps.setString(5, e.kind().name());
            ps.setLong(6, e.amount());
            ps.setString(7, e.state().name());
            ps.setInt(8, e.step());
            ps.setString(9, Sql.nz(e.auditFlag()));
            ps.setInt(10, e.weekId());
            ps.setInt(11, e.slot());
            ps.setString(12, node);
            ps.setLong(13, ts);
            ps.executeUpdate();
            return true;
        } catch (SQLException ex) {
            if (Sql.isDuplicate(ex)) return false;
            throw ex;
        }
    }

    @Override
    public Optional<LedgerEntry> byOpId(Tx tx, String opId) throws SQLException {
        return one(tx, "op_id", opId);
    }

    @Override
    public Optional<LedgerEntry> byIdem(Tx tx, String idemKey) throws SQLException {
        return one(tx, "idem_key", idemKey);
    }

    /** Compare-and-set on state. A blank auditFlag leaves the stored flag untouched. */
    @Override
    public boolean transition(Tx tx, String opId, LedgerState expected, LedgerState next, String auditFlag) throws SQLException {
        boolean setFlag = auditFlag != null && !auditFlag.isEmpty();
        String sql = "UPDATE clan_ledger SET state=?" + (setFlag ? ", audit_flag=?" : "") + " WHERE op_id=? AND state=?";
        try (PreparedStatement ps = tx.conn().prepareStatement(sql)) {
            int i = 1;
            ps.setString(i++, next.name());
            if (setFlag) ps.setString(i++, auditFlag.length() > 32 ? auditFlag.substring(0, 32) : auditFlag);
            ps.setString(i++, opId);
            ps.setString(i, expected.name());
            return ps.executeUpdate() == 1;
        }
    }

    @Override
    public boolean setStep(Tx tx, String opId, int step) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_ledger SET step=? WHERE op_id=?")) {
            ps.setInt(1, step);
            ps.setString(2, opId);
            return ps.executeUpdate() == 1;
        }
    }

    @Override
    public List<LedgerEntry> pendingForNode(Tx tx, String node, long olderThanTs) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + COLS + " FROM clan_ledger WHERE state='PENDING' AND node=? AND ts<? ORDER BY id")) {
            ps.setString(1, node);
            ps.setLong(2, olderThanTs);
            return list(ps);
        }
    }

    @Override
    public List<LedgerEntry> pendingOrphans(Tx tx, String exceptNode, long olderThanTs, long aliveSinceTs) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + COLS + " FROM clan_ledger WHERE state='PENDING' AND node<>? AND ts<? AND node NOT IN "
                        + "(SELECT node FROM clan_nodes WHERE last_seen>=?) ORDER BY id LIMIT 50")) {
            ps.setString(1, exceptNode);
            ps.setLong(2, olderThanTs);
            ps.setLong(3, aliveSinceTs);
            return list(ps);
        }
    }

    @Override
    public boolean adopt(Tx tx, String opId, String fromNode, String toNode) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("UPDATE clan_ledger SET node=? WHERE op_id=? AND node=? AND state='PENDING'")) {
            ps.setString(1, toNode);
            ps.setString(2, opId);
            ps.setString(3, fromNode);
            return ps.executeUpdate() == 1;
        }
    }

    @Override
    public List<LedgerEntry> needsReview(Tx tx, int limit) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + COLS + " FROM clan_ledger WHERE state='NEEDS_REVIEW' ORDER BY id LIMIT ?")) {
            ps.setInt(1, Math.max(1, limit));
            return list(ps);
        }
    }

    /**
     * Daily-cap check. Serialises concurrent deposits of the SAME player by locking that player's clan_players row (created if missing),
     * then sums PENDING and APPLIED deposits since {@code dayStartTs}. The lock is a primary-key point lock; clan_ledger has no uuid index
     * in V001, so this sum scans until a (uuid, kind, ts) index is added by a later migration (listed in the module hand-off).
     */
    @Override
    public long depositedSince(Tx tx, UUID uuid, long dayStartTs) throws SQLException {
        lockPlayer(tx, uuid);
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM clan_ledger WHERE uuid=? AND kind='DEPOSIT' AND state IN ('PENDING','APPLIED') AND ts>=?")) {
            ps.setString(1, uuid.toString());
            ps.setLong(2, dayStartTs);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    @Override
    public long spentSince(Tx tx, UUID uuid, LedgerKind kind, String idemPrefix, long sinceTs) throws SQLException {
        // the caller holds the clan row lock, which serialises every charge of that clan: no extra lock needed
        String like = idemPrefix + "%";   // callers pass a constant prefix without LIKE wildcards
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM clan_ledger WHERE uuid=? AND kind=? AND state='APPLIED' AND ts>=? AND idem_key LIKE ?")) {
            ps.setString(1, uuid.toString());
            ps.setString(2, kind.name());
            ps.setLong(3, sinceTs);
            ps.setString(4, like);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    @Override
    public long clanSpentSince(Tx tx, long clanId, LedgerKind kind, String idemPrefix, long sinceTs) throws SQLException {
        String like = idemPrefix + "%";   // constant prefix without LIKE wildcards
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT COALESCE(SUM(amount), 0) FROM clan_ledger WHERE clan_id=? AND kind=? AND state='APPLIED' AND ts>=? AND idem_key LIKE ?")) {
            ps.setLong(1, clanId);
            ps.setString(2, kind.name());
            ps.setLong(3, sinceTs);
            ps.setString(4, like);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0L; }
        }
    }

    @Override
    public List<LedgerEntry> byClan(Tx tx, long clanId, int limit) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT " + COLS + " FROM clan_ledger WHERE clan_id=? ORDER BY id DESC LIMIT ?")) {
            ps.setLong(1, clanId);
            ps.setInt(2, Math.max(1, limit));
            return list(ps);
        }
    }

    private static void lockPlayer(Tx tx, UUID uuid) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_players(uuid, name_cache, online_mode, playtime_s, last_seen) VALUES(?, '', 1, 0, 0) "
                        + "ON DUPLICATE KEY UPDATE uuid=uuid")) {
            ps.setString(1, uuid.toString());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT uuid FROM clan_players WHERE uuid=? FOR UPDATE")) {
            ps.setString(1, uuid.toString());
            try (ResultSet rs = ps.executeQuery()) { rs.next(); }
        }
    }

    private Optional<LedgerEntry> one(Tx tx, String column, String value) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT " + COLS + " FROM clan_ledger WHERE " + column + "=?")) {
            ps.setString(1, value);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(map(rs)) : Optional.empty(); }
        }
    }

    private static List<LedgerEntry> list(PreparedStatement ps) throws SQLException {
        List<LedgerEntry> out = new ArrayList<>();
        try (ResultSet rs = ps.executeQuery()) {
            while (rs.next()) out.add(map(rs));
        }
        return out;
    }

    private static LedgerEntry map(ResultSet rs) throws SQLException {
        return new LedgerEntry(rs.getLong("id"), rs.getString("op_id"), rs.getString("idem_key"), rs.getLong("clan_id"),
                Sql.uuid(rs.getString("uuid")), Sql.enumOf(LedgerKind.class, rs.getString("kind"), LedgerKind.ADMIN),
                rs.getLong("amount"), Sql.enumOf(LedgerState.class, rs.getString("state"), LedgerState.NEEDS_REVIEW),
                rs.getInt("step"), Sql.nz(rs.getString("audit_flag")), rs.getInt("week_id"), rs.getInt("slot"),
                Sql.nz(rs.getString("node")), rs.getLong("ts"));
    }
}
