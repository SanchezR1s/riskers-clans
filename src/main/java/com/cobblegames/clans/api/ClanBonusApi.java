package com.cobblegames.clans.api;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.LiveRules;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SnapshotHolder;

import java.util.UUID;

/**
 * Tiny soft API for peer first-party mods (e.g. RiskersCobblePass, called via reflection; never throws).
 * Pure in-memory reads of {@link SnapshotHolder} + {@link LiveRules#get()} (zero IO, safe on the server thread).
 */
public final class ClanBonusApi {
    private ClanBonusApi() {}

    /**
     * Percentage bonus (0..100) to BattlePass activity XP earned by {@code player} based on their clan's active
     * weekly crown (CROWN_GOLD / CROWN_SILVER / CROWN_BRONZE). Returns 0 when the player has no clan, the clan is
     * frozen/disbanded, the crown has expired, the member joined too recently (anti clan-hopping), or the mod is
     * not ready.
     */
    public static int passXpBonusPct(UUID player) {
        if (player == null) return 0;
        try {
            var holder = ClansMod.services().find(SnapshotHolder.class);
            if (holder.isEmpty()) return 0;
            ClanSnapshot snap = holder.get().get();
            long nowSec = ClansMod.services().find(DbClock.class)
                    .map(DbClock::nowSeconds)
                    .orElseGet(() -> System.currentTimeMillis() / 1000L);
            return computePassXpBonusPct(snap, player, nowSec, LiveRules.get());
        } catch (Throwable t) {
            return 0;
        }
    }

    /** Pure calculation for unit tests and hot-path evaluation. */
    static int computePassXpBonusPct(ClanSnapshot snap, UUID player, long nowSec, LiveRules.Params rules) {
        if (snap == null || player == null || rules == null) return 0;
        PlayerClanView p = snap.players().get(player);
        if (p == null) return 0;
        ClanView c = snap.clans().get(p.clanId());
        if (c == null) return 0;
        if (c.state() == ClanState.FROZEN || c.state() == ClanState.DISBANDED) return 0;
        if (c.weeklyEffectUntil() <= nowSec) return 0;
        String eff = c.weeklyEffect();
        if (eff == null || eff.isEmpty()) return 0;
        int pct = switch (eff) {
            case "CROWN_GOLD" -> rules.passXpBonusGold();
            case "CROWN_SILVER" -> rules.passXpBonusSilver();
            case "CROWN_BRONZE" -> rules.passXpBonusBronze();
            default -> 0;
        };
        if (pct <= 0) return 0;
        long minS = rules.passXpBonusMinClanS();
        if (minS > 0L && p.joinedAt() > 0L && (nowSec - p.joinedAt()) < minS) {
            return 0;
        }
        return Math.min(100, pct);
    }
}
