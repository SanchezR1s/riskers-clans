package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.model.ClanState;
import org.junit.jupiter.api.Test;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqlHelpersTest {
    @Test
    void duplicateKeyDetectionMatchesMariaDbAndH2ButNotOtherIntegrityErrors() {
        assertTrue(Sql.isDuplicate(new SQLException("Duplicate entry", "23000", 1062)));
        assertTrue(Sql.isDuplicate(new SQLException("Unique index violation", "23505", 23505)));
        assertFalse(Sql.isDuplicate(new SQLException("Column 'x' cannot be null", "23000", 1048)));
        assertFalse(Sql.isDuplicate(new SQLException("Deadlock", "40001", 1213)));
        SQLException wrapped = new SQLException("outer", "HY000", 0, new SQLException("inner", "23000", 1062));
        assertTrue(Sql.isDuplicate(wrapped));
        SQLException chained = new SQLException("first", "HY000", 0);
        chained.setNextException(new SQLException("second", "23000", 1062));
        assertTrue(Sql.isDuplicate(chained));
    }

    @Test
    void uuidParsingIsForgiving() {
        UUID u = UUID.randomUUID();
        assertEquals(u, Sql.uuid(u.toString()));
        assertNull(Sql.uuid(""));
        assertNull(Sql.uuid(null));
        assertNull(Sql.uuid("not-a-uuid"));
        assertEquals(new UUID(0, 0), Sql.uuidOrZero("garbage"));
        assertEquals("", Sql.str(null));
    }

    @Test
    void chunkingKeepsOrderAndSizes() {
        List<Long> ids = new ArrayList<>();
        for (long i = 0; i < 1000; i++) ids.add(i);
        List<List<Long>> c = Sql.chunks(ids, Sql.IN_CHUNK);
        assertEquals(3, c.size());
        assertEquals(400, c.get(0).size());
        assertEquals(200, c.get(2).size());
        assertEquals(999L, c.get(2).get(199));
        assertTrue(Sql.chunks(List.<Long>of(), 10).isEmpty());
        assertEquals("?,?,?", Sql.marks(3));
        assertEquals("", Sql.marks(0));
    }

    @Test
    void enumParsingFallsBack() {
        assertEquals(ClanState.FROZEN, Sql.enumOf(ClanState.class, " FROZEN ", ClanState.ACTIVE));
        assertEquals(ClanState.ACTIVE, Sql.enumOf(ClanState.class, "NOPE", ClanState.ACTIVE));
        assertEquals(ClanState.ACTIVE, Sql.enumOf(ClanState.class, null, ClanState.ACTIVE));
        assertNull(Sql.enumOf(ClanState.class, "NOPE", null));
    }
}
