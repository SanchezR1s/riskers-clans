package com.cobblegames.clans.command;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.node.NodeMode;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;

/**
 * Bare {@code /clan}: opens the Ceremony main menu that fits the player. Ceremony has no command that opens a config GUI, so the open goes
 * through a one-line JS script per menu ({@code scripts/clan_open_<guiId>.js}, shipped in output/clans-golive-2026-10-25/ceremony/) run as the
 * player from the console source (the same pattern as ArcPhone). Without Ceremony (lobby) the caller prints {@code /clan ayuda} instead.
 *
 * <p>Everything configurable lives in {@code menus.json} ({@link MenusConfig}, hot reload): the Ceremony mod id, the open command template, the
 * script prefix, the menu ids and the selection rules. This class only holds the current immutable config in one volatile reference; choosing and
 * building the command are pure O(1) work on the server thread, and the dispatch is a command execution (no I/O, no waiting).
 */
public final class ClanMenus {
    private ClanMenus() {}

    public static final String SIN_CLAN = "clan_sin_clan";
    public static final String LIDER = "clan_menu_lider";
    public static final String MIEMBRO = "clan_menu_miembro";
    public static final String CONGELADO = "clan_menu_congelado";
    public static final String DISPLAY = "clan_menu_display";

    private static volatile MenusConfig config = MenusConfig.defaults();

    /** Menu ids whose Ceremony .conf and opener script exist (checked on the DB thread at boot/reload); null = not checked, trust the config. */
    private static volatile java.util.Set<String> verified;

    public static MenusConfig config() { return config; }
    public static void setVerified(java.util.Set<String> ids) { verified = ids; }
    /** Reload swap (DB thread) and test hook. */
    public static void setConfig(MenusConfig c) { config = c == null ? MenusConfig.defaults() : c; }

    /** Pure choice of the main-menu id (null = nothing to open, fall back to help). {@code clan}/{@code mine} null = the player has no clan. */
    public static String choose(NodeMode mode, PlayerClanView mine, ClanView clan) {
        boolean inClan = mine != null && clan != null;
        MenusConfig.Ctx ctx = new MenusConfig.Ctx(inClan, mode.allowsWrites,
                inClan ? clan.state().name() : "", inClan ? mine.role().name() : "",
                inClan ? clan.level() : 0, inClan && clan.division() != null ? clan.division().name() : "");
        return config.choose(ctx);
    }

    /** The script name that opens {@code guiId}. */
    public static String scriptFor(String guiId) { return config.scriptFor(guiId); }

    public static boolean ceremonyLoaded() {
        MenusConfig c = config;
        if (!c.enabled()) return false;
        try {
            return FabricLoader.getInstance().isModLoaded(c.ceremonyModId());
        } catch (Throwable t) {
            return false;
        }
    }

    /** Server thread. Returns false when nothing was opened (no Ceremony, no menu, unsafe name or no server). */
    public static boolean open(ServerPlayerEntity p, String guiId) {
        if (guiId == null || !ceremonyLoaded()) return false;
        java.util.Set<String> ok = verified;
        if (ok != null && !ok.contains(guiId)) return false; // executeWithPrefix is void and swallows errors: never dispatch an opener we know is missing
        MinecraftServer server = p.getServer();
        if (server == null) return false;
        String cmd = config.command(p.getGameProfile().getName(), guiId);
        if (cmd == null) return false;
        try {
            server.getCommandManager().executeWithPrefix(server.getCommandSource().withSilent(), cmd);
            return true;
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] menu {} no abierto: {}", guiId, e.toString());
            return false;
        }
    }
}
