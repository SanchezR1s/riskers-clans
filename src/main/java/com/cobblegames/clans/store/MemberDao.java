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

public interface MemberDao {
    Optional<MemberRow> byUuid(Tx tx, UUID uuid) throws java.sql.SQLException;
    List<MemberRow> byClan(Tx tx, long clanId) throws java.sql.SQLException;
    List<MemberRow> all(Tx tx) throws java.sql.SQLException;
    List<MemberRow> byClanIds(Tx tx, Collection<Long> clanIds) throws java.sql.SQLException;
    int count(Tx tx, long clanId) throws java.sql.SQLException;
    /** @return false when the uuid is already a member somewhere (PK). */
    boolean insert(Tx tx, MemberRow row) throws java.sql.SQLException;
    boolean delete(Tx tx, UUID uuid) throws java.sql.SQLException;
    boolean setRole(Tx tx, UUID uuid, ClanRole role) throws java.sql.SQLException;
}
