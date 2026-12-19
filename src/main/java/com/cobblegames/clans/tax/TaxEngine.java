package com.cobblegames.clans.tax;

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
 * Weekly tax state machine (design 6.9). DB-thread, synchronous, composed INSIDE the weekly close transaction (S4) so the bank debit and the
 * ledger insert commit together; a duplicate idem_key rolls everything back (no double charge).
 * No accumulating debt (owner 10-24): paying unfreezes by paying only the CURRENT week; unpaid_weeks resets to 0.
 */
public interface TaxEngine {
    /** S4 for one clan and week T: locks the row, checks fencing via JobDao.holdsEpoch, pays or records TAX_MISSED. */
    TaxOutcome closeWeek(Tx tx, long clanId, int weekT, long ownerEpoch, boolean dryRun) throws java.sql.SQLException;
    /** "Pagar ahora": lider or officer pays the current week; clears GRACE/FROZEN. Idempotent through idem_key TAX:{clan}:{T}. */
    CompletableFuture<Result<Ack>> payCurrentWeek(Actor a);
    /** Leader only, once every 12 weeks: skips exactly the next weekly close. */
    CompletableFuture<Result<Ack>> pauseTax(Actor a);

    /** Projected tax for the next close, for menus, warnings and placeholders. */
    long projected(ClanRow clan, int currentMembers, ClanSettings settings);
}
