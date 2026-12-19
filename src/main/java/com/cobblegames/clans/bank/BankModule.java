package com.cobblegames.clans.bank;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.peer.EconomyPort;
import com.cobblegames.clans.sync.SyncService;

import com.cobblegames.clans.config.Tuning;

/**
 * Registers {@link BankService} and {@link ClanCreationService}. Loaded on every node (the services gate themselves by node mode and
 * the economy flag); only a node with {@code economyActive()} starts the 60 s recovery task of PENDING ledger rows.
 * The EconomyPort (Impactor, own RiskersClans-Economy thread) comes from {@code ctx.peers().economy()}; PeerLoader builds
 * {@code new ImpactorEconomyPort(cfg.economy.currency)} reflectively only when economy is active and Impactor is installed.
 */
public final class BankModule implements ClansModule {

    private volatile com.cobblegames.clans.util.Periodic recovery;

    @Override public String key() { return "bank"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        // Earlier modules only: sync (SyncService, AuditLog).
        SyncService sync = services.require(SyncService.class);
        AuditLog audit = services.require(AuditLog.class);
        EconomyPort econ = ctx.peers().economy();
        PendingOps ops = new PendingOps(ctx.db(), ctx.daos(), econ, sync, audit);
        DefaultBankService bank = new DefaultBankService(ctx.db(), ctx.daos(), ctx.settings(), ctx.config(), ctx.snapshot(),
                sync, audit, econ, ops);
        DefaultClanCreationService creation = new DefaultClanCreationService(ctx.db(), ctx.daos(), ctx.settings(), ctx.config(),
                ctx.snapshot(), audit, econ, ops, services);
        services.put(BankService.class, bank);
        services.put(ClanCreationService.class, creation);
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        ClansConfig cfg = ctx.cfg();
        if (!cfg.economyActive() || !cfg.nodeMode.runsWorkers) return;
        BankService bank = services.require(BankService.class);
        // Runs on the DB thread; recoverPending() itself never blocks (future continuations), so a slow Impactor cannot stall the DB thread.
        recovery = ctx.db().executor().periodic(() -> {
            try {
                bank.recoverPending().whenComplete((n, e) -> {
                    if (e != null) ClansMod.LOGGER.warn("[RiskersClans] recuperacion del ledger fallo: {}", e.toString());
                    else if (n != null && n > 0) ClansMod.LOGGER.info("[RiskersClans] recuperacion del ledger: {} filas conciliadas", n);
                });
            } catch (Throwable t) {
                ClansMod.LOGGER.warn("[RiskersClans] recuperacion del ledger no pudo lanzarse: {}", t.toString());
            }
        }, Tuning.current().ms(Tuning.BANK_RECOVERY_FIRST), () -> Tuning.current().ms(Tuning.BANK_RECOVERY_EVERY), 10_000L, 3_600_000L);
    }

    @Override
    public void stop() {
        com.cobblegames.clans.util.Periodic r = recovery;
        if (r != null) r.stop();
    }
}
