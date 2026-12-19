package com.cobblegames.clans.prize;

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

/** Prize rows and the player-facing queue (design 6.8). Bank money prizes are ledger rows written by week S3; this module handles ITEM prizes only. */
public interface PrizeService {
    /** Inside the S3 transaction: top contributors (itemRecipientsPerClan), item-eligible only, one clan_prizes row each (UNIQUE makes it idempotent). */
    int enqueueInTx(Tx tx, ClanRow clan, int weekId, List<MemberWeekRow> ranked, String prizeKind) throws java.sql.SQLException;
    CompletableFuture<List<PrizeView>> forPlayer(UUID player);
    CompletableFuture<Result<Ack>> adminResend(Actor admin, long prizeId);
    record PrizeView(long id, String kind, PrizeState state, int queuePosition) {}
}
