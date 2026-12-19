package com.cobblegames.clans.sync;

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
 * Immutable world view served to the server thread and to placeholder callbacks on other threads (design 3.2).
 * Built ONLY by the DB thread (copy-and-swap), published through SnapshotHolder. Never mutate a published instance.
 */
public record ClanSnapshot(Map<UUID, PlayerClanView> players, Map<Long, ClanView> clans, Map<String, Long> clanIdByNameKey,
                           List<Long> ranking, long lastSeq, long builtAtMs, boolean stale) {
    public static final ClanSnapshot EMPTY = new ClanSnapshot(Map.of(), Map.of(), Map.of(), List.of(), 0L, 0L, true);

    public Optional<PlayerClanView> playerOf(UUID u) { return Optional.ofNullable(players.get(u)); }
    public Optional<ClanView> clan(long id) { return Optional.ofNullable(clans.get(id)); }
    public Optional<ClanView> clanOf(UUID u) { PlayerClanView p = players.get(u); return p == null ? Optional.empty() : clan(p.clanId()); }
}
