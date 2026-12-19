package com.cobblegames.clans.display;

import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tag.TagDrafts;
import com.cobblegames.clans.tag.TagService;

/**
 * Display module: registers the riskers_clans:* placeholders on EVERY node mode (Lobby and Build included) and starts the Carbon port.
 * Reads only the snapshot; never touches the database. TagService / TagDrafts / SyncService are looked up lazily through the registry
 * (they exist on every node; if one is missing the matching placeholder answers "").
 */
public final class DisplayModule implements ClansModule {
    private volatile com.cobblegames.clans.compose.NicknameComposerService composer;
    private volatile com.cobblegames.clans.compose.RankTagGate gate;

    @Override public String key() { return "display"; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        PlaceholderRegistrar registrar = new PlaceholderRegistrar(
                () -> services.find(TagService.class).orElse(null),
                () -> services.find(TagDrafts.class).orElse(null),
                () -> services.find(SyncService.class).map(SyncService::state).orElse(NodeState.BOOTING));
        com.cobblegames.clans.compose.RankTagGate g = new com.cobblegames.clans.compose.RankTagGate(ctx.peers().luckPerms(), ctx.settings(),
                () -> com.cobblegames.clans.tag.TagLook.live().ladder());
        services.put(com.cobblegames.clans.compose.RankTagGate.class, g);
        gate = g;
        registrar.nameTagGate(g::allows);
        registrar.register(ctx.snapshot(), ctx.settings(), ctx.config());
        services.put(ClanPlaceholders.class, registrar);
        // read-only "semana pasada" view (/clan ranking pasada): DB thread, SELECT only, every node mode
        services.put(com.cobblegames.clans.week.LastWeekService.class, new com.cobblegames.clans.week.LastWeekService(ctx.db(), ctx.daos(), () -> {
            try { return java.time.ZoneId.of(ctx.cfg().timezone); } catch (RuntimeException e) { return java.time.ZoneId.of("America/Santiago"); }
        }));
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        var g = gate;
        if (g != null) g.start();
        ctx.peers().carbon().start(ctx.snapshot());
        // route C: the composer owns the Carbon nickname (needs Carbon; kill switch = clan_settings.composerEnabled)
        if (ctx.peers().carbon().route() != com.cobblegames.clans.peer.CarbonPort.Route.NONE) {
            com.cobblegames.clans.compose.NicknameComposerService svc = new com.cobblegames.clans.compose.NicknameComposerService(
                    ctx.snapshot(), ctx.settings(), new com.cobblegames.clans.compose.CarbonNicknames(),
                    new com.cobblegames.clans.compose.GymsView(),
                    new com.cobblegames.clans.compose.FileOwnershipStore(com.cobblegames.clans.compose.FileOwnershipStore.defaultFile(
                            net.fabricmc.loader.api.FabricLoader.getInstance().getConfigDir().resolve("RiskersClans"))));
            services.put(com.cobblegames.clans.compose.NicknameComposerService.class, svc);
            composer = svc;
            ctx.snapshot().addListener(svc::refreshAll);
            if (g != null) {   // tagNeedsRank flips are picked up by the periodic sweep
                svc.tagGate(g::allows);
                g.addListener(svc::refreshAll);
            }
            svc.start();
            // players already online when the node finished booting (their JOIN fired before the composer existed)
            com.cobblegames.clans.node.MainThread.post(() -> {
                var server = com.cobblegames.clans.node.MainThread.server();
                if (server == null) return;
                for (var p : server.getPlayerManager().getPlayerList()) {
                    if (g != null) g.onJoin(p.getUuid());
                    svc.onJoin(p.getUuid(), p.getGameProfile().getName());
                }
            });
        }
    }

    @Override
    public void stop() {
        var c = composer;
        if (c != null) c.stop();
        var g = gate;
        if (g != null) g.stop();
    }
}
