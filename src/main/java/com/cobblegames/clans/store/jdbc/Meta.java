package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/** clan_meta access: tiny key/value table for counters (id and settings-version allocators) and min_seq. */
final class Meta {
    private Meta() {}

    static Optional<String> get(Tx tx, String key) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT meta_value FROM clan_meta WHERE meta_key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? Optional.of(rs.getString(1)) : Optional.empty(); }
        }
    }

    static long getLong(Tx tx, String key, long dflt) throws SQLException {
        return get(tx, key).map(s -> parse(s, dflt)).orElse(dflt);
    }

    static void set(Tx tx, String key, String value) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "INSERT INTO clan_meta(meta_key, meta_value) VALUES(?, ?) ON DUPLICATE KEY UPDATE meta_value=VALUES(meta_value)")) {
            ps.setString(1, key);
            ps.setString(2, value);
            ps.executeUpdate();
        }
    }

    /** Creates the row with {@code initial} when absent. Safe under concurrency (the loser sees a duplicate and carries on). */
    static void ensure(Tx tx, String key, String initial) throws SQLException {
        if (get(tx, key).isPresent()) return;
        try (PreparedStatement ps = tx.conn().prepareStatement("INSERT INTO clan_meta(meta_key, meta_value) VALUES(?, ?) "
                        + "ON DUPLICATE KEY UPDATE meta_key=meta_key")) {
            ps.setString(1, key);
            ps.setString(2, initial);
            ps.executeUpdate();
        }
    }

    /**
     * Serialised counter: locks the meta row (FOR UPDATE), returns max(current, floor) + 1 and stores it. Two concurrent callers are
     * ordered by the row lock, so the values are strictly increasing in commit order (settings watermark, clan id allocator).
     */
    static long next(Tx tx, String key, long floor) throws SQLException {
        ensure(tx, key, "0");
        long cur;
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT meta_value FROM clan_meta WHERE meta_key=? FOR UPDATE")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) { cur = rs.next() ? parse(rs.getString(1), 0L) : 0L; }
        }
        long n = Math.max(cur, floor) + 1;
        set(tx, key, Long.toString(n));
        return n;
    }

    private static long parse(String s, long dflt) {
        try { return Long.parseLong(s.trim()); } catch (RuntimeException e) { return dflt; }
    }
}
