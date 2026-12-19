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

/** Join/quit hook helper: PlayerDao.touch at most once per sync.lastSeenMinIntervalMinutes per player, on the DB thread (design 3.1 + 8.3). Works on DISPLAY nodes (column grants). */
public interface LastSeenWriter {
    /** Server thread: O(1) throttle check only; the write is queued to the DB thread. */
    void onJoin(UUID uuid, String name, boolean onlineMode);
    void onQuit(UUID uuid, long sessionSeconds);
}
