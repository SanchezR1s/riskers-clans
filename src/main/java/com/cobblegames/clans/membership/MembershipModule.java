package com.cobblegames.clans.membership;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tag.TierResolver;

import java.util.Optional;
import com.cobblegames.clans.config.Tuning;
import java.util.function.Supplier;

/**
 * Registers ClanService, DisbandService and MembershipMaintenance. Needs sync (SyncService, AuditLog) which initialises earlier;
 * TierResolver (tag module) and Notifier (command module, initialised LATER) are looked up lazily at call time and may be absent.
 * The maintenance job is scheduled on the DB thread of workers nodes only (every 10 minutes).
 */
public final class MembershipModule implements ClansModule {

    private volatile DefaultMembershipMaintenance maintenance;
    private volatile com.cobblegames.clans.util.Periodic job;

    @Override public String key() { return "membership"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        if (ctx.daos() == null) throw new UnsupportedOperationException("RiskersClans: module 'membership' needs the store module (no DAOs)");
        SyncService sync = services.require(SyncService.class);
        AuditLog audit = services.require(AuditLog.class);
        Supplier<Optional<TierResolver>> tiers = () -> services.find(TierResolver.class);
        Supplier<Notifier> notifier = () -> services.find(Notifier.class).orElse(null);

        DefaultDisbandService disband = new DefaultDisbandService(ctx.db(), ctx.daos(), sync, audit, ctx.config(), services);
        DefaultClanService clans = new DefaultClanService(ctx.db(), ctx.daos(), sync, audit, disband, ctx.snapshot(), ctx.settings(),
                ctx.config(), tiers, notifier);
        maintenance = new DefaultMembershipMaintenance(ctx.db(), ctx.daos(), sync, audit, disband, clans, ctx.settings(), ctx.config(), notifier);

        // shared read-only handles the command layer needs (the registry is the only thing /clan has at hand)
        services.put(com.cobblegames.clans.sync.SnapshotHolder.class, ctx.snapshot());
        services.put(com.cobblegames.clans.sync.SettingsHolder.class, ctx.settings());
        services.put(DisbandService.class, disband);
        services.put(ClanService.class, clans);
        services.put(MembershipQueries.class, clans);
        services.put(MembershipMaintenance.class, maintenance);
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        if (!ctx.cfg().nodeMode.runsWorkers || maintenance == null) return;
        DefaultMembershipMaintenance m = maintenance;
        job = ctx.db().executor().periodic(() -> {
            try {
                m.runOnce().exceptionally(e -> {
                    ClansMod.LOGGER.warn("[RiskersClans] membership maintenance: {}", e.toString());
                    return 0;
                });
            } catch (RuntimeException e) {
                ClansMod.LOGGER.warn("[RiskersClans] membership maintenance: {}", e.toString());
            }
        }, Tuning.current().ms(Tuning.MEMBERSHIP_FIRST), () -> Tuning.current().ms(Tuning.MEMBERSHIP_EVERY), 60_000L, 86_400_000L);
    }

    @Override
    public void stop() {
        com.cobblegames.clans.util.Periodic j = job;
        if (j != null) j.stop();
    }
}
