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

public interface AuditDao {
    void append(Tx tx, AuditEntry e) throws java.sql.SQLException;
    List<AuditEntry> byClan(Tx tx, long clanId, int limit) throws java.sql.SQLException;
    /** Newest rows of one action for the clan (a targeted query: the plain byClan window can be pushed out by busy clans). */
    List<AuditEntry> byClanAction(Tx tx, long clanId, String action, int limit) throws java.sql.SQLException;
    /** Like {@link #byClanAction} but only rows whose detail_json starts with {@code detailPrefix} (e.g. {"week":20261019,). */
    List<AuditEntry> byClanActionDetailPrefix(Tx tx, long clanId, String action, String detailPrefix, int limit) throws java.sql.SQLException;
    int purgeOlderThan(Tx tx, long ts) throws java.sql.SQLException;
}
