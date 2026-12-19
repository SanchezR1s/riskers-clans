package com.cobblegames.clans.week;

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

/** Pure: seeded by hash(weekId) so every clan gets the same set (fair ranking). 1 Gran Meta + 3 specialities, +1 at level 4+, at least one always-doable, goal = base x (min(N,20)/10)^0.8 with N active members in the last 14 days (min 5). */
public interface MissionGenerator {
    List<MissionRow> generate(int weekId, ClanRow clan, int activeMembers, MissionPool pool);
    /** Wednesday swap of a speciality with 0 progress. */
    Optional<MissionRow> replacementFor(int weekId, MissionRow stale, MissionPool pool);
}
