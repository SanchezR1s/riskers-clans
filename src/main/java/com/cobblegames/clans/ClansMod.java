package com.cobblegames.clans;

import com.cobblegames.clans.command.ClanAdminCommands;
import com.cobblegames.clans.command.ClanCommands;
import com.cobblegames.clans.command.DefaultLoginHooks;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.NodeRuntime;
import com.cobblegames.clans.node.ServiceRegistry;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;

/**
 * Entrypoint. Does NO blocking work except reading config.json once at boot (before any player can join; the documented exception).
 * Everything else (pool, migrations, full load, workers) runs on the RiskersClans-DB thread started from SERVER_STARTING.
 * Commands are registered here at startup and resolve services lazily, so a slow database never delays server start.
 */
public final class ClansMod implements ModInitializer {
    public static final String MOD_ID = "riskers_clans";
    public static final Logger LOGGER = LoggerFactory.getLogger("RiskersClans");
    private static volatile NodeRuntime runtime;
    private static volatile ConfigManager config;

    @Override
    public void onInitialize() {
        Path dir = FabricLoader.getInstance().getConfigDir().resolve("RiskersClans");
        ConfigManager cm = new ConfigManager(dir);
        try {
            cm.loadInitial();
        } catch (IOException e) {
            LOGGER.error("[RiskersClans] config invalida, el mod queda desactivado en este nodo: {}", e.getMessage());
            return;
        }
        config = cm;
        LOGGER.info("[RiskersClans] nodeId={} mode={}", cm.current().nodeId, cm.current().nodeMode);

        CommandRegistrationCallback.EVENT.register((dispatcher, registryAccess, environment) -> {
            if (!cm.current().nodeMode.registersCommands) return;
            ClanCommands.register(dispatcher, ClansMod::services, cm.current().nodeMode);
            ClanAdminCommands.register(dispatcher, ClansMod::services);
            com.cobblegames.clans.command.ChatCommands.registerRoots(dispatcher, ClansMod::services, cm.current().chat.aliases);
        });

        // Flan claim sharing: soft dependency, the listener class is only loaded when Flan is present (see FlanSupport)
        if (cm.current().nodeMode.allowsWrites) com.cobblegames.clans.claims.FlanSupport.registerListener();

        // JOIN/DISCONNECT: O(1) on the server thread, everything else queued to the DB thread (see DefaultLoginHooks)
        DefaultLoginHooks hooks = new DefaultLoginHooks(ClansMod::services);
        if (cm.current().nodeMode.registersCommands) {
            hooks.register();
            // clan chat toggle mode: our own ALLOW_CHAT_MESSAGE phase, ordered before Carbon / BanManager (see ChatHooks)
            com.cobblegames.clans.chat.ChatHooks.installLive(() -> services().find(com.cobblegames.clans.chat.ClanChatService.class).orElse(null));
        }

        // The server reference is needed before anything can post to the main thread; the DB boot itself starts once the server is up.
        ServerLifecycleEvents.SERVER_STARTING.register(MainThread::init);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (cm.current().nodeMode.registersCommands) {
                // loading the class (no init) makes Mixin weave the early chat hook now, so the boot log states the outcome
                try { Class.forName(net.minecraft.server.network.ServerPlayNetworkHandler.class.getName(), false, ClansMod.class.getClassLoader()); } catch (Throwable ignored) { }
                if (!com.cobblegames.clans.chat.ChatHooks.mixinApplied)
                    LOGGER.warn("[RiskersClans] chat de clan: el hook temprano (mixin) NO se aplico; solo queda ALLOW_CHAT_MESSAGE y un puente de Discord podria ver las lineas del modo /cc");
            }
            runtime = new NodeRuntime(cm);
            runtime.start();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(server -> {
            // players are disconnected AFTER this event, so account their sessions now while the writer still runs
            hooks.flushOnlinePlayers(server);
            NodeRuntime r = runtime;
            if (r != null) r.stop();
            MainThread.clear();
        });
    }

    public static NodeRuntime runtime() { return runtime; }
    public static ConfigManager config() { return config; }

    /** Never null; empty until the runtime has booted. */
    public static ServiceRegistry services() {
        NodeRuntime r = runtime;
        return r == null ? new ServiceRegistry() : r.services();
    }
}
