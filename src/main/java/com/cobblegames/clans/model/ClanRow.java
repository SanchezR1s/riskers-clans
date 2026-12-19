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

/**
 * Full clans row. Timestamps are epoch SECONDS in DB time; 0 means never or not set (all columns NOT NULL, design 4).
 * Strings are empty when unset. Immutable: DAOs return new instances.
 */
public record ClanRow(
        long id, String name, String nameKey, String tagText, String tagKey, String tagSpecJson, String tagRenderJson,
        ClanState state, int unpaidWeeks, int lastUnpaidWeek, int taxPaidWeek, long debt,
        int level, long xp, int xpAppliedWeek, long bankDep, long bankPrize,
        UUID leaderUuid, int leaderTier, long tierGraceUntil, String selectedByRank,
        Recruiting recruiting, String motto, int streak, int bestStreak, String weeklyEffect, long weeklyEffectUntil,
        long tagChangedAt, long leaderChangedAt, long leaderXferUntil, long dissolveRequestedAt,
        long taxHolidayUntil, long taxPauseUsedAt, long createdAt, long frozenAt, long disbandedAt, long version) {
    public long bankTotal() { return bankDep + bankPrize; }
}
