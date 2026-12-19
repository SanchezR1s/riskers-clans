package com.cobblegames.clans.tax;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.db.TxBody;
import com.cobblegames.clans.membership.DisbandService;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.store.ClanDao;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.JobDao;
import com.cobblegames.clans.store.LedgerDao;
import com.cobblegames.clans.store.MemberDao;
import com.cobblegames.clans.store.WeekDao;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** State-machine tests of the weekly tax against in-memory DAOs (no DB, no Minecraft). */
class TaxEngineTest {
    static final ZoneId CL = ZoneId.of("America/Santiago");
    static final UUID LEADER = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
    static final int T1 = 20261026;

    // ---- in-memory world
    final Map<Long, ClanRow> clans = new HashMap<>();
    final Map<String, LedgerEntry> ledgerByOp = new HashMap<>();
    final Map<String, LedgerEntry> ledgerByIdem = new HashMap<>();
    final Map<UUID, MemberRow> members = new HashMap<>();
    final List<String> audits = new ArrayList<>();
    final List<Long> disbanded = new ArrayList<>();
    final List<Long> refreshed = new ArrayList<>();
    int memberCount = 10;
    boolean fenceHolds = true;
    long nowSeconds = ZonedDateTime.of(2026, 10, 26, 0, 10, 0, 0, CL).toEpochSecond();
    SettingsHolder settings = new SettingsHolder();
    DefaultTaxEngine engine;

    @TempDir Path tmp;

    @BeforeEach
    void setUp() throws Exception {
        Files.writeString(tmp.resolve("config.json"), "{\"nodeMode\":\"FULL\",\"nodeId\":\"test\"}");
        ConfigManager cm = new ConfigManager(tmp);
        cm.loadInitial();
        Database db = new Database() {
            @Override public <T> CompletableFuture<T> tx(TxBody<T> body) {
                try { return CompletableFuture.completedFuture(body.run(TaxEngineTest.this.tx())); } catch (Throwable t) { return CompletableFuture.failedFuture(t); }
            }
            @Override public <T> CompletableFuture<T> read(TxBody<T> body) { return tx(body); }
            @Override public DbExecutor executor() { return null; }
            @Override public DbClock clock() { return null; }
            @Override public String nodeId() { return "test"; }
        };
        Daos daos = new Daos(clanDao(), memberDao(), null, null, null, null, ledgerDao(), null, weekDao(), jobDao(), null, null, null);
        AuditLog audit = new AuditLog() {
            @Override public CompletableFuture<Void> append(ActorKind k, UUID a, long c, String action, String d) {
                audits.add(action); return CompletableFuture.completedFuture(null);
            }
            @Override public void appendInTx(Tx tx, ActorKind k, UUID a, long c, String action, String d) { audits.add(action); }
        };
        DisbandService disband = new DisbandService() {
            @Override public void disbandInTx(Tx tx, ClanRow c, String reason) {
                disbanded.add(c.id());
                clans.put(c.id(), ClanRowEdit.of(c).state(ClanState.DISBANDED).build());
            }
            @Override public CompletableFuture<Result<Ack>> restore(Actor admin, long clanId) { return null; }
        };
        SyncService sync = (SyncService) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{SyncService.class},
                (p, m, a) -> {
                    if (m.getName().equals("refreshClans")) { refreshed.addAll((Collection<Long>) a[0]); return CompletableFuture.completedFuture(null); }
                    return null;
                });
        engine = new DefaultTaxEngine(db, daos, settings, cm, disband, audit, sync);
        clans.put(1L, clan(1L, 1, 100_000, 0));
        members.put(LEADER, new MemberRow(LEADER, 1L, ClanRole.LEADER, 0, 0, "leader", true, 0));
    }

    // ---- scenarios

    @Test
    void paysPrizeFirstAndWritesOneLedgerRow() throws Exception {
        clans.put(1L, clan(1L, 1, 40_000, 10_000));
        assertEquals(TaxOutcome.PAID, close(1L, T1));
        ClanRow c = clans.get(1L);
        assertEquals(0, c.bankPrize());
        assertEquals(40_000 - 20_000, c.bankDep());         // 30.000 due: 10.000 prize + 20.000 dep
        assertEquals(T1, c.taxPaidWeek());
        assertEquals(ClanState.ACTIVE, c.state());
        assertTrue(ledgerByIdem.containsKey("TAX:1:" + T1));
        assertEquals(30_000, ledgerByIdem.get("TAX:1:" + T1).amount());
        assertEquals(LedgerKind.TAX, ledgerByIdem.get("TAX:1:" + T1).kind());
    }

    @Test
    void taxDueColumnReflectsThePaidBill() throws Exception {
        clans.put(1L, clan(1L, 1, 40_000, 10_000));
        assertEquals(TaxOutcome.PAID, close(1L, T1));
        assertEquals(30_000L, weekRows.get(T1 + ":1").taxDue());
    }

    @Test
    void taxDueColumnReflectsAMissedBillAndKeepsTheRestOfTheRow() throws Exception {
        clans.put(1L, clan(1L, 1, 0, 0));
        weekRows.put(T1 + ":1", new com.cobblegames.clans.model.ClanWeekRow(T1, 1L, com.cobblegames.clans.model.Division.SILVER, 7, 0L, 12.5, 3, 9L, "{\"x\":1}"));
        assertEquals(TaxOutcome.MISSED, close(1L, T1));
        com.cobblegames.clans.model.ClanWeekRow r = weekRows.get(T1 + ":1");
        assertEquals(30_000L, r.taxDue());
        assertEquals(7, r.memberSnapshotN());
        assertEquals(12.5, r.score());
        assertEquals(9L, r.rivalId());
    }

    @Test
    void secondRunOfTheSameWeekChargesNothing() throws Exception {
        assertEquals(TaxOutcome.PAID, close(1L, T1));
        long bank = clans.get(1L).bankTotal();
        assertEquals(TaxOutcome.ALREADY_DONE, close(1L, T1));
        assertEquals(bank, clans.get(1L).bankTotal());
        assertEquals(1, ledgerByIdem.size());
    }

    @Test
    void duplicateIdemKeyWithStaleClanRowStillChargesNothing() throws Exception {
        // a previous runner inserted the ledger row but the clan row still says "unpaid": the insert fails, the clan stays untouched
        ledgerByIdem.put("TAX:1:" + T1, null);
        ledgerByOp.put("TAX:1:" + T1, null);
        long bank = clans.get(1L).bankTotal();
        assertEquals(TaxOutcome.ALREADY_DONE, close(1L, T1));
        assertEquals(bank, clans.get(1L).bankTotal());
    }

    @Test
    void missesWalkTheLadderAndDisbandOnlyWhenAllowed() throws Exception {
        clans.put(1L, clan(1L, 1, 0, 0));
        int w = T1;
        assertEquals(TaxOutcome.MISSED, close(1L, w));
        assertEquals(ClanState.GRACE, clans.get(1L).state());
        w = TaxMath.nextWeek(w);
        assertEquals(TaxOutcome.MISSED, close(1L, w));
        assertEquals(ClanState.FROZEN, clans.get(1L).state());
        assertTrue(clans.get(1L).frozenAt() > 0);
        w = TaxMath.nextWeek(w);
        assertEquals(TaxOutcome.MISSED, close(1L, w));
        assertEquals(ClanState.FROZEN, clans.get(1L).state());
        w = TaxMath.nextWeek(w);
        assertEquals(TaxOutcome.DISBAND_FLAGGED, close(1L, w));           // autoDisband defaults to false
        assertEquals(ClanState.FROZEN, clans.get(1L).state());
        assertEquals(4, clans.get(1L).unpaidWeeks());
        assertEquals(0, clans.get(1L).debt());                             // no accumulating debt, ever
        assertTrue(disbanded.isEmpty());
        assertTrue(audits.contains("TAX_DISBAND_FLAG"));
    }

    @Test
    void fourthMissDisbandsWithAutoDisband() throws Exception {
        settings.publish(new ClanSettings(Map.of("autoDisband", "true")));
        clans.put(1L, clan(1L, 1, 0, 0));
        int w = T1;
        for (int i = 0; i < 3; i++) { assertEquals(TaxOutcome.MISSED, close(1L, w)); w = TaxMath.nextWeek(w); }
        assertEquals(TaxOutcome.DISBANDED, close(1L, w));
        assertEquals(List.of(1L), disbanded);
        assertEquals(ClanState.DISBANDED, clans.get(1L).state());
    }

    @Test
    void aMissCannotBeCountedTwiceForTheSameWeek() throws Exception {
        clans.put(1L, clan(1L, 1, 0, 0));
        assertEquals(TaxOutcome.MISSED, close(1L, T1));
        assertEquals(TaxOutcome.ALREADY_DONE, close(1L, T1));
        assertEquals(1, clans.get(1L).unpaidWeeks());
        assertEquals(1, ledgerByIdem.size());
        assertEquals(LedgerKind.TAX_MISSED, ledgerByIdem.get("TAXMISS:1:" + T1).kind());
    }

    @Test
    void foundingSeasonAndPauseSkipWithoutDebt() throws Exception {
        ClanRow c = clan(1L, 1, 0, 0);
        clans.put(1L, ClanRowEdit.of(c).taxHolidayUntil(nowSeconds + 3600).build());
        assertEquals(TaxOutcome.SKIPPED_HOLIDAY, close(1L, T1));
        assertEquals(0, clans.get(1L).unpaidWeeks());
        assertTrue(ledgerByIdem.isEmpty());
        nowSeconds += 7200;   // holiday over
        assertEquals(TaxOutcome.MISSED, close(1L, T1));
    }

    @Test
    void tenMembersLevelOneCostThirtyThousand() throws Exception {
        clans.put(1L, clan(1L, 1, 30_000, 0));
        assertEquals(TaxOutcome.PAID, close(1L, T1));
        assertEquals(0, clans.get(1L).bankTotal());
        clans.put(1L, clan(1L, 1, 29_999, 0));
        assertEquals(TaxOutcome.MISSED, close(1L, TaxMath.nextWeek(T1)));
    }

    @Test
    void disbandedClansAndGlobalFreezeAreSkipped() throws Exception {
        clans.put(1L, ClanRowEdit.of(clan(1L, 1, 0, 0)).state(ClanState.DISBANDED).build());
        assertEquals(TaxOutcome.SKIPPED_STATE, close(1L, T1));
        clans.put(1L, clan(1L, 1, 0, 0));
        settings.publish(new ClanSettings(Map.of("frozen_all", "true")));
        // frozen_all must fail the step (retried after the unfreeze), never skip it as if it were done
        assertThrows(IllegalStateException.class, () -> close(1L, T1));
        assertEquals(0, clans.get(1L).unpaidWeeks());
    }

    @Test
    void staleLeaseOwnerIsFencedOffAndNothingChanges() {
        fenceHolds = false;
        long bank = clans.get(1L).bankTotal();
        try {
            close(1L, T1);
            throw new AssertionError("expected fencing failure");
        } catch (IllegalStateException expected) {
            assertEquals(bank, clans.get(1L).bankTotal());
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void threeMissesThenPayNowGoesBackToActiveWithoutDebt() throws Exception {
        clans.put(1L, clan(1L, 1, 0, 0));
        int w = T1;
        for (int i = 0; i < 3; i++) { assertEquals(TaxOutcome.MISSED, close(1L, w)); w = TaxMath.nextWeek(w); }
        assertEquals(ClanState.FROZEN, clans.get(1L).state());

        // not enough bank yet
        Result<Ack> poor = engine.payCurrentWeek(new Actor(LEADER, "leader", true, false)).get();
        assertEquals(ErrorCode.INSUFFICIENT_FUNDS, ((Result.Err<Ack>) poor).code());

        clans.put(1L, ClanRowEdit.of(clans.get(1L)).bankDep(60_000).build());
        nowSeconds = ZonedDateTime.of(2026, 11, 11, 18, 0, 0, 0, CL).toEpochSecond();   // Wednesday of week 20261109
        Result<Ack> ok = engine.payCurrentWeek(new Actor(LEADER, "leader", true, false)).get();
        assertTrue(ok.isOk());
        ClanRow c = clans.get(1L);
        assertEquals(ClanState.ACTIVE, c.state());
        assertEquals(0, c.unpaidWeeks());
        assertEquals(0, c.debt());
        assertEquals(20261109, c.taxPaidWeek());
        assertEquals(30_000, 60_000 - c.bankDep());                         // ONE week only, not the three missed ones
        assertEquals(List.of(1L), refreshed);

        // paying twice is refused and charges nothing
        Result<Ack> again = engine.payCurrentWeek(new Actor(LEADER, "leader", true, false)).get();
        assertFalse(again.isOk());
        assertEquals(30_000, 60_000 - clans.get(1L).bankDep());
    }

    @Test
    void membersCannotPayNowButOfficersCan() throws Exception {
        clans.put(1L, ClanRowEdit.of(clan(1L, 1, 100_000, 0)).state(ClanState.GRACE).unpaidWeeks(1).build());
        UUID member = UUID.fromString("00000000-0000-0000-0000-0000000000b2");
        UUID officer = UUID.fromString("00000000-0000-0000-0000-0000000000b3");
        members.put(member, new MemberRow(member, 1L, ClanRole.MEMBER, 0, 0, "m", true, 0));
        members.put(officer, new MemberRow(officer, 1L, ClanRole.OFFICER, 0, 0, "o", true, 0));
        Result<Ack> denied = engine.payCurrentWeek(new Actor(member, "m", true, false)).get();
        assertEquals(ErrorCode.NO_PERMISSION, ((Result.Err<Ack>) denied).code());
        assertTrue(engine.payCurrentWeek(new Actor(officer, "o", true, false)).get().isOk());
        assertEquals(ClanState.ACTIVE, clans.get(1L).state());
    }

    @Test
    void pauseSkipsExactlyOneCloseAndOnlyOncePerTwelveWeeks() throws Exception {
        assertTrue(engine.pauseTax(new Actor(LEADER, "leader", true, false)).get().isOk());
        long until = clans.get(1L).taxHolidayUntil();
        // calendar-aware: ends 30 min after the NEXT Monday 00:10 close (nowSeconds is Monday 00:10 itself, so the next one is a week later)
        assertEquals(nowSeconds + TaxMath.WEEK_SECONDS + 1800L, until);
        Result<Ack> second = engine.pauseTax(new Actor(LEADER, "leader", true, false)).get();
        assertFalse(second.isOk());
        nowSeconds += 6 * 86400L;
        assertEquals(TaxOutcome.SKIPPED_HOLIDAY, close(1L, T1));
        nowSeconds += 7 * 86400L;
        assertEquals(TaxOutcome.PAID, close(1L, TaxMath.nextWeek(T1)));
    }

    // ---- helpers

    TaxOutcome close(long clanId, int weekT) throws Exception {
        return engine.closeWeek(tx(), clanId, weekT, 1L, false);
    }

    static ClanRow clan(long id, int level, long dep, long prize) {
        return new ClanRow(id, "Name" + id, "name" + id, "TAG", "tag" + id, "{}", "{}",
                ClanState.ACTIVE, 0, 0, 0, 0L,
                level, 0L, 0, dep, prize,
                LEADER, 0, 0L, "",
                Recruiting.REQUEST, "", 0, 0, "", 0L,
                0L, 0L, 0L, 0L,
                0L, 0L, 0L, 0L, 0L, 1L);
    }

    Tx tx() {
        return new Tx() {
            @Override public Connection conn() { return null; }
            @Override public long now() { return nowSeconds; }
            @Override public String node() { return "test"; }
        };
    }

    @SuppressWarnings("unchecked")
    static <T> T fake(Class<T> type, InvocationHandler h) {
        return (T) Proxy.newProxyInstance(TaxEngineTest.class.getClassLoader(), new Class<?>[]{type}, (p, m, a) -> {
            Object r = h.invoke(p, m, a);
            if (r != null) return r;
            Class<?> rt = m.getReturnType();
            if (rt == Optional.class) return Optional.empty();
            if (rt == boolean.class) return false;
            if (rt == int.class) return 0;
            if (rt == long.class) return 0L;
            if (rt == List.class) return List.of();
            return null;
        });
    }

    ClanDao clanDao() {
        return fake(ClanDao.class, (p, m, a) -> {
            switch (m.getName()) {
                case "lockById":
                case "byId":
                    return Optional.ofNullable(clans.get((Long) a[1]));
                case "updateIfVersion": {
                    ClanRow row = (ClanRow) a[1];
                    ClanRow cur = clans.get(row.id());
                    if (cur == null || cur.version() != (Long) a[2]) return false;
                    clans.put(row.id(), withVersion(row, cur.version() + 1));
                    return true;
                }
                case "touch": {
                    ClanRow cur = clans.get((Long) a[1]);
                    clans.put(cur.id(), withVersion(cur, cur.version() + 1));
                    return cur.version() + 1;
                }
                default:
                    return null;
            }
        });
    }

    static ClanRow withVersion(ClanRow b, long v) {
        return new ClanRow(b.id(), b.name(), b.nameKey(), b.tagText(), b.tagKey(), b.tagSpecJson(), b.tagRenderJson(),
                b.state(), b.unpaidWeeks(), b.lastUnpaidWeek(), b.taxPaidWeek(), b.debt(),
                b.level(), b.xp(), b.xpAppliedWeek(), b.bankDep(), b.bankPrize(),
                b.leaderUuid(), b.leaderTier(), b.tierGraceUntil(), b.selectedByRank(),
                b.recruiting(), b.motto(), b.streak(), b.bestStreak(), b.weeklyEffect(), b.weeklyEffectUntil(),
                b.tagChangedAt(), b.leaderChangedAt(), b.leaderXferUntil(), b.dissolveRequestedAt(),
                b.taxHolidayUntil(), b.taxPauseUsedAt(), b.createdAt(), b.frozenAt(), b.disbandedAt(), v);
    }

    MemberDao memberDao() {
        return fake(MemberDao.class, (p, m, a) -> {
            switch (m.getName()) {
                case "byUuid": return Optional.ofNullable(members.get((UUID) a[1]));
                case "count": return memberCount;
                default: return null;
            }
        });
    }

    LedgerDao ledgerDao() {
        return fake(LedgerDao.class, (p, m, a) -> {
            if (m.getName().equals("insert")) {
                LedgerEntry e = (LedgerEntry) a[1];
                if (ledgerByIdem.containsKey(e.idemKey()) || ledgerByOp.containsKey(e.opId())) return false;
                ledgerByIdem.put(e.idemKey(), e);
                ledgerByOp.put(e.opId(), e);
                return true;
            }
            return null;
        });
    }

    final Map<String, com.cobblegames.clans.model.ClanWeekRow> weekRows = new HashMap<>();

    WeekDao weekDao() {
        return fake(WeekDao.class, (p, m, a) -> {
            switch (m.getName()) {
                case "clanWeek": return Optional.ofNullable(weekRows.get(a[1] + ":" + a[2]));
                case "upsertClanWeek": {
                    com.cobblegames.clans.model.ClanWeekRow r = (com.cobblegames.clans.model.ClanWeekRow) a[1];
                    weekRows.put(r.weekId() + ":" + r.clanId(), r);
                    return null;
                }
                default: return null;
            }
        });
    }

    JobDao jobDao() {
        return fake(JobDao.class, (p, m, a) -> m.getName().equals("holdsEpoch") ? (Object) fenceHolds : null);
    }
}
