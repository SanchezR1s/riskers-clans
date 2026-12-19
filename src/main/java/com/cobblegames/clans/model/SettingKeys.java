package com.cobblegames.clans.model;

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

/** clan_settings keys + design defaults (owner-halved, 10-24). The DB row wins; this map seeds missing rows (migration V001 seed). */
public final class SettingKeys {
    private SettingKeys() {}
    public static final String TAX_PER_MEMBER = "taxPerMember";
    public static final String TAX_BASE = "taxBase";                 // csv by level 1..5
    public static final String CREATE_COST = "createCost";
    public static final String CREATE_MIN_PLAYTIME_H = "createMinPlaytimeHours";
    public static final String LEVEL_COSTS = "levelCosts";           // csv for levels 2..5
    public static final String LEVEL_XP = "levelXp";                 // csv cumulative xp for levels 2..5
    public static final String LEVEL_SLOTS = "levelSlots";           // csv levels 1..5
    public static final String TAG_CHANGE_COST = "tagChangeCost";
    public static final String RENAME_COST = "renameCost";
    public static final String REROLL_COST = "rerollCost";
    public static final String MIN_DEP_SHARE_PCT = "minDepositSharePct";
    public static final String DEPOSIT_MIN = "depositMin";
    public static final String DEPOSIT_MAX = "depositMax";
    public static final String DEPOSIT_DAILY_MAX = "depositDailyMax";
    public static final String DEPOSIT_COOLDOWN_S = "depositCooldownSeconds";
    public static final String FOUNDER_WEEKS = "founderTaxFreeWeeks";
    public static final String AUTO_DISBAND = "autoDisband";
    public static final String FROZEN_ALL = "frozen_all";
    public static final String PERSONAL_GOAL_PTC = "personalGoalPtc";
    public static final String PERSONAL_GOAL_MIN_TYPES = "personalGoalMinTypes";
    public static final String PERSONAL_GOAL_PER_TYPE = "personalGoalPerType";
    public static final String ITEM_RECIPIENTS_PER_CLAN = "itemRecipientsPerClan";
    public static final String ITEM_WEEKLY_BUDGET = "itemWeeklyBudget";
    public static final String DISSOLVE_BANK_THRESHOLD = "dissolveBankThreshold";
    public static final String TIER_GROUPS = "tierGroups";           // json: rank -> LP group; "_context" = LP context (owner-approved 10-24, Phase 0 G10)
    /**
     * Default tierGroups: ladder aprendiz 1, experto 2, elite 3, pro 4, maestro 5, leyenda 6, titan 7 (the order is LuckPermsPortImpl.LADDER; the
     * highest group the player is in wins), each rank mapped to the LP group of the same name, context server=survival. Every other group
     * (vip, youtuber, mvp, staff...) is not listed, so it is ignored (tier 0 = no paid rank).
     */
    public static final String DEFAULT_TIER_GROUPS =
            "{\"aprendiz\":\"aprendiz\",\"experto\":\"experto\",\"elite\":\"elite\",\"pro\":\"pro\",\"maestro\":\"maestro\","
                    + "\"leyenda\":\"leyenda\",\"titan\":\"titan\",\"_context\":\"server=survival\"}";
    /** owner 11-15: a cracked (offline-mode) leader's paid rank counts for the clan tag perks like a premium leader's; false = level route only (the old design 5.3 rule) */
    public static final String CRACKED_LEADER_RANK = "crackedLeaderRank";
    public static final String COMPOSER_ENABLED = "composerEnabled";
    /** owner 10-26: the clan tag next to the player name (chat nickname, tablist, nametag) only for players with a paid rank (tierGroups) */
    public static final String TAG_NEEDS_RANK = "tagNeedsRank";
    /** visible-character cap of the composed Carbon nickname (tag + gym badge + name); see ClanNameComposer */
    public static final String COMPOSER_MAX_LENGTH = "composerMaxLength";

    // ---- clan chat (0.1.6) ----
    public static final String CHAT_ENABLED = "chatEnabled";
    public static final String CHAT_TOGGLE_INTERCEPT = "chatToggleIntercept";
    public static final String CHAT_MAX_LENGTH = "chatMaxLength";
    public static final String CHAT_COOLDOWN_MS = "chatCooldownMs";
    public static final String CHAT_LOG_ENABLED = "chatLogEnabled";
    public static final String CHAT_LOG_MAX_KB = "chatLogMaxKb";
    public static final String CHAT_LOG_KEEP = "chatLogKeep";
    public static final String CHAT_REDIS_WARN_SEC = "chatRedisWarnSec";
    public static final String CHAT_TOGGLE_TTL_HOURS = "chatToggleTtlHours";
    /** 0.1.8.2: staff with the chat.spy permission see every clan chat without typing a command (false = the old opt-in /clanadmin espiar) */
    public static final String CHAT_SPY_AUTO = "chatSpyAuto";

    // ---- clan base, /clan base (0.1.7)
    public static final String HOME_ENABLED = "homeEnabled";
    public static final String HOME_SET_ROLE = "homeSetRole";
    public static final String HOME_WARMUP = "homeWarmupSeconds";
    public static final String HOME_COOLDOWN = "homeCooldownSeconds";
    public static final String HOME_MOVE_TENTHS = "homeMoveToleranceTenths";
    public static final String HOME_BLOCKED_DIMS = "homeBlockedDimensions";
    public static final String HOME_USE_GUARD = "homeUseGuardBlacklist";
    // Clan block shop (0.1.8)
    public static final String SHOP_ENABLED = "shopEnabled";
    public static final String SHOP_ROLE = "shopRole";
    public static final String SHOP_PRICE_PCT = "shopPricePct";
    public static final String SHOP_MAX_UNITS = "shopMaxUnits";
    public static final String SHOP_OFFICER_DAILY_MAX = "shopOfficerDailyMax";
    public static final String SHOP_SOURCE_PREFIX = "shopSourcePrefix";
    public static final String SHOP_ANNOUNCE = "shopAnnounce";
    public static final String SHOP_CLAN_WEEKLY_MAX = "shopClanWeeklyMax";
    public static final String SHOP_ANNOUNCE_MIN = "shopAnnounceMinCost";

    public static Map<String, String> defaults() {
        Map<String, String> m = new LinkedHashMap<>();
        m.put(TAX_PER_MEMBER, "2000");
        m.put(TAX_BASE, "10000,15000,22500,32500,45000");
        m.put(CREATE_COST, "50000");
        m.put(LEVEL_COSTS, "25000,75000,200000,400000");
        m.put(LEVEL_XP, "2000,6000,14000,30000");
        m.put(LEVEL_SLOTS, "10,15,20,25,30");
        m.put(TAG_CHANGE_COST, "12500");
        m.put(RENAME_COST, "50000");
        m.put(REROLL_COST, "15000");
        m.put(MIN_DEP_SHARE_PCT, "50");
        m.put(DEPOSIT_MIN, "1000");
        m.put(DEPOSIT_MAX, "500000");
        m.put(DEPOSIT_DAILY_MAX, "2000000");
        m.put(DEPOSIT_COOLDOWN_S, "5");
        m.put(FOUNDER_WEEKS, "2");
        m.put(AUTO_DISBAND, "false");
        m.put(FROZEN_ALL, "false");
        m.put(PERSONAL_GOAL_PTC, "200");
        m.put(PERSONAL_GOAL_MIN_TYPES, "2");
        m.put(PERSONAL_GOAL_PER_TYPE, "40");
        m.put(ITEM_RECIPIENTS_PER_CLAN, "8");
        m.put(ITEM_WEEKLY_BUDGET, "200");
        m.put(DISSOLVE_BANK_THRESHOLD, "100000");
        m.put(TIER_GROUPS, DEFAULT_TIER_GROUPS);
        m.put(COMPOSER_ENABLED, "true");   // route C chat tag (owner 10-25); kill switch: clanadmin config composerEnabled false
        m.put(COMPOSER_MAX_LENGTH, "32");
        m.put(TAG_NEEDS_RANK, "true");
        m.put(CRACKED_LEADER_RANK, "true");
        // real-time clan XP (0.1.6): OFF by default; a missing row must read as the safe default on every node
        m.put("xpLiveEnabled", "false");
        m.put("xpLiveFullNodes", "survival,survival2");
        m.put("xpLiveSweepSec", "300");
        m.put("xpLiveFullPassSec", "1800");
        m.put("xpLiveMinGapSec", "10");
        m.put("xpLiveMinVersion", "0.1.6");
        m.put("xpLiveGateTickSec", "30");
        m.put("xpLiveGateCacheSec", "60");
        m.put("xpLiveBatchSize", "10");
        m.put("xpLiveBatchPauseMs", "100");
        m.put("xpLiveFirstSweepSec", "20");
        m.put("lideresHookLive", "false");
        // clan chat (0.1.6)
        m.put(CHAT_ENABLED, "true");
        m.put(CHAT_TOGGLE_INTERCEPT, "true");
        m.put(CHAT_MAX_LENGTH, "200");
        m.put(CHAT_COOLDOWN_MS, "1500");
        m.put(CHAT_LOG_ENABLED, "true");
        m.put(CHAT_LOG_MAX_KB, "5120");
        m.put(CHAT_LOG_KEEP, "5");
        m.put(CHAT_REDIS_WARN_SEC, "120");
        m.put(CHAT_TOGGLE_TTL_HOURS, "168");
        m.put(CHAT_SPY_AUTO, "true");
        // clan base (0.1.7)
        m.put(HOME_ENABLED, "true");
        m.put(HOME_SET_ROLE, "1");
        m.put(HOME_WARMUP, "5");
        m.put(HOME_COOLDOWN, "300");
        m.put(HOME_MOVE_TENTHS, "5");
        m.put(HOME_BLOCKED_DIMS, "minigame:minigame,cobbleroyale:arena,minecraft:areazero,dawndungeons:expeditions");
        m.put(HOME_USE_GUARD, "true");
        m.put(SHOP_ENABLED, "false");
        m.put(SHOP_ROLE, "2");
        m.put(SHOP_PRICE_PCT, "100");
        m.put(SHOP_MAX_UNITS, "2304");
        m.put(SHOP_OFFICER_DAILY_MAX, "250000");
        m.put(SHOP_SOURCE_PREFIX, "tienda_bloques_");
        m.put(SHOP_ANNOUNCE, "true");
        m.put(SHOP_CLAN_WEEKLY_MAX, "400000");
        m.put(SHOP_ANNOUNCE_MIN, "2000");
        return m;
    }
}
