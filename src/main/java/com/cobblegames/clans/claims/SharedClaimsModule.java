package com.cobblegames.clans.claims;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.jdbc.JdbcSharedClaimDao;
import net.fabricmc.loader.api.FabricLoader;

import com.cobblegames.clans.config.Tuning;

/**
 * Flan claim sharing. Loaded on writer nodes (FULL). Registers {@link SharedClaimService} always (it does not need Flan) and the
 * {@link ClaimLocator} only when Flan is installed; binds the snapshot for the permission listener. start() loads the index off-thread and
 * re-sweeps every 60 s (drops shares whose owner left the clan; the access check already ignores them instantly, this only tidies the table).
 */
public final class SharedClaimsModule implements ClansModule {
    private com.cobblegames.clans.util.Periodic sweep;

    @Override public String key() { return "claims"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.allowsWrites; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        DefaultSharedClaimService svc = new DefaultSharedClaimService(ctx.db(), ctx.daos(), new JdbcSharedClaimDao(),
                services.require(AuditLog.class), SharedClaimsState::publish);
        services.put(SharedClaimService.class, svc);
        SharedClaimsState.bind(ctx.snapshot());
        if (FabricLoader.getInstance().isModLoaded("flan")) {
            ClaimLocator locator = FlanSupport.newLocator();
            if (locator != null) services.put(ClaimLocator.class, locator);
        }
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        SharedClaimService svc = services.require(SharedClaimService.class);
        Runnable task = () -> svc.reload().exceptionally(e -> {
            ClansMod.LOGGER.debug("[RiskersClans] claims compartidos: {}", e.toString());
            return null;
        });
        task.run();
        sweep = ctx.db().executor().periodic(task, 60_000L, () -> Tuning.current().ms(Tuning.CLAIMS_SWEEP), 10_000L, 3_600_000L);
    }

    @Override
    public void stop() {
        if (sweep != null) sweep.stop();
        SharedClaimsState.reset();
    }
}
