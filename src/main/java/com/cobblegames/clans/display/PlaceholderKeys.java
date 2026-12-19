package com.cobblegames.clans.display;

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
 * Every placeholder under namespace riskers_clans (pb4). Ceremony GUIs and TAB read ONLY these; every GUI action is a /clan command.
 * Callbacks run OFF the server thread: read SnapshotHolder only, return the empty string on any failure (never raw percent text).
 * Indexed families: N = 1..max shown in the list.
 */
public final class PlaceholderKeys {
    private PlaceholderKeys() {}
    public static final String NAMESPACE = "riskers_clans";
    // tag surfaces (TAB tabprefix/tagprefix, Carbon route A)
    public static final String TAG_CHAT = "tag_chat", TAG_TAB = "tag_tab", TAG_NT = "tag_nt", TAG_PLAIN = "tag_plain";
    // own clan
    public static final String HAS_CLAN = "has_clan", NAME = "name", LEVEL = "level", ROLE = "role", STATE = "state", MOTTO = "motto",
            MEMBERS = "members", SLOTS = "slots", XP = "xp", XP_NEXT = "xp_next", LEADER = "leader", RECRUITING = "recruiting",
            STREAK = "streak", DIVISION = "division", RANK = "rank", RIVAL = "rival";
    // bank and tax
    public static final String BANK = "bank", BANK_DEP = "bank_dep", BANK_PRIZE = "bank_prize", TAX_NEXT = "tax_next",
            TAX_STATE = "tax_state", UNPAID_WEEKS = "unpaid_weeks";
    // families
    public static final String MEMBER_NAME = "member_name N", MEMBER_ROLE = "member_role N", MEMBER_SEEN = "member_seen N",
            MEMBER_POINTS = "member_points N", MEMBER_ELIGIBLE = "member_eligible N";
    public static final String MISSION_TYPE = "mission_type N", MISSION_TARGET = "mission_target N", MISSION_PROGRESS = "mission_progress N",
            MISSION_PCT = "mission_pct N", MISSION_BAR = "mission_bar N";
    public static final String TOP_NAME = "top_name N", TOP_LEVEL = "top_level N", TOP_SCORE = "top_score N", TOP_TAG = "top_tag N";
    public static final String DIR_NAME = "dir_name N", DIR_MEMBERS = "dir_members N", DIR_RECRUITING = "dir_recruiting N", DIR_TAG = "dir_tag N";
    public static final String INVITE_CLAN = "invite_clan N", INVITES = "invites", REQUESTS = "requests";
    public static final String PRIZE_STATE = "prize_state N", PRIZE_KIND = "prize_kind N", PRIZE_POS = "prize_pos N";
    public static final String LOCKED_REASON = "locked_reason KIND ID", PREVIEW = "tag_preview",
            TAG_ITEM_NAME = "tag_item_name KIND ID", TAG_ITEM_LORE = "tag_item_lore KIND ID", TAG_ITEM_CATEGORY = "tag_item_category KIND ID",
            MISSION_DESC = "mission_desc N";
    public static final String COUNTDOWN = "week_countdown", HAPPY_HOUR = "happy_hour", ELIGIBILITY = "eligibility", NODE_STATE = "node_state";
}
