package com.cobblegames.clans.shop;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.bank.BankMath;
import com.cobblegames.clans.bank.DefaultBankService;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.EventKind;
import com.cobblegames.clans.model.LedgerEntry;
import com.cobblegames.clans.model.LedgerKind;
import com.cobblegames.clans.model.LedgerState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tax.ClanRowEdit;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One transaction per purchase: member role re-read, clan row lock, officer daily cap, the shared bank charge (ledger TAGBUY row with idem
 * key {@code SHOP:<uuid>} stamped with the buyer; the ledger kind is a MariaDB ENUM, so no new kind = no migration) and the audit row
 * {@code shop.buy}. All JDBC on the DB thread; nothing here waits.
 */
public final class DefaultShopService implements ShopService {
    public static final String IDEM_PREFIX = "SHOP:";
    private static final UUID SYSTEM = new UUID(0L, 0L);

    private final Database db;
    private final Daos daos;
    private final Supplier<ClanSettings> settings;
    private final ShopCatalog catalog;
    private final AuditLog audit;
    private final Supplier<ZoneId> zone;
    private final Supplier<Boolean> writable;
    private final Consumer<Long> refresh;
    /** Per-node anti double click: one purchase in flight per player. */
    private final Set<UUID> buying = ConcurrentHashMap.newKeySet();

    public DefaultShopService(Database db, Daos daos, Supplier<ClanSettings> settings, ShopCatalog catalog, AuditLog audit,
                              Supplier<ZoneId> zone, Supplier<Boolean> writable, Consumer<Long> refresh) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.catalog = catalog;
        this.audit = audit;
        this.zone = zone;
        this.writable = writable;
        this.refresh = refresh;
    }

    @Override
    public Result<Long> quote(String item, int units) {
        ClanSettings s = settings.get();
        ShopCatalog.Entry e = catalog.find(item);
        if (e == null) return Result.err(ErrorCode.NOT_FOUND, "shop_item");
        if (units < 1 || units > ShopRules.maxUnits(s)) return Result.err(ErrorCode.LIMIT_REACHED, "shop_units:" + ShopRules.maxUnits(s));
        try {
            return Result.ok(ShopRules.cost(s, e.unitPrice(), units));
        } catch (ArithmeticException overflow) {
            return Result.err(ErrorCode.LIMIT_REACHED, "shop_units:" + ShopRules.maxUnits(s));
        }
    }

    @Override
    public CompletableFuture<Result<Receipt>> buy(Actor actor, String item, int units) {
        ClanSettings s = settings.get();
        if (!writable.get()) return done(Result.err(ErrorCode.NODE_READ_ONLY));
        if (s.frozenAll()) return done(Result.err(ErrorCode.MAINTENANCE));
        if (!ShopRules.enabled(s)) return done(Result.err(ErrorCode.STATE_FORBIDS, "shop_off"));
        ShopCatalog.Entry e = catalog.find(item);
        if (e == null) return done(Result.err(ErrorCode.NOT_FOUND, "shop_item"));
        Result<Long> q = quote(item, units);
        if (q instanceof Result.Err<Long> err) return done(Result.err(err.code(), err.detail()));
        long cost = ((Result.Ok<Long>) q).value();
        if (!buying.add(actor.uuid())) return done(Result.err(ErrorCode.COOLDOWN, "busy"));
        String opId = IDEM_PREFIX + UUID.randomUUID();
        CompletableFuture<Result<Receipt>> f;
        try {
            f = db.tx(tx -> buyTx(tx, actor, e, units, cost, opId, s));
        } catch (RuntimeException ex) {
            buying.remove(actor.uuid());
            throw ex;
        }
        return f.handle((r, ex) -> {
            buying.remove(actor.uuid());
            if (ex != null) {
                ClansMod.LOGGER.error("[RiskersClans] tienda del clan: compra {} fallo: {}", opId, ex.toString());
                return Result.<Receipt>err(ErrorCode.INTERNAL);
            }
            if (r instanceof Result.Ok<Receipt> ok) refresh.accept(ok.value().clanId());
            return r;
        });
    }

    private Result<Receipt> buyTx(Tx tx, Actor a, ShopCatalog.Entry e, int units, long cost, String opId, ClanSettings s) throws SQLException {
        Optional<MemberRow> m = daos.members().byUuid(tx, a.uuid());
        if (m.isEmpty()) return Result.err(ErrorCode.NOT_IN_CLAN);
        ClanRole role = m.get().role();                                   // role re-read inside the tx
        if (!ShopRules.canBuy(s, role)) return Result.err(ErrorCode.NO_PERMISSION, "shop_role");
        Optional<ClanRow> lc = daos.clans().lockById(tx, m.get().clanId());
        if (lc.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = lc.get();
        if (c.state() != ClanState.ACTIVE && c.state() != ClanState.GRACE) return Result.err(ErrorCode.STATE_FORBIDS, c.state().name());
        long cap = ShopRules.officerDailyMax(s);
        if (role != ClanRole.LEADER && cap > 0) {
            long used = daos.ledger().spentSince(tx, a.uuid(), LedgerKind.TAGBUY, IDEM_PREFIX, BankMath.dayStart(tx.now(), zone.get()));
            if (used + cost > cap) return Result.err(ErrorCode.LIMIT_REACHED, "shop_daily:" + Math.max(0L, cap - used));
        }
        long weekly = ShopRules.clanWeeklyMax(s);
        if (weekly > 0) {
            long usedWeek = daos.ledger().clanSpentSince(tx, c.id(), LedgerKind.TAGBUY, IDEM_PREFIX, ShopRules.weekStart(tx.now(), zone.get()));
            if (usedWeek + cost > weekly) return Result.err(ErrorCode.LIMIT_REACHED, "shop_weekly:" + Math.max(0L, weekly - usedWeek));
        }
        Result<ClanRow> charged = DefaultBankService.charge(tx, daos, s, c, LedgerKind.TAGBUY, cost, opId, a.uuid());
        if (charged instanceof Result.Err<ClanRow> err) return Result.err(err.code(), err.detail());
        ClanRow paid = ((Result.Ok<ClanRow>) charged).value();
        daos.clans().touch(tx, c.id(), EventKind.BANK);
        long fromDep = c.bankDep() - paid.bankDep();
        long fromPrize = c.bankPrize() - paid.bankPrize();
        JsonObject d = new JsonObject();
        d.addProperty("op", opId);
        d.addProperty("item", e.item());
        d.addProperty("units", units);
        d.addProperty("cost", cost);
        d.addProperty("fromDep", fromDep);
        d.addProperty("fromPrize", fromPrize);
        d.addProperty("buyer", a.name());
        d.addProperty("role", role.name());
        audit.appendInTx(tx, ActorKind.PLAYER, a.uuid(), c.id(), "shop.buy", d.toString());
        return Result.ok(new Receipt(opId, c.id(), e.item(), e.name(), units, cost, fromDep, fromPrize, paid.bankDep() + paid.bankPrize()));
    }

    @Override
    public CompletableFuture<Result<Long>> refund(Receipt r, String reason) {
        return db.tx(tx -> refundTx(tx, r, reason)).handle((res, ex) -> {
            if (ex != null) {
                ClansMod.LOGGER.error("[RiskersClans] tienda del clan: REEMBOLSO de {} fallo ({} por {} al clan {}): {}. Corregir con /clanadmin ajuste.",
                        r.opId(), r.cost(), r.item(), r.clanId(), ex.toString());
                return Result.<Long>err(ErrorCode.INTERNAL);
            }
            if (res instanceof Result.Ok<Long>) refresh.accept(r.clanId());
            return res;
        });
    }

    private Result<Long> refundTx(Tx tx, Receipt r, String reason) throws SQLException {
        Optional<ClanRow> lc = daos.clans().lockById(tx, r.clanId());
        if (lc.isEmpty()) return Result.err(ErrorCode.NOT_FOUND);
        ClanRow c = lc.get();
        String op = "REF:" + r.opId();
        LedgerEntry e = new LedgerEntry(0L, op, op, r.clanId(), SYSTEM, LedgerKind.REFUND, r.cost(), LedgerState.APPLIED, 0,
                "SHOP", 0, 0, tx.node(), tx.now());
        if (!daos.ledger().insert(tx, e)) return Result.err(ErrorCode.CONFLICT, "already_refunded");
        ClanRow after = ClanRowEdit.of(c).bankDep(c.bankDep() + r.fromDep()).bankPrize(c.bankPrize() + r.fromPrize()).build();
        ClanRowEdit.commit(tx, daos.clans(), c, after, EventKind.BANK);
        JsonObject d = new JsonObject();
        d.addProperty("op", r.opId());
        d.addProperty("item", r.item());
        d.addProperty("units", r.units());
        d.addProperty("cost", r.cost());
        d.addProperty("reason", reason == null ? "" : reason);
        audit.appendInTx(tx, ActorKind.SYSTEM, SYSTEM, r.clanId(), "shop.refund", d.toString());
        return Result.ok(r.cost());
    }

    private static <T> CompletableFuture<T> done(T v) { return CompletableFuture.completedFuture(v); }

    /** Refresh hook used by the module: the snapshot of that clan, fire and forget. */
    public static Consumer<Long> refreshWith(SyncService sync) {
        return id -> {
            try {
                sync.refreshClans(List.of(id)).whenComplete((v, e) -> {
                    if (e != null) ClansMod.LOGGER.warn("[RiskersClans] refresh tras compra de tienda fallo: {}", e.toString());
                });
            } catch (RuntimeException e) {
                ClansMod.LOGGER.warn("[RiskersClans] refresh tras compra de tienda no pudo lanzarse: {}", e.toString());
            }
        };
    }
}
