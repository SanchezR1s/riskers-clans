package com.cobblegames.clans.db;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** A DISPLAY node has no CREATE privilege: a non-designated node must never run DDL, and a missing clan_schema means "wait for the migrator". */
class MigrationRunnerNonMigratorTest {
    private static Connection fake(List<String> executed) {
        Statement st = (Statement) Proxy.newProxyInstance(Statement.class.getClassLoader(), new Class<?>[] {Statement.class}, (p, m, a) -> {
            if (m.getName().equals("execute")) { executed.add((String) a[0]); throw new SQLException("CREATE command denied", "42000", 1142); }
            if (m.getName().equals("executeQuery")) { executed.add((String) a[0]); throw new SQLException("Table doesn't exist", "42S02", 1146); }
            if (m.getName().equals("close")) return null;
            throw new UnsupportedOperationException(m.getName());
        });
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class}, (p, m, a) -> {
            if (m.getName().equals("createStatement")) return st;
            throw new UnsupportedOperationException(m.getName());
        });
    }

    @Test
    void nonDesignatedNodeWithoutCreatePrivilegeWaitsInsteadOfFailing() throws Exception {
        List<String> executed = new ArrayList<>();
        MigrationRunner.Outcome o = MigrationRunner.run(fake(executed), false, Migrations.ALL);
        assertEquals(MigrationRunner.Outcome.WAITING_FOR_MIGRATOR, o);
        assertFalse(executed.stream().anyMatch(s -> s.toUpperCase().startsWith("CREATE")), "no DDL from a non-migrator: " + executed);
        assertTrue(executed.stream().anyMatch(s -> s.contains("clan_schema")));
    }
}
