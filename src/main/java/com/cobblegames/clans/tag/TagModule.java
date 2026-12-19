package com.cobblegames.clans.tag;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.SyncService;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

import com.cobblegames.clans.config.Tuning;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Tag module: catalogue + sanitizer lists + renderer + tier resolver + tag service.
 * Registers in the ServiceRegistry: {@link TagCatalog}, {@link TagLists}, {@link TagDrafts}, {@link TierResolver}
 * (the concrete {@link DefaultTierResolver} too), {@link TagService}. Needs earlier modules: sync (SyncService, AuditLog).
 * BankService is fetched lazily inside the tag service (bank initialises later).
 */
public final class TagModule implements ClansModule {
    private static final AtomicBoolean JOIN_HOOK_REGISTERED = new AtomicBoolean(false);

    private volatile com.cobblegames.clans.util.Periodic resolveTask;
    private volatile DefaultTierResolver resolver;

    @Override public String key() { return "tag"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        JsonTagCatalog catalog = new JsonTagCatalog();
        catalog.loadInitial(ctx.config());
        TagLists lists = new TagLists();
        lists.loadInitial(ctx.config());
        ctx.config().register(catalog);
        ctx.config().register(lists);

        SyncService sync = services.require(SyncService.class);
        AuditLog audit = services.require(AuditLog.class);

        DefaultTierResolver tierResolver = new DefaultTierResolver(ctx.db(), ctx.daos(), ctx.settings(), catalog,
                ctx.peers().luckPerms(), sync, audit);
        DefaultTagService tagService = new DefaultTagService(ctx, services, catalog, lists, tierResolver, sync, audit);

        services.put(TagCatalog.class, catalog);
        services.put(TagLists.class, lists);
        services.put(TagDrafts.class, new TagDrafts());
        services.put(TierResolver.class, tierResolver);
        services.put(DefaultTierResolver.class, tierResolver);
        services.put(TagService.class, tagService);
        services.put(ClanRenameService.class, new ClanRenameService(ctx, services, lists, sync, audit));
        this.resolver = tierResolver;
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        DefaultTierResolver r = this.resolver;
        if (r == null || !ctx.cfg().nodeMode.runsWorkers || !ctx.peers().luckPerms().available()) return;
        // The only periodic work of this module: one LuckPerms+DB pass every 10 minutes on the DB thread (design 5.3). Zero per-tick work.
        resolveTask = ctx.db().executor().periodic(() -> r.resolveAll().whenComplete((n, err) -> {
            if (err != null) ClansMod.LOGGER.warn("[RiskersClans] resolucion de tiers fallida: {}", err.toString());
            else if (n != null && n > 0) ClansMod.LOGGER.info("[RiskersClans] tiers de lider actualizados: {} clanes", n);
        }), Tuning.current().ms(Tuning.TIER_RESOLVE_FIRST), () -> Tuning.current().ms(Tuning.TIER_RESOLVE_EVERY), 30_000L, 86_400_000L);

        // Leader joins a FULL node: the listener only does a map lookup; the refresh runs on the DB thread.
        if (JOIN_HOOK_REGISTERED.compareAndSet(false, true)) {
            ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
                try {
                    PlayerClanView pv = ctx.snapshot().get().players().get(handler.player.getUuid());
                    if (pv != null && pv.role() == ClanRole.LEADER) {
                        DefaultTierResolver cur = this.resolver;
                        if (cur != null) cur.onLeaderJoin(pv.clanId());
                    }
                } catch (Throwable t) {
                    ClansMod.LOGGER.debug("[RiskersClans] join hook: {}", t.toString());
                }
            });
        }
    }

    @Override
    public void stop() {
        com.cobblegames.clans.util.Periodic t = resolveTask;
        if (t != null) t.stop();
        resolver = null; // the join listener stays registered but becomes a no-op
    }
}
