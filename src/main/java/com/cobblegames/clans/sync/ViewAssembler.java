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

/** Builds ClanView/PlayerClanView from rows (members, missions, rank position, next tax). Pure over its inputs; used by SyncService only. */
public interface ViewAssembler {
    ClanView assemble(ClanRow clan, List<MemberRow> members, List<MissionRow> missions, int rankPos, ClanSettings settings, Map<UUID, String> leaderNames);
    List<PlayerClanView> playerViews(ClanRow clan, List<MemberRow> members, TagRender render);
}
