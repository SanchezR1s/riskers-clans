package com.cobblegames.clans.store.jdbc;

import com.cobblegames.clans.TestRows;
import com.cobblegames.clans.db.SqlSplitter;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ClanEvent;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.Invite;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MissionRow;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.NameReservation;
import com.cobblegames.clans.model.PrizeRow;
import com.cobblegames.clans.model.PrizeState;
import com.cobblegames.clans.store.Daos;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Runs the real SQL of every Jdbc*Dao against H2 in MariaDB mode with the REAL V001 schema. H2 is not MariaDB: when H2 cannot even create the
 * schema the tests are SKIPPED (assumption), they never pass vacuously and never fail for dialect reasons at schema level. Anything
 * that runs after the schema is created is asserted for real. Row-lock semantics (FOR UPDATE contention) are NOT covered here; that needs the rig.
 */
class JdbcDaosH2Test {
    private static Connection conn;
    private static String schemaProblem;
    private static long now = 10_000L;
    private final Daos daos = JdbcDaos.create();

    private static final String[] TABLES = {"clans", "clan_members", "clan_players", "clan_cooldowns", "clan_invites", "clan_requests",
            "clan_events", "clan_meta", "clan_ledger", "clan_weeks", "clan_week_clan", "clan_week_mission", "clan_week_member",
            "clan_progress_batches", "clan_event_dedup", "clan_prizes", "clan_jobs", "clan_settings", "clan_notices",
            "clan_name_reservations", "clan_bans", "clan_audit", "clan_nodes"};

    @BeforeAll
    static void schema() {
        try {
            conn = DriverManager.getConnection("jdbc:h2:mem:clans_dao;MODE=MariaDB;DB_CLOSE_DELAY=-1");
            String sql;
            try (InputStream in = JdbcDaosH2Test.class.getResourceAsStream("/db/migrations/V001__initial.sql")) {
                sql = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            }
            for (String stmt : SqlSplitter.split(sql)) {
                try (Statement st = conn.createStatement()) { st.execute(stmt); }
            }
        } catch (Exception e) {
            schemaProblem = e.toString();
        }
    }

    @AfterAll
    static void close() throws SQLException {
        if (conn != null) conn.close();
    }

    @BeforeEach
    void clean() throws SQLException {
        assumeTrue(schemaProblem == null, "H2 could not create the V001 schema: " + schemaProblem);
        for (String t : TABLES) {
            try (Statement st = conn.createStatement()) { st.execute("DELETE FROM " + t); }
        }
        now = 10_000L;
    }

    private static Tx tx() { return tx("n1"); }

    private static Tx tx(String node) {
        return new Tx() {
            @Override public Connection conn() { return conn; }
            @Override public long now() { return now; }
            @Override public String node() { return node; }
        };
    }

    private static UUID u(int n) { return TestRows.uuid(n); }

    // ---- clans, events, ids ----------------------------------------------------------------------------------------------------

    @Test
    void clanInsertUpdateTouchAndEvents() throws Exception {
        Tx t = tx();
        ClanRow c = TestRows.clan(10, "Alfa", 1, ClanState.ACTIVE, 1, u(1));
        daos.clans().insertWithId(t, c);
        assertEquals(c, daos.clans().byId(t, 10).orElseThrow());
        assertEquals(10L, daos.clans().byNameKey(t, "alfa").orElseThrow().id());

        // optimistic update: right version wins and bumps, stale version loses without side effects
        ClanRow edited = TestRows.clan(10, "Alfa", 2, ClanState.ACTIVE, 1, u(1));
        assertTrue(daos.clans().updateIfVersion(t, edited, 1));
        assertEquals(2, daos.clans().byId(t, 10).orElseThrow().level());
        assertEquals(2L, daos.clans().byId(t, 10).orElseThrow().version());
        assertFalse(daos.clans().updateIfVersion(t, edited, 1));
        assertEquals(2L, daos.clans().byId(t, 10).orElseThrow().version());

        assertEquals(3L, daos.clans().touch(t, 10, EventKind.MEMBERS));
        assertEquals(java.util.Map.of(10L, 3L), daos.clans().versions(t));

        List<ClanEvent> evs = daos.events().since(t, 0, Long.MAX_VALUE);
        assertEquals(List.of(1L, 2L, 3L), evs.stream().map(ClanEvent::version).toList());
        assertEquals(EventKind.MEMBERS, evs.get(2).kind());
        assertEquals(now, evs.get(0).at());
        assertEquals(evs.get(2).seq(), daos.events().maxSeq(t));

        // only live clans are loaded by the full-load query
        daos.clans().updateIfVersion(t, TestRows.clan(10, "Alfa", 2, ClanState.DISBANDED, 3, u(1)), 3);
        assertTrue(daos.clans().allLive(t).isEmpty());
        assertTrue(daos.clans().versions(t).isEmpty());
        assertEquals(1, daos.clans().byState(t, ClanState.DISBANDED).size());
    }

    @Test
    void allocatedIdsNeverCollideWithExistingClansOrReservations() throws Exception {
        Tx t = tx();
        daos.clans().insertWithId(t, TestRows.clan(50, "Mu", 1, ClanState.ACTIVE, 1, u(1)));
        long a = daos.clans().allocateId(t);
        long b = daos.clans().allocateId(t);
        assertTrue(a > 50, "first id above the highest clan: " + a);
        assertEquals(a + 1, b);
        assertTrue(daos.reservations().reserve(t, new NameReservation("nu", "tn", b + 10, u(2), 0)));
        assertEquals(b + 11, daos.clans().allocateId(t));
    }

    @Test
    void eventsSinceRereadsTheWindowAndTrimRecordsMinSeq() throws Exception {
        Tx t = tx();
        now = 100;
        long s1 = daos.events().append(t, 1, EventKind.CLAN, 1);
        now = 5_000;
        long s2 = daos.events().append(t, 1, EventKind.CLAN, 2);
        // seq above last OR ts inside the re-read window
        assertEquals(List.of(s2), daos.events().since(t, s1, 10_000).stream().map(ClanEvent::seq).toList());
        assertEquals(List.of(s1, s2), daos.events().since(t, s1, 100).stream().map(ClanEvent::seq).toList());
        assertEquals(0L, daos.events().minSeq(t));

        assertEquals(1, daos.events().trim(t, 1_000));
        assertEquals(s1, daos.events().minSeq(t));                  // highest purged seq
        assertEquals(0, daos.events().trim(t, 1_000));
        assertEquals(s1, daos.events().minSeq(t));
        assertEquals(s2, daos.events().maxSeq(t));
    }

    @Test
    void settingsVersionsIncreaseAndEmitSettingsEvents() throws Exception {
        Tx t = tx();
        daos.settings().set(t, "frozen_all", "true");
        daos.settings().set(t, "taxPerMember", "1500");
        daos.settings().set(t, "frozen_all", "false");
        var all = daos.settings().all(t);
        assertEquals("false", all.stream().filter(r -> r.key().equals("frozen_all")).findFirst().orElseThrow().value());
        long vTax = all.stream().filter(r -> r.key().equals("taxPerMember")).findFirst().orElseThrow().version();
        long vFrozen = all.stream().filter(r -> r.key().equals("frozen_all")).findFirst().orElseThrow().version();
        assertTrue(vFrozen > vTax && vTax > 0);
        assertEquals(List.of("frozen_all"), daos.settings().changedSince(t, vTax).stream().map(r -> r.key()).toList());
        List<ClanEvent> evs = daos.events().since(t, 0, Long.MAX_VALUE);
        assertEquals(3, evs.size());
        assertTrue(evs.stream().allMatch(e -> e.kind() == EventKind.SETTINGS && e.clanId() == 0));
        assertEquals(vFrozen, evs.get(2).version());
    }

    // ---- members and players ---------------------------------------------------------------------------------------------------

    @Test
    void membersJoinPlayersForFreshLastSeenAndPlaytime() throws Exception {
        Tx t = tx();
        MemberRow m = new MemberRow(u(7), 3, ClanRole.MEMBER, 50, 0, "", true, 0);
        assertTrue(daos.members().insert(t, m));
        assertFalse(daos.members().insert(t, new MemberRow(u(7), 4, ClanRole.MEMBER, 60, 0, "x", true, 0)));   // PK: one clan per player
        assertEquals(1, daos.members().count(t, 3));

        now = 7_000;
        daos.players().touch(t, u(7), "Neo", true, 120);
        now = 8_000;
        daos.players().touch(t, u(7), "", true, 30);               // blank name keeps the known one
        MemberRow back = daos.members().byUuid(t, u(7)).orElseThrow();
        assertEquals("Neo", back.nameCache());
        assertEquals(8_000L, back.lastSeen());
        assertEquals(150L, back.playtimeS());
        assertEquals(150L, daos.players().byUuid(t, u(7)).orElseThrow().playtimeS());

        assertTrue(daos.members().setRole(t, u(7), ClanRole.OFFICER));
        assertEquals(ClanRole.OFFICER, daos.members().byClan(t, 3).get(0).role());
        assertEquals(1, daos.members().byClanIds(t, List.of(3L, 99L)).size());
        assertEquals(1, daos.members().all(t).size());
        assertTrue(daos.members().delete(t, u(7)));
        assertFalse(daos.members().delete(t, u(7)));
    }

    // ---- ledger ----------------------------------------------------------------------------------------------------------------

    private static LedgerEntry ledger(String op, String idem, UUID who, long amount) {
        return new LedgerEntry(0, op, idem, 10, who, LedgerKind.DEPOSIT, amount, LedgerState.PENDING, 0, "", 20261019, 0, "n1", 0);
    }

    @Test
    void ledgerUniqueKeysAreTheIdempotencyGuard() throws Exception {
        Tx t = tx();
        assertTrue(daos.ledger().insert(t, ledger("op1", "DEP:op1", u(1), 5_000)));
        assertFalse(daos.ledger().insert(t, ledger("op1", "DEP:other", u(1), 5_000)));       // same op_id
        assertFalse(daos.ledger().insert(t, ledger("op2", "DEP:op1", u(1), 5_000)));         // same idem_key
        assertEquals(1, daos.ledger().byClan(t, 10, 10).size());

        assertTrue(daos.ledger().transition(t, "op1", LedgerState.PENDING, LedgerState.APPLIED, "ok"));
        assertFalse(daos.ledger().transition(t, "op1", LedgerState.PENDING, LedgerState.ABORTED, ""));
        LedgerEntry e = daos.ledger().byIdem(t, "DEP:op1").orElseThrow();
        assertEquals(LedgerState.APPLIED, e.state());
        assertEquals("ok", e.auditFlag());
        assertEquals("n1", e.node());
        assertEquals(now, e.at());

        assertTrue(daos.ledger().setStep(t, "op1", 2));
        assertEquals(2, daos.ledger().byOpId(t, "op1").orElseThrow().step());
    }

    @Test
    void dailyDepositSumCountsPendingAndAppliedOnly() throws Exception {
        Tx t = tx();
        daos.ledger().insert(t, ledger("a", "DEP:a", u(1), 1_000));
        daos.ledger().insert(t, ledger("b", "DEP:b", u(1), 2_000));
        daos.ledger().insert(t, ledger("c", "DEP:c", u(1), 4_000));
        daos.ledger().insert(t, ledger("d", "DEP:d", u(2), 8_000));
        daos.ledger().transition(t, "b", LedgerState.PENDING, LedgerState.APPLIED, "");
        daos.ledger().transition(t, "c", LedgerState.PENDING, LedgerState.ABORTED, "");
        assertEquals(3_000L, daos.ledger().depositedSince(t, u(1), 0));
        assertEquals(0L, daos.ledger().depositedSince(t, u(1), now + 1));
        assertEquals(8_000L, daos.ledger().depositedSince(t, u(2), 0));
        assertEquals(1, daos.ledger().pendingForNode(t, "n1", now + 1).stream().filter(x -> x.opId().equals("a")).count());
        assertTrue(daos.ledger().needsReview(t, 10).isEmpty());
    }

    // ---- prizes, jobs, reservations --------------------------------------------------------------------------------------------

    @Test
    void prizeQueueClaimRecoverAndFinish() throws Exception {
        Tx t = tx();
        PrizeRow p = new PrizeRow(0, 10, 20261019, u(1), "money", "{}", PrizeState.PENDING, 0, "", 0);
        assertTrue(daos.prizes().enqueue(t, p));
        assertFalse(daos.prizes().enqueue(t, p));                                         // UNIQUE(clan, week, kind, uuid)
        assertTrue(daos.prizes().enqueue(t, new PrizeRow(0, 10, 20261019, u(2), "money", "{}", PrizeState.PENDING, 0, "", 0)));

        PrizeRow claimed = daos.prizes().claimOne(t, "n1", now + 60, now).orElseThrow();
        assertEquals(PrizeState.SENDING, claimed.state());
        assertEquals(1, claimed.step());
        assertEquals(1, daos.prizes().queuePosition(t, daos.prizes().byState(t, PrizeState.PENDING, 5).get(0).id()));
        PrizeRow second = daos.prizes().claimOne(t, "n1", now + 60, now).orElseThrow();
        assertTrue(daos.prizes().claimOne(t, "n1", now + 60, now).isEmpty());

        assertTrue(daos.prizes().setStep(t, second.id(), 3, now + 60));
        now += 61;
        assertEquals(2, daos.prizes().recoverExpired(t, now));
        assertEquals(PrizeState.PENDING, daos.prizes().byId(t, claimed.id()).orElseThrow().state());      // step 1 goes back to the queue
        assertEquals(PrizeState.UNCERTAIN, daos.prizes().byId(t, second.id()).orElseThrow().state());     // step 3 may have been delivered

        assertFalse(daos.prizes().finish(t, claimed.id(), PrizeState.SENT));              // fenced: back in the queue, not SENDING by this node
        PrizeRow again = daos.prizes().claimOne(t, "n1", now + 60, now).orElseThrow();
        assertEquals(claimed.id(), again.id());
        assertFalse(daos.prizes().finish(tx("n2"), again.id(), PrizeState.SENT));         // fenced: another node cannot close n1's claim
        assertTrue(daos.prizes().finish(t, again.id(), PrizeState.SENT));
        assertEquals(1, daos.prizes().forPlayer(t, u(1), 10).size());
    }

    @Test
    void jobLeaseFencingByEpoch() throws Exception {
        Tx t = tx();
        long e1 = daos.jobs().acquire(t, 20261019, 1, "n1", now, 30).orElseThrow();
        assertEquals(1L, e1);
        assertTrue(daos.jobs().acquire(t, 20261019, 1, "n2", now + 5, 30).isEmpty());      // live lease held by n1
        assertTrue(daos.jobs().renew(t, 20261019, 1, e1, now + 5, 30));
        now += 100;
        long e2 = daos.jobs().acquire(t, 20261019, 1, "n2", now, 30).orElseThrow();        // expired: n2 takes over, epoch moves on
        assertEquals(2L, e2);
        assertFalse(daos.jobs().holdsEpoch(t, 20261019, 1, e1));
        assertTrue(daos.jobs().holdsEpoch(t, 20261019, 1, e2));
        assertFalse(daos.jobs().renew(t, 20261019, 1, e1, now, 30));
        daos.jobs().finish(t, 20261019, 1, e1, "DONE");                                    // fenced: no effect
        assertEquals("RUNNING", daos.jobs().forWeek(t, 20261019).get(0).state());
        daos.jobs().finish(t, 20261019, 1, e2, "DONE");
        now += 1_000;
        assertTrue(daos.jobs().acquire(t, 20261019, 1, "n1", now, 30).isEmpty());          // finished jobs are never re-acquired
    }

    @Test
    void reservationsClaimBothKeysAtomically() throws Exception {
        Tx t = tx();
        assertTrue(daos.reservations().reserve(t, new NameReservation("lobos", "lb", 1, u(1), now + 600)));
        assertFalse(daos.reservations().reserve(t, new NameReservation("lobos", "xx", 2, u(2), now + 600)));   // name taken
        assertFalse(daos.reservations().reserve(t, new NameReservation("otro", "lb", 2, u(2), now + 600)));    // tag taken
        assertTrue(daos.reservations().reserve(t, new NameReservation("lobos", "lb", 1, u(1), now + 900)));    // same clan retry
        assertEquals(now + 900, daos.reservations().byClanId(t, 1).orElseThrow().until());

        daos.clans().insertWithId(t, TestRows.clan(5, "Zorros", 1, ClanState.ACTIVE, 1, u(5)));
        assertFalse(daos.reservations().reserve(t, new NameReservation("zorros", "zz", 6, u(6), 0)));          // a clans row blocks too

        now += 1_000;                                                                                          // reservation expired
        assertTrue(daos.reservations().reserve(t, new NameReservation("lobos", "lb", 3, u(3), now + 600)));
        daos.reservations().release(t, 3);
        assertTrue(daos.reservations().byClanId(t, 3).isEmpty());
    }

    // ---- social, weekly --------------------------------------------------------------------------------------------------------

    @Test
    void invitesExpireAndAreOnlyReplacedWhenExpired() throws Exception {
        Tx t = tx();
        assertTrue(daos.social().putInvite(t, new Invite(1, u(9), u(1), now + 100)));
        assertFalse(daos.social().putInvite(t, new Invite(1, u(9), u(2), now + 500)));       // live one is kept
        assertEquals(u(1), daos.social().invite(t, 1, u(9)).orElseThrow().byUuid());
        now += 200;
        assertTrue(daos.social().invite(t, 1, u(9)).isEmpty());                              // expired rows are invisible
        assertTrue(daos.social().putInvite(t, new Invite(1, u(9), u(2), now + 500)));        // and replaceable
        assertEquals(u(2), daos.social().invitesFor(t, u(9)).get(0).byUuid());
        now += 1_000;
        assertTrue(daos.social().purgeExpired(t, now) >= 1);
        assertEquals(0, daos.social().deleteInvites(t, u(9)));
    }

    @Test
    void addProgressAppliesPerTypeCapAndLocksPlayerToFirstClan() throws Exception {
        Tx t = tx();
        int week = 20261019;
        daos.weeks().insertMissions(t, List.of(new MissionRow(10, week, 0, MissionType.GRAN_META, 1000, 0, 1),
                new MissionRow(10, week, 1, MissionType.CAPTURADORES, 100, 0, 2),
                new MissionRow(10, week, 2, MissionType.ENTRENADORES, 100, 0, 3)));
        daos.weeks().insertMissions(t, List.of(new MissionRow(10, week, 1, MissionType.CAPTURADORES, 999, 77, 9)));   // idempotent: no overwrite

        daos.weeks().addProgress(t, 10, week, u(1), MissionType.CAPTURADORES, 60, 100);
        daos.weeks().addProgress(t, 10, week, u(1), MissionType.CAPTURADORES, 60, 100);      // only 40 more fit under the cap
        daos.weeks().addProgress(t, 10, week, u(1), MissionType.CAPTURADORES, 60, 100);      // cap reached: nothing
        daos.weeks().addProgress(t, 10, week, u(1), MissionType.ENTRENADORES, 25, 100);
        daos.weeks().addProgress(t, 11, week, u(1), MissionType.ENTRENADORES, 25, 100);      // already counted for clan 10: ignored

        var members = daos.weeks().members(t, 10, week);
        assertEquals(1, members.size());
        assertEquals(125L, members.get(0).points());
        assertTrue(members.get(0).pointsByTypeJson().contains("\"CAPTURADORES\":100"));
        assertTrue(daos.weeks().members(t, 11, week).isEmpty());

        var ms = daos.weeks().missions(t, 10, week);
        assertEquals(125L, ms.get(0).progress());       // GRAN_META: everything
        assertEquals(100L, ms.get(1).progress());       // CAPTURADORES
        assertEquals(25L, ms.get(2).progress());        // ENTRENADORES
        assertEquals(100L, ms.get(1).target(), "second insertMissions must not overwrite");
    }

    @Test
    void batchAndDedupGuardsReturnFalseOnRepeat() throws Exception {
        Tx t = tx();
        assertTrue(daos.weeks().markBatch(t, "n1", "boot-a", 1, now));
        assertFalse(daos.weeks().markBatch(t, "n1", "boot-a", 1, now));
        assertTrue(daos.weeks().markBatch(t, "n1", "boot-b", 1, now));        // a restarted node uses a new boot id
        byte[] key = new byte[16];
        key[0] = 7;
        assertTrue(daos.weeks().dedup(t, 20261019, "capture", key));
        assertFalse(daos.weeks().dedup(t, 20261019, "capture", key));
        assertTrue(daos.weeks().dedup(t, 20261026, "capture", key));
    }

    @Test
    void auditAndNodesRoundTrip() throws Exception {
        Tx t = tx();
        daos.audit().append(t, new com.cobblegames.clans.model.AuditEntry(0, 0, "", u(1), com.cobblegames.clans.model.ActorKind.ADMIN, 10, "freeze", ""));
        var a = daos.audit().byClan(t, 10, 5);
        assertEquals(1, a.size());
        assertEquals("n1", a.get(0).node());
        assertEquals("{}", a.get(0).detailJson());
        now += 100;
        assertEquals(1, daos.audit().purgeOlderThan(t, now));

        daos.nodes().heartbeat(t, new com.cobblegames.clans.model.NodeRow("survival", "0.1.0", 1, "abc", 0));
        daos.nodes().heartbeat(t, new com.cobblegames.clans.model.NodeRow("survival", "0.1.1", 1, "def", 0));
        var nodes = daos.nodes().all(t);
        assertEquals(1, nodes.size());
        assertEquals("0.1.1", nodes.get(0).version());
    }

    @Test
    void reloadTokenRoundTrip() throws Exception {
        Tx t = tx();
        assertTrue(daos.nodes().reloadToken(t).isEmpty(), "no token until the first recargar todos");
        daos.nodes().requestReload(t, "tok-1");
        assertEquals("tok-1", daos.nodes().reloadToken(t).orElseThrow());
        daos.nodes().requestReload(t, "tok-2");
        assertEquals("tok-2", daos.nodes().reloadToken(t).orElseThrow(), "a new request overwrites the token");
    }
}
