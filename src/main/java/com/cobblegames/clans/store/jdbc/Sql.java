package com.cobblegames.clans.store.jdbc;

import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

/** Small JDBC helpers shared by the Jdbc*Dao classes. Package-private: nothing outside store.jdbc may build SQL. */
final class Sql {
    private Sql() {}

    /** Largest IN (...) list we send in one statement. */
    static final int IN_CHUNK = 400;

    /** True on the H2 test database (no shared row lock there). */
    static boolean isH2(java.sql.Connection c) {
        try { return "H2".equalsIgnoreCase(c.getMetaData().getDatabaseProductName()); }
        catch (SQLException e) { return false; }
    }

    static String str(UUID u) { return u == null ? "" : u.toString(); }

    /** Blank or unparsable becomes null (ledger/prize/invite rows may carry no player). */
    static UUID uuid(String s) {
        if (s == null || s.isBlank()) return null;
        try { return UUID.fromString(s.trim()); } catch (IllegalArgumentException e) { return null; }
    }

    static UUID uuidOrZero(String s) {
        UUID u = uuid(s);
        return u == null ? new UUID(0L, 0L) : u;
    }

    /** Unique-key violation: MariaDB error 1062, H2 and SQL-standard state 23505. Not-null (1048) and FK violations are NOT duplicates. */
    static boolean isDuplicate(SQLException e) {
        for (SQLException c = e; c != null; c = c.getNextException()) {
            if (c.getErrorCode() == 1062 || "23505".equals(c.getSQLState())) return true;
        }
        Throwable cause = e.getCause();
        return cause instanceof SQLException se && se != e && isDuplicate(se);
    }

    static String marks(int n) {
        StringBuilder sb = new StringBuilder(n * 2);
        for (int i = 0; i < n; i++) { if (i > 0) sb.append(','); sb.append('?'); }
        return sb.toString();
    }

    static <T> List<List<T>> chunks(Collection<T> all, int size) {
        List<List<T>> out = new ArrayList<>();
        List<T> cur = new ArrayList<>(Math.min(size, all.size()));
        for (T t : all) {
            cur.add(t);
            if (cur.size() == size) { out.add(cur); cur = new ArrayList<>(); }
        }
        if (!cur.isEmpty()) out.add(cur);
        return out;
    }

    static <E extends Enum<E>> E enumOf(Class<E> type, String s, E fallback) {
        if (s == null) return fallback;
        try { return Enum.valueOf(type, s.trim()); } catch (IllegalArgumentException e) { return fallback; }
    }

    static void setLongs(PreparedStatement ps, int from, Collection<Long> ids) throws SQLException {
        int i = from;
        for (Long id : ids) ps.setLong(i++, id);
    }

    static String nz(String s) { return s == null ? "" : s; }
}
