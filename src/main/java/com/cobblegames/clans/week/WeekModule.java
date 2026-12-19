package com.cobblegames.clans.week;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.mission.JsonMissionPool;
import com.cobblegames.clans.mission.MissionServices;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;

import java.util.List;

/**
 * Weekly cycle: calendar, mission generator, the seven close steps, the lease-owning scheduler and the announcements. Loaded on every node that runs
 * workers (Survival and Survival 2); the lease makes exactly one of them close each week. PrizeService, Notifier and AuditLog are fetched lazily
 * by the steps (they live in later modules).
 */
public final class WeekModule implements ClansModule {
    private DefaultWeeklyService weekly;
    private DefaultWeeklyAnnouncer announcer;

    @Override public String key() { return "week"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.runsWorkers; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) throws Exception {
        Daos daos = ctx.daos();
        WeekCalendar calendar = MissionServices.calendar(ctx, services);
        JsonMissionPool pool = MissionServices.pool(ctx, services);
        DefaultMissionGenerator generator = new DefaultMissionGenerator();
        services.put(MissionGenerator.class, generator);
        List<CloseStepHandler> steps = List.of(
                new S1SealStep(daos, calendar),
                new S2SettleStep(daos, calendar),
                new S3PrizesStep(daos),
                new S4TaxStep(daos, calendar),
                new S5TransitionsStep(daos),
                new S6GenerateStep(daos, calendar, generator, pool),
                new S7NotifyStep(daos, calendar));
        weekly = new DefaultWeeklyService(ctx.db(), daos, ctx.settings(), calendar, services, steps, generator, pool);
        announcer = new DefaultWeeklyAnnouncer(ctx.db().executor(), ctx.db().clock(), calendar, ctx.snapshot(), ctx.settings(), services,
                () -> ctx.cfg().missionsActive());
        AnnouncementsConfig.File annFile = new AnnouncementsConfig.File(announcer::config);
        try { annFile.prepare(ctx.config().dir()).run(); }
        catch (Exception e) { ClansMod.LOGGER.warn("[RiskersClans] announcements.json no valido, uso los avisos por defecto: {}", e.getMessage()); }
        ctx.config().register(annFile);
        weekly.paused(() -> ctx.cfg().readOnly || ctx.settings().get().frozenAll());
        services.put(WeeklyService.class, weekly);
        services.put(WeeklyAnnouncer.class, announcer);
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        weekly.start();
        announcer.start();
    }

    @Override
    public void stop() {
        if (weekly != null) weekly.stop();
    }
}
