package com.cobblegames.clans.tax;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.membership.DisbandService;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.SyncService;

/**
 * Registers {@link TaxEngine}. Loaded on every node (the engine is a plain object; the weekly close only runs where the week module
 * holds the lease, and player-facing calls are gated by node mode inside the engine). It starts nothing: S4 is driven by the week module.
 */
public final class TaxModule implements ClansModule {
    @Override public String key() { return "tax"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        // Only services of EARLIER modules (sync, tag, membership) are required here.
        DisbandService disband = services.require(DisbandService.class);
        AuditLog audit = services.require(AuditLog.class);
        SyncService sync = services.require(SyncService.class);
        DefaultTaxEngine engine = new DefaultTaxEngine(ctx.db(), ctx.daos(), ctx.settings(), ctx.config(), disband, audit, sync);
        services.put(TaxEngine.class, engine);
        services.put(DefaultTaxEngine.class, engine);
    }
}
