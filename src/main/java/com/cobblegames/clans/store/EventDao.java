package com.cobblegames.clans.store;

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

public interface EventDao {
    long append(Tx tx, long clanId, EventKind kind, long version) throws java.sql.SQLException;
    /** Rows with seq greater than lastSeq OR ts at least rereadFromTs (gap tolerance, design 3.3). Distinct on (clan_id, kind) keeping max version is fine. */
    List<ClanEvent> since(Tx tx, long lastSeq, long rereadFromTs) throws java.sql.SQLException;
    long maxSeq(Tx tx) throws java.sql.SQLException;
    /** clan_meta.min_seq: lowest seq still retained; a node whose last seq is below it must do a full reload. */
    long minSeq(Tx tx) throws java.sql.SQLException;
    /** Deletes rows older than olderThanTs (24 h) and records min_seq. */
    int trim(Tx tx, long olderThanTs) throws java.sql.SQLException;
}
