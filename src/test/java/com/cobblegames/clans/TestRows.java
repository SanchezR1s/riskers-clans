package com.cobblegames.clans;

import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.Recruiting;

import java.util.UUID;

/** Test fixtures shared by the storage and sync tests. */
public final class TestRows {
    private TestRows() {}

    public static final String RENDER = "{\"chat\":\"<red>[T]\",\"tab\":\"&c[T]\",\"nametag\":\"&c[T]\",\"plain\":\"[T]\"}";

    public static ClanRow clan(long id, String name, int level, ClanState state, long version, UUID leader) {
        return new ClanRow(id, name, name.toLowerCase(), "T" + id, "t" + id, "{}", RENDER, state,
                0, 0, 0, 0L,
                level, 0L, 0, 1000L, 500L,
                leader, 0, 0L, "", Recruiting.OPEN,
                "lema", 0, 0, "",
                0L, 0L, 0L, 0L, 0L, 0L, 0L,
                1L, 0L, 0L, version);
    }

    public static MemberRow member(UUID u, long clanId, ClanRole role, long joinedAt, String name) {
        return new MemberRow(u, clanId, role, joinedAt, 0L, name, true, 0L);
    }

    public static MemberWeekRow weekMember(long clanId, int week, UUID u, long points, String byType) {
        return new MemberWeekRow(clanId, week, u, points, byType, false, false);
    }

    public static UUID uuid(int n) {
        return new UUID(0L, n);
    }
}
