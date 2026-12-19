package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.store.Daos;

/**
 * Factory for the JDBC DAO set. The DAOs are stateless: plain PreparedStatement, no caching, no threads, no commits.
 * Every method takes the {@code Tx} of the surrounding {@code Database.tx/read} body and therefore runs on the RiskersClans-DB thread.
 */
public final class JdbcDaos {
    private JdbcDaos() {}

    public static Daos create() {
        return new Daos(new JdbcClanDao(), new JdbcMemberDao(), new JdbcPlayerDao(), new JdbcSocialDao(), new JdbcReservationDao(),
                new JdbcEventDao(), new JdbcLedgerDao(), new JdbcPrizeDao(), new JdbcWeekDao(), new JdbcJobDao(), new JdbcSettingsDao(),
                new JdbcAuditDao(), new JdbcNodeDao());
    }
}
