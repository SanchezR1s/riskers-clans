package com.cobblegames.clans.membership;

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

/** Shared by ClanService.confirmDisband, MembershipMaintenance and tax S5. Soft disband: members released, name and tag reserved 30 days, rows kept 90 days. */
public interface DisbandService {
    /** In the caller's transaction. */
    void disbandInTx(Tx tx, ClanRow lockedClan, String reason) throws java.sql.SQLException;
    CompletableFuture<Result<Ack>> restore(Actor admin, long clanId);
}
