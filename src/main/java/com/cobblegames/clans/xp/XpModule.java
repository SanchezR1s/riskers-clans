package com.cobblegames.clans.xp;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.mission.MissionServices;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;

/** Real-time clan XP (0.1.6). Loaded on every node: display nodes only publish the gate state (text variants); FULL nodes also sweep. Flag default OFF. */
public final class XpModule implements ClansModule {
    private DefaultLiveXpService service;

    @Override public String key() { return "xp"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return true; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        LiveXpState.setLideresHookLive(LiveXp.cfg(ctx.settings().get()).lideresHookLive());
        ctx.settings().onPublish(() -> LiveXpState.setLideresHookLive(LiveXp.cfg(ctx.settings().get()).lideresHookLive()));
        if (ctx.daos() == null) return;
        ClansConfig cfg = ctx.cfg();
        service = new DefaultLiveXpService(ctx.db(), ctx.daos(), ctx.settings(), MissionServices.calendar(ctx, services), cfg.nodeId,
                cfg.nodeMode.runsWorkers, cfg.nodeMode.allowsWrites && !cfg.readOnly, () -> ctx.cfg().readOnly);
        services.put(LiveXpService.class, service);
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        if (service != null) service.start();
    }

    @Override
    public void stop() {
        if (service != null) service.stop();
    }
}
