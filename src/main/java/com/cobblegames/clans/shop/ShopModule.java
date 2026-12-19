package com.cobblegames.clans.shop;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.util.Periodic;

import java.nio.file.Path;
import java.time.ZoneId;

/**
 * Clan block shop (/clan tienda). Only nodes that register commands AND can write (FULL) get it. The catalogue is re-read from the SkiesGUIs
 * menus on the DB thread every 60 s (cheap: one directory listing, files are parsed only when a modified time changed).
 */
public final class ShopModule implements ClansModule {
    private Periodic sweep;

    @Override public String key() { return "shop"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.registersCommands && cfg.nodeMode.allowsWrites; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        ShopCatalog catalog = new ShopCatalog();
        services.put(ShopCatalog.class, catalog);
        if (ctx.daos() == null) return;
        SyncService sync = services.require(SyncService.class);
        AuditLog audit = services.require(AuditLog.class);
        services.put(ShopService.class, new DefaultShopService(ctx.db(), ctx.daos(), () -> ctx.settings().get(), catalog, audit,
                () -> zone(ctx.cfg()), () -> !ctx.cfg().readOnly && ctx.cfg().nodeMode.allowsWrites, DefaultShopService.refreshWith(sync)));
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        ShopCatalog catalog = services.require(ShopCatalog.class);
        // config/RiskersClans/ -> config/skiesguis/guis
        Path cfgDir = ctx.config().dir();
        Path parent = cfgDir == null ? null : cfgDir.toAbsolutePath().getParent();
        Path guis = parent == null ? null : parent.resolve("skiesguis").resolve("guis");
        Runnable task = () -> {
            if (catalog.reload(guis, ShopRules.sourcePrefix(ctx.settings().get()))) {
                com.cobblegames.clans.ClansMod.LOGGER.info("[RiskersClans] tienda del clan: catalogo con {} bloques", catalog.entries().size());
            }
        };
        sweep = ctx.db().executor().periodic(task, 3_000L, () -> 60_000L, 10_000L, 3_600_000L);
    }

    @Override
    public void stop() {
        if (sweep != null) sweep.stop();
    }

    private static ZoneId zone(ClansConfig cfg) {
        try {
            return ZoneId.of(cfg.timezone);
        } catch (RuntimeException e) {
            return ZoneId.of("America/Santiago");
        }
    }
}
