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
 * Immutable cache entry published in the snapshot (design 3.3). Everything a placeholder or a read-only command needs.
 * version is the clans.version it was built from; applying a view with a lower or equal version is a no-op.
 */
public record ClanView(long id, String name, TagRender tag, ClanState state, int level, long xp, int maxSlots, int memberCount,
                       long bankDep, long bankPrize, UUID leaderUuid, String leaderName, Recruiting recruiting, String motto,
                       int streak, Division division, int rankPos, long nextTax, List<MissionView> missions,
                       List<UUID> memberUuids, long version,
                       List<MemberView> members, double score, long dissolveRequestedAt, int unpaidWeeks, TagSpec tagSpec,
                       String weeklyEffect, long weeklyEffectUntil) {
    /** Per-member data for the roster placeholders (name, role, last seen, week points, eligibility). Filled by the snapshot builder. */
    public record MemberView(UUID uuid, String name, ClanRole role, long lastSeen, long weekPoints, boolean eligible) {}

    /** Compact form without the extras (tests, creation results). */
    public ClanView(long id, String name, TagRender tag, ClanState state, int level, long xp, int maxSlots, int memberCount,
                    long bankDep, long bankPrize, UUID leaderUuid, String leaderName, Recruiting recruiting, String motto,
                    int streak, Division division, int rankPos, long nextTax, List<MissionView> missions,
                    List<UUID> memberUuids, long version) {
        this(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting, motto,
                streak, division, rankPos, nextTax, missions, memberUuids, version, List.of(), 0.0, 0L, 0, null, "", 0L);
    }

    /** Without the stored tag spec (snapshot files written by 0.1.1 and older, tests). */
    public ClanView(long id, String name, TagRender tag, ClanState state, int level, long xp, int maxSlots, int memberCount,
                    long bankDep, long bankPrize, UUID leaderUuid, String leaderName, Recruiting recruiting, String motto,
                    int streak, Division division, int rankPos, long nextTax, List<MissionView> missions,
                    List<UUID> memberUuids, long version, List<MemberView> members, double score, long dissolveRequestedAt, int unpaidWeeks) {
        this(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting, motto,
                streak, division, rankPos, nextTax, missions, memberUuids, version, members, score, dissolveRequestedAt, unpaidWeeks, null, "", 0L);
    }

    /** Without the weekly crown fields (snapshot files written by 0.1.8.3 and older, tests). */
    public ClanView(long id, String name, TagRender tag, ClanState state, int level, long xp, int maxSlots, int memberCount,
                    long bankDep, long bankPrize, UUID leaderUuid, String leaderName, Recruiting recruiting, String motto,
                    int streak, Division division, int rankPos, long nextTax, List<MissionView> missions,
                    List<UUID> memberUuids, long version, List<MemberView> members, double score, long dissolveRequestedAt, int unpaidWeeks, TagSpec tagSpec) {
        this(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting, motto,
                streak, division, rankPos, nextTax, missions, memberUuids, version, members, score, dissolveRequestedAt, unpaidWeeks, tagSpec, "", 0L);
    }

    public ClanView withExtras(List<MemberView> members, double score, long dissolveRequestedAt, int unpaidWeeks) {
        return new ClanView(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting,
                motto, streak, division, rankPos, nextTax, missions, memberUuids, version, List.copyOf(members), score, dissolveRequestedAt, unpaidWeeks, tagSpec,
                weeklyEffect, weeklyEffectUntil);
    }

    /** The clan's stored tag spec (what the tag editor draft starts from); null when unknown. */
    public ClanView withTagSpec(TagSpec spec) {
        return new ClanView(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting,
                motto, streak, division, rankPos, nextTax, missions, memberUuids, version, members, score, dissolveRequestedAt, unpaidWeeks, spec,
                weeklyEffect, weeklyEffectUntil);
    }

    /** The clan's weekly crown effect (CROWN_GOLD / CROWN_SILVER / CROWN_BRONZE) and expiry (epoch seconds). */
    public ClanView withCrown(String effect, long until) {
        return new ClanView(id, name, tag, state, level, xp, maxSlots, memberCount, bankDep, bankPrize, leaderUuid, leaderName, recruiting,
                motto, streak, division, rankPos, nextTax, missions, memberUuids, version, members, score, dissolveRequestedAt, unpaidWeeks, tagSpec,
                effect == null ? "" : effect, until);
    }

    public long bankTotal() { return bankDep + bankPrize; }
}
