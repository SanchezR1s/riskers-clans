package com.cobblegames.clans.home;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Pure decisions of /clan base, read from clan_settings (live on every node). No I/O, no Minecraft types. */
public final class HomeRules {
    private HomeRules() {}

    public static final String ENABLED = "homeEnabled";
    public static final String SET_ROLE = "homeSetRole";
    public static final String WARMUP_S = "homeWarmupSeconds";
    public static final String COOLDOWN_S = "homeCooldownSeconds";
    public static final String MOVE_TENTHS = "homeMoveToleranceTenths";
    public static final String BLOCKED_DIMS = "homeBlockedDimensions";
    public static final String USE_GUARD = "homeUseGuardBlacklist";

    public static final String DEF_BLOCKED = "minigame:minigame,cobbleroyale:arena,minecraft:areazero,dawndungeons:expeditions";

    public static boolean enabled(ClanSettings s) { return s.bool(ENABLED); }

    /** homeSetRole 1 = only the leader, 2 = leader and officers. */
    public static boolean canSet(ClanSettings s, ClanRole role) {
        if (role == null) return false;
        long max = Math.max(1, Math.min(2, s.num(SET_ROLE)));
        return role.ordinal() < max;
    }

    public static int warmupSeconds(ClanSettings s) { return (int) Math.max(0, Math.min(60, s.num(WARMUP_S))); }
    public static int cooldownSeconds(ClanSettings s) { return (int) Math.max(0, Math.min(86_400, s.num(COOLDOWN_S))); }
    /** Horizontal / vertical distance in blocks a player may drift during the warm-up. */
    public static double moveTolerance(ClanSettings s) { return Math.max(1, Math.min(50, s.num(MOVE_TENTHS))) / 10.0; }
    public static boolean useGuard(ClanSettings s) { return s.bool(USE_GUARD); }

    /** The configured csv list, lower-cased and de-duplicated. */
    public static Set<String> blockedDimensions(ClanSettings s) { return parseDims(s.str(BLOCKED_DIMS)); }

    public static Set<String> parseDims(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null) return out;
        for (String p : csv.split(",")) {
            String t = p.trim().toLowerCase(Locale.ROOT);
            if (!t.isEmpty()) out.add(t);
        }
        return out;
    }

    public static boolean blocked(String dimension, Set<String> own, Set<String> guard) {
        if (dimension == null) return true;
        String d = dimension.trim().toLowerCase(Locale.ROOT);
        return own.contains(d) || (guard != null && guard.contains(d));
    }

    /**
     * The base is still usable: its Flan claim exists with the same owner, and either that owner is still the leader/officer of the clan (the
     * normal case, his own claim) or the claim is shared with this clan (a member's claim, set by an officer). Anything else = the claim was
     * deleted, transferred, unshared, or its owner left.
     */
    public static boolean claimValid(boolean exists, java.util.UUID flanOwner, java.util.UUID baseOwner, ClanRole ownerRole, boolean sharedWithClan) {
        if (!exists || flanOwner == null || !flanOwner.equals(baseOwner)) return false;
        if (ownerRole == null) return false;                       // owner is no longer in this clan
        return ownerRole != ClanRole.MEMBER || sharedWithClan;
    }
}
