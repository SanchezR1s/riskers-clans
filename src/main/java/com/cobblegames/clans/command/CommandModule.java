package com.cobblegames.clans.command;

import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.admin.AdminService;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.admin.DefaultAdminService;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SyncService;

/**
 * Registers the services the command layer and the login hooks look up lazily: Notifier (membership/tax/prize notifications), the
 * confirmation store, the message catalogue, the admin service, and the Database/Daos handles the login hooks use for notices.
 * The Brigadier trees and the JOIN/DISCONNECT events themselves are registered at mod init (ClansMod), before the DB thread boots.
 */
public final class CommandModule implements ClansModule {
    @Override public String key() { return "command"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.registersCommands; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        // messages_es.json and menus.json were already read at boot (NodeRuntime.preloadFiles, before the DB); here they only join /clanadmin recargar
        com.cobblegames.clans.command.MenusConfig.File menusFile = new com.cobblegames.clans.command.MenusConfig.File(ClanMenus::setConfig, ClanMenus::setVerified);
        ctx.config().register(menusFile);
        // C9: a changed permission node means the clients hold a stale command tree: resend it (server thread, via MainThread.post)
        final String[] lastNodes = {PermissionNodes.fingerprint()};
        ctx.config().afterApply(() -> {
            String now = PermissionNodes.fingerprint();
            if (now.equals(lastNodes[0])) return;
            lastNodes[0] = now;
            MainThread.post(() -> {
                var s = MainThread.server();
                if (s == null) return;
                for (var p : s.getPlayerManager().getPlayerList()) s.getPlayerManager().sendCommandTree(p);
            });
        });
        services.put(Database.class, ctx.db());
        if (ctx.daos() != null) services.put(Daos.class, ctx.daos());
        services.put(Notifier.class, new DefaultNotifier(ctx.snapshot()));
        services.put(ConfirmationStore.class, new LocalConfirmationStore());
        DefaultMessageCatalog catalog = new DefaultMessageCatalog();
        services.put(MessageCatalog.class, catalog);
        ctx.config().register(catalog);
        if (ctx.daos() != null) {
            services.find(AuditLog.class).ifPresent(audit ->
                    services.find(SyncService.class).ifPresent(sync ->
                            services.put(AdminService.class, new DefaultAdminService(ctx.db(), ctx.daos(), audit, sync, ctx.config()))));
        }
    }
}
