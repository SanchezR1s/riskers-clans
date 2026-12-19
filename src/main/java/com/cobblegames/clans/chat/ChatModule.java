package com.cobblegames.clans.chat;

import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.menus.MenuConfRenderer;
import com.cobblegames.clans.node.ClansModule;
import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;

import java.nio.file.Path;

/** Clan chat on every node that registers commands (FULL and DISPLAY alike). Needs no database access of its own: snapshot + settings only. */
public final class ChatModule implements ClansModule {
    private ChatBus bus;
    private ChatLog log;

    @Override public String key() { return "chat"; }

    @Override public boolean enabledFor(ClansConfig cfg) { return cfg.nodeMode.registersCommands; }

    @Override
    public void init(ModuleContext ctx, ServiceRegistry services) {
        ClansConfig cfg = ctx.cfg();
        bus = cfg.redis.enabled ? new RespChatBus() : new NoopChatBus();
        Path root = MenuConfRenderer.serverRoot(ctx.config().dir());
        Path file = root == null ? null : root.resolve("logs").resolve("riskersclans-chat.log");
        log = new ChatLog(file, () -> (int) Math.min(Integer.MAX_VALUE, ctx.settings().get().num(SettingKeys.CHAT_LOG_MAX_KB)),
                () -> (int) ctx.settings().get().num(SettingKeys.CHAT_LOG_KEEP));
        ClanChatService svc = new ClanChatService(cfg.nodeId, ctx.snapshot()::get, ctx.settings()::get, bus, new ServerChatPlatform(),
                ChatMute.detect(), log);
        services.put(ClanChatService.class, svc);
        services.put(ChatBus.class, bus);
    }

    @Override
    public void start(ModuleContext ctx, ServiceRegistry services) {
        ClanChatService svc = services.require(ClanChatService.class);
        if (ctx.cfg().redis.enabled) bus.start(ctx.cfg(), svc::onRemote);
    }

    @Override
    public void stop() {
        if (bus != null) bus.close();
        if (log != null) log.close();
    }
}
