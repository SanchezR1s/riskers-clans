package com.cobblegames.clans.shop;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;

/** Pure decisions of the clan block shop, read from clan_settings (live on every node). No I/O, no Minecraft types. */
public final class ShopRules {
    private ShopRules() {}

    public static final String ENABLED = "shopEnabled";
    public static final String ROLE = "shopRole";
    public static final String PRICE_PCT = "shopPricePct";
    public static final String MAX_UNITS = "shopMaxUnits";
    public static final String OFFICER_DAILY_MAX = "shopOfficerDailyMax";
    public static final String SOURCE_PREFIX = "shopSourcePrefix";
    public static final String ANNOUNCE = "shopAnnounce";
    public static final String CLAN_WEEKLY_MAX = "shopClanWeeklyMax";
    public static final String ANNOUNCE_MIN = "shopAnnounceMinCost";

    public static final String DEF_PREFIX = "tienda_bloques_";
    /** A full player inventory: 36 stacks of 64. */
    public static final int HARD_MAX_UNITS = 2304;

    public static boolean enabled(ClanSettings s) { return s.bool(ENABLED); }
    public static boolean announce(ClanSettings s) { return s.bool(ANNOUNCE); }

    /** A purchase is told to the whole clan only from this cost up (menu clicks of 1 block would flood the clan chat). Always in the audit. */
    public static boolean announces(ClanSettings s, long cost) { return announce(s) && cost >= Math.max(0, s.num(ANNOUNCE_MIN)); }

    /** shopRole 1 = only the leader, 2 = leader and officers. Plain members never buy. */
    public static boolean canBuy(ClanSettings s, ClanRole role) {
        if (role == null) return false;
        long max = Math.max(1, Math.min(2, s.num(ROLE)));
        return role.ordinal() < max;
    }

    public static int maxUnits(ClanSettings s) { return (int) Math.max(1, Math.min(HARD_MAX_UNITS, s.num(MAX_UNITS))); }

    /** 0 = no cap. Applies to officers only; the leader answers for the whole bank. */
    public static long officerDailyMax(ClanSettings s) { return Math.max(0, s.num(OFFICER_DAILY_MAX)); }

    /**
     * 0 = no cap. What the whole clan (leader included) may spend on blocks per week (Monday 00:00 of the configured zone). Bounds how much
     * bank money can leave as blocks that are then sold to other players.
     */
    public static long clanWeeklyMax(ClanSettings s) { return Math.max(0, s.num(CLAN_WEEKLY_MAX)); }

    /** Epoch second of the Monday 00:00 that starts the week containing {@code nowEpoch}. */
    public static long weekStart(long nowEpoch, java.time.ZoneId zone) {
        java.time.LocalDate d = java.time.Instant.ofEpochSecond(nowEpoch).atZone(zone).toLocalDate();
        return d.with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY)).atStartOfDay(zone).toEpochSecond();
    }

    public static String sourcePrefix(ClanSettings s) {
        String p = s.str(SOURCE_PREFIX).trim();
        // a file-name prefix, never a path
        if (p.isEmpty() || p.indexOf('/') >= 0 || p.indexOf('\\') >= 0 || p.contains("..")) return DEF_PREFIX;
        return p;
    }

    /**
     * Units of one item that fit in an inventory. One entry per slot: 0 = empty, a positive number = that many of the SAME item already
     * there, negative = another item (no room). Never negative, capped at {@link #HARD_MAX_UNITS}.
     */
    public static int capacity(int maxStack, int[] slots) {
        if (maxStack < 1 || slots == null) return 0;
        long room = 0;
        for (int c : slots) {
            if (c < 0) continue;
            room += Math.max(0, maxStack - c);
        }
        return (int) Math.min(HARD_MAX_UNITS, room);
    }

    /** Total price, rounded up, never below 1 per purchase. shopPricePct 100 = the server shop's price. */
    public static long cost(ClanSettings s, long unitPrice, int units) {
        long pct = Math.max(50, Math.min(1000, s.num(PRICE_PCT)));
        long raw = Math.multiplyExact(Math.multiplyExact(unitPrice, (long) units), pct);
        return Math.max(1, (raw + 99) / 100);
    }
}
