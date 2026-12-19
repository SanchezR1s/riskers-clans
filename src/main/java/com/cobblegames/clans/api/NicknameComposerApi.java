package com.cobblegames.clans.api;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.compose.NicknameComposerService;

import java.util.UUID;

/**
 * Tiny soft API for RiskersCobblegamesGyms (called by reflection from there; never throws). {@link #owns()} = the composer is the single writer
 * of the Carbon nickname on this node (service present and Carbon available; independent of {@code composerEnabled}, which only decides whether
 * the clan tag is part of the nickname), so Gyms must NOT write it. Gyms is a pull source ({@code LeaderBadgeApi}); {@link #refresh} only hints
 * that a leader changed.
 */
public final class NicknameComposerApi {
    private NicknameComposerApi() {}

    private static final com.cobblegames.clans.compose.CarbonNicknames CARBON = new com.cobblegames.clans.compose.CarbonNicknames();

    /**
     * The composer service only exists once the node booted (DB up, migrations done). Until then the clans jar still OWNS the nickname when
     * Carbon is present: Gyms must not fall back to its legacy writer (it overwrites nicknames it did not write) while clans is DB_DOWN /
     * WAITING_FOR_MIGRATOR. The sweep/onJoin catch up the moment the service starts.
     */
    public static boolean owns() {
        try {
            var svc = ClansMod.services().find(NicknameComposerService.class);
            if (svc.isPresent()) return svc.get().owns();
            var rt = ClansMod.runtime();
            return fallbackOwns(CARBON.available(), ClansMod.config() != null, rt == null ? null : rt.bootState(),
                    rt == null ? 0L : rt.uptimeMs(), com.cobblegames.clans.config.Tuning.current().ms(com.cobblegames.clans.config.Tuning.COMPOSER_BOOT_GRACE));
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * No composer service yet: claim the nickname only while the node can still start it. Invalid config (mod disabled), a failed boot
     * (DISABLED) or a node that is up without the composer module (READY / READ_ONLY) never will, so Gyms' legacy writer must take over.
     */
    static boolean fallbackOwns(boolean carbon, boolean configOk, com.cobblegames.clans.node.NodeState state) {
        return fallbackOwns(carbon, configOk, state, 0L, Long.MAX_VALUE);
    }

    /** DB_DOWN reserves the nickname only for {@code graceMs} after start (composer.bootGraceSeconds): a DB that never answers must not leave nobody writing. */
    static boolean fallbackOwns(boolean carbon, boolean configOk, com.cobblegames.clans.node.NodeState state, long uptimeMs, long graceMs) {
        if (!carbon || !configOk) return false;
        if (state == com.cobblegames.clans.node.NodeState.DB_DOWN) return uptimeMs < graceMs;
        return state == null || state == com.cobblegames.clans.node.NodeState.BOOTING;
    }

    /** Like {@link #refresh} but reports whether the hint reached a live composer (false = no service yet: the caller must catch up later). */
    public static boolean hint(UUID player) {
        try {
            var svc = ClansMod.services().find(NicknameComposerService.class);
            if (svc.isEmpty()) return false;
            svc.get().refresh(player);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void refresh(UUID player) {
        try {
            ClansMod.services().find(NicknameComposerService.class).ifPresent(s -> s.refresh(player));
        } catch (Throwable ignored) {
            // soft API
        }
    }
}
