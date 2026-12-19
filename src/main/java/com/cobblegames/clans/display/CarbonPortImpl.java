package com.cobblegames.clans.display;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.peer.CarbonPort;
import com.cobblegames.clans.sync.SnapshotHolder;
import net.fabricmc.loader.api.FabricLoader;

/**
 * Carbon chat tag insertion (design 5.4). Instantiated reflectively by PeerLoader (public no-arg constructor) when CarbonChat is loaded.
 * Route C (nickname composer, see {@code compose.NicknameComposerService}) since Phase 0: routes A and B FAIL on Carbon beta.32. This class
 * only reports the route; {@link DisplayModule} creates the composer when the route is not NONE.
 */
public final class CarbonPortImpl implements CarbonPort {
    private static final String CARBON_MOD_ID = "carbonchat";
    private volatile Route route = Route.NONE;

    public CarbonPortImpl() {}

    @Override
    public Route route() { return route; }

    @Override
    public void start(SnapshotHolder snapshot) {
        try {
            route = FabricLoader.getInstance().isModLoaded(CARBON_MOD_ID) ? Route.C_NICKNAME_COMPOSER : Route.NONE;
        } catch (Throwable t) {
            route = Route.NONE;
        }
        ClansMod.LOGGER.info("[RiskersClans] Carbon route: {}", route);
    }

    @Override
    public void stop() { route = Route.NONE; }
}
