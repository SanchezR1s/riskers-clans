package com.cobblegames.clans.prize;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.mission.MissionServices;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.week.WeekCalendar;

/**
 * Item prizes. The PrizeService (enqueue in the S3 transaction, player view, admin resend) is available on every node that runs workers, so whichever
 * node wins the weekly lease can enqueue; the Courier WORKER only starts where courier.enabled is true (a single node, survival) and Courier plus
 * LuckPerms are present. Nothing here touches the server thread.
 */
public final class PrizeModule implements ClansModule {
    private DefaultPrizeWorker worker;

    @Override public String key() { return "prize"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.runsWorkers; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        AuditLog audit = services.find(AuditLog.class).orElse(null);
        services.put(PrizeService.class, new DefaultPrizeService(ctx.db(), ctx.daos(), ctx.settings(), audit));
        {   // always on worker nodes (C9): courier.enabled is live and usable() gates every run
            WeekCalendar calendar = MissionServices.calendar(ctx, services);
            worker = new DefaultPrizeWorker(ctx.db(), ctx.daos(), ctx.settings(), ctx.config(), ctx.peers().luckPerms(), ctx.peers().courier(), audit, calendar);
            services.put(PrizeWorker.class, worker);
        }
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        if (worker != null) {
            worker.start();
            ClansMod.LOGGER.info("[RiskersClans] cola de premios de Courier iniciada en este nodo");
        }
    }

    @Override
    public void stop() {
        if (worker != null) worker.stop();
    }
}
