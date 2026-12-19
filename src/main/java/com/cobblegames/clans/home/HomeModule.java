package com.cobblegames.clans.home;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.jdbc.JdbcHomeDao;
import com.cobblegames.clans.util.Periodic;

/**
 * /clan base (alias home). Every node that registers commands gets the read side; writes (fijar / borrar) are refused on display nodes by
 * the command layer. Services: {@link HomeService}, {@link HomeTeleports} (server thread), {@link GuardBlacklist} (refreshed on the DB thread).
 */
public final class HomeModule implements ClansModule {
    private ServerHomePort port;
    private Periodic guardSweep;

    @Override public String key() { return "home"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.registersCommands; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        if (ctx.daos() != null) {
            services.put(HomeService.class, new DefaultHomeService(ctx.db(), ctx.daos(), new JdbcHomeDao(), services.find(AuditLog.class).orElse(null)));
        }
        port = new ServerHomePort();
        services.put(HomeTeleports.class, new HomeTeleports(port));
        services.put(GuardBlacklist.class, new GuardBlacklist());
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        GuardBlacklist guard = services.require(GuardBlacklist.class);
        // config/RiskersClans/ -> config/cobblegames-essentials-guard.json (RiskersEssentialsGuard)
        java.nio.file.Path cfgDir = ctx.config().dir();
        java.nio.file.Path parent = cfgDir == null ? null : cfgDir.toAbsolutePath().getParent();
        java.nio.file.Path file = parent == null ? null : parent.resolve("cobblegames-essentials-guard.json");
        Runnable task = () -> guard.reload(file);
        guardSweep = ctx.db().executor().periodic(task, 2_000L, () -> Tuning.current().ms(Tuning.HOME_GUARD_SWEEP), 10_000L, 3_600_000L);
    }

    @Override
    public void stop() {
        if (guardSweep != null) guardSweep.stop();
        if (port != null) port.close();
    }
}
