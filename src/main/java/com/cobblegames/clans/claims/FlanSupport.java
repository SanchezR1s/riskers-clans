package com.cobblegames.clans.claims;

import com.cobblegames.clans.ClansMod;
import net.fabricmc.loader.api.FabricLoader;

/**
 * The only door to the Flan-typed classes. They are instantiated REFLECTIVELY and only when Flan is loaded, so a node without Flan never
 * touches (nor fails to resolve) a Flan class. Any failure degrades to "no Flan support".
 */
public final class FlanSupport {
    private FlanSupport() {}

    private static final String LISTENER = "com.cobblegames.clans.claims.FlanPermissionListener";
    private static final String LOCATOR = "com.cobblegames.clans.claims.FlanClaimLocator";

    /** Mod init: hooks Flan's PermissionCheckEvent.CHECK. No-op without Flan. */
    public static void registerListener() {
        if (!FabricLoader.getInstance().isModLoaded("flan")) return;
        try {
            Class.forName(LISTENER).getMethod("register").invoke(null);
            ClansMod.LOGGER.info("[RiskersClans] Flan detectado: claims compartidos con el clan activos");
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] no se pudo enlazar con Flan, los claims compartidos quedan desactivados: {}", t.toString());
        }
    }

    public static ClaimLocator newLocator() {
        try {
            return (ClaimLocator) Class.forName(LOCATOR).getDeclaredConstructor().newInstance();
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] Flan sin localizador de claims: {}", t.toString());
            return null;
        }
    }
}
