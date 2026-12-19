package com.cobblegames.clans.mission;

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
 * HOT PATH. Called on the SERVER thread from Cobblemon/Gyms/command hooks. Contract: O(1), no IO, no locks, no allocation beyond a map key,
 * bounded memory. Resolves player to clan through SnapshotHolder only. Drops silently (counter) when the node does not count missions, the player has
 * no clan, the clan is not ACTIVE/GRACE, or frozen_all is set. The ONLY work is LongAdder.add; MissionFlusher drains on the DB thread.
 */
public interface MissionEventSink {
    /** dedupKey 0 = none; otherwise a 64-bit key (pokemon uuid hash, egg id, pvp pair, challenger) deduped authoritatively in SQL. */
    void record(UUID player, MissionType type, long amount, long dedupKey);
    /** Staff/command source (clanadmin contribuir, Gyms hook). Same caps apply. */
    void recordExternal(UUID player, MissionType type, long amount, long dedupKey, String source);
    /** Points counted locally but not yet flushed, so menus show live numbers (DB value + this). */
    long unflushedClanPoints(long clanId, MissionType type);
    long unflushedPlayerPoints(UUID player);
    long droppedEvents();
    /** Event weights of a shiny / legendary capture (mission_pool.json CAPTURADORES, C6). Defaults = the old constants. */
    default int shinyWeight() { return 20; }
    default int legendaryWeight() { return 10; }
}
