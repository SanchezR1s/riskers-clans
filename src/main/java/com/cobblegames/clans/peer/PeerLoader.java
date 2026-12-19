package com.cobblegames.clans.peer;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import com.cobblegames.clans.model.*;
import com.cobblegames.clans.db.*;
import com.cobblegames.clans.config.*;
import com.cobblegames.clans.store.*;
import com.cobblegames.clans.sync.*;
import com.cobblegames.clans.node.*;
import com.cobblegames.clans.peer.*;
import com.cobblegames.clans.util.*;
import java.util.concurrent.atomic.*;
import com.cobblegames.clans.mission.*;
import com.cobblegames.clans.tag.*;
import com.cobblegames.clans.membership.*;
import com.cobblegames.clans.tax.*;
import com.cobblegames.clans.bank.*;
import com.cobblegames.clans.week.*;
import com.cobblegames.clans.prize.*;
import com.cobblegames.clans.display.*;
import com.cobblegames.clans.command.*;
import com.cobblegames.clans.admin.*;

/**
 * Detects peers with FabricLoader.isModLoaded and instantiates the real port classes REFLECTIVELY (Class.forName on the impl name), so a
 * display node never loads Cobblemon/Impactor/LuckPerms classes. A peer that fails to load degrades to its unavailable() no-op.
 */
public final class PeerLoader {
    private PeerLoader() {}

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("RiskersClans");

    public static Peers detect(ClansConfig cfg) {
        net.fabricmc.loader.api.FabricLoader fl = net.fabricmc.loader.api.FabricLoader.getInstance();
        PermissionsPort perms = new PermissionsPort() {
            @Override public boolean has(net.minecraft.server.command.ServerCommandSource s, String node, int level) {
                try { return me.lucko.fabric.api.permissions.v0.Permissions.check(s, node, level); }
                catch (Throwable t) { return s.hasPermissionLevel(level); }
            }
            @Override public boolean has(UUID player, String node) {
                try { return me.lucko.fabric.api.permissions.v0.Permissions.check(player, node).getNow(false); }
                catch (Throwable t) { return false; }
            }
        };

        EconomyPort economy = EconomyPort.unavailable();
        if (cfg.economyActive() && fl.isModLoaded("impactor")) {
            economy = load("com.cobblegames.clans.bank.ImpactorEconomyPort", EconomyPort.class, EconomyPort.unavailable(),
                    new Class<?>[] {String.class}, new Object[] {cfg.economy.currency});
        }
        LuckPermsPort lp = fl.isModLoaded("luckperms")
                ? load("com.cobblegames.clans.tag.LuckPermsPortImpl", LuckPermsPort.class, LuckPermsPort.unavailable(), null, null)
                : LuckPermsPort.unavailable();
        CourierPort courier = fl.isModLoaded("courier")
                ? load("com.cobblegames.clans.prize.ConsoleCourierPort", CourierPort.class, CourierPort.unavailable(), null, null)
                : CourierPort.unavailable();
        CobblemonPort cobblemon = cfg.missionsActive() && fl.isModLoaded("cobblemon")
                ? load("com.cobblegames.clans.mission.CobblemonMissionHooks", CobblemonPort.class, CobblemonPort.unavailable(), null, null)
                : CobblemonPort.unavailable();
        CarbonPort carbon = fl.isModLoaded("carbonchat")
                ? load("com.cobblegames.clans.display.CarbonPortImpl", CarbonPort.class, CarbonPort.unavailable(), null, null)
                : CarbonPort.unavailable();
        return new Peers(economy, lp, perms, courier, cobblemon, carbon, WebhookPort.unavailable());
    }

    private static <T> T load(String impl, Class<T> type, T fallback, Class<?>[] sig, Object[] args) {
        try {
            Class<?> c = Class.forName(impl);
            Object o = sig == null ? c.getDeclaredConstructor().newInstance() : c.getDeclaredConstructor(sig).newInstance(args);
            return type.cast(o);
        } catch (Throwable t) {
            LOG.warn("[RiskersClans] peer {} no disponible: {}", impl, t.toString());
            return fallback;
        }
    }
}
