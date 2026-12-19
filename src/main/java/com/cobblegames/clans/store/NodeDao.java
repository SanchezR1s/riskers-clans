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

public interface NodeDao {
    void heartbeat(Tx tx, NodeRow row) throws java.sql.SQLException;
    List<NodeRow> all(Tx tx) throws java.sql.SQLException;
    /** C12: the cluster-wide reload token (clan_meta.config_reload); empty until the first /clanadmin recargar todos. */
    java.util.Optional<String> reloadToken(Tx tx) throws java.sql.SQLException;
    /** C12: asks every node to reload its config files at its next heartbeat. */
    void requestReload(Tx tx, String token) throws java.sql.SQLException;
}
