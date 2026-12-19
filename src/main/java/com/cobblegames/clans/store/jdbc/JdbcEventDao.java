package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.store.EventDao;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * clan_events.
 * <p>min_seq semantics (stored in clan_meta): the HIGHEST seq that trim() has ever deleted. A node whose last applied seq is below it may
 * have missed deleted rows and must do a full reload; a node at or above it is safe. (The interface text says "lowest seq still retained";
 * the two differ by one, and the sync poller compares {@code last < minSeq}, which is exactly right for this definition.)
 */
public final class JdbcEventDao implements EventDao {
    static final String MIN_SEQ_KEY = "min_seq";
    /** Hard cap on one poll result; the poller loops because it advances last-seq by what it received. */
    static final int POLL_LIMIT = 20_000;

    @Override
    public long append(Tx tx, long clanId, EventKind kind, long version) throws SQLException {
        return Events.append(tx, clanId, kind, version);
    }

    @Override
    public List<ClanEvent> since(Tx tx, long lastSeq, long rereadFromTs) throws SQLException {
        List<ClanEvent> out = new ArrayList<>();
        try (PreparedStatement ps = tx.conn().prepareStatement(
                "SELECT seq, clan_id, kind, version, ts FROM clan_events WHERE seq>? OR ts>=? ORDER BY seq LIMIT " + POLL_LIMIT)) {
            ps.setLong(1, lastSeq);
            ps.setLong(2, rereadFromTs);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    EventKind kind = Sql.enumOf(EventKind.class, rs.getString(3), null);
                    if (kind == null) continue;     // a kind from a newer jar: ignore, the 5-minute reconcile covers it
                    out.add(new ClanEvent(rs.getLong(1), rs.getLong(2), kind, rs.getLong(4), rs.getLong(5)));
                }
            }
        }
        return out;
    }

    @Override
    public long maxSeq(Tx tx) throws SQLException {
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(seq), 0) FROM clan_events");
             ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getLong(1) : 0L;
        }
    }

    @Override
    public long minSeq(Tx tx) throws SQLException {
        return Meta.getLong(tx, MIN_SEQ_KEY, 0L);
    }

    @Override
    public int trim(Tx tx, long olderThanTs) throws SQLException {
        long highestDeleted;
        try (PreparedStatement ps = tx.conn().prepareStatement("SELECT COALESCE(MAX(seq), 0) FROM clan_events WHERE ts<?")) {
            ps.setLong(1, olderThanTs);
            try (ResultSet rs = ps.executeQuery()) { highestDeleted = rs.next() ? rs.getLong(1) : 0L; }
        }
        if (highestDeleted <= 0) return 0;
        // Record first: a crash between the two statements must never leave deleted rows without a matching min_seq.
        long previous = Meta.getLong(tx, MIN_SEQ_KEY, 0L);
        if (highestDeleted > previous) Meta.set(tx, MIN_SEQ_KEY, Long.toString(highestDeleted));
        try (PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_events WHERE seq<=? AND ts<?")) {
            ps.setLong(1, highestDeleted);
            ps.setLong(2, olderThanTs);
            return ps.executeUpdate();
        }
    }
}
