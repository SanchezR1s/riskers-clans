package com.cobblegames.clans.bank;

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
 * Bank flows (design 6.5, 6.7). The ONLY code that moves Pokedollars: Impactor is touched at deposit and create, always with
 * compensation after the debit. The bank is two balances (bank_dep, bank_prize); purchases need at least minDepositSharePct from bank_dep.
 */
public interface BankService {
    /** PENDING row, withdraw on the economy thread, APPLIED + credit; AMBIGUOUS result = NEEDS_REVIEW; failed credit after debit = automatic REFUND row. */
    CompletableFuture<Result<DepositReceipt>> deposit(Actor a, long amount);
    /** XP and money gated level-up (UPDATE conditional). */
    CompletableFuture<Result<ClanView>> buyLevel(Actor a);
    /** Re-roll, rename, tag change and similar purchases compose this inside THEIR transaction. */
    Result<ClanRow> chargeInTx(Tx tx, ClanRow lockedClan, LedgerKind kind, long amount, String idemKey) throws java.sql.SQLException;
    /** Staff adjustment with mandatory reason (ledger ADMIN row + audit). */
    CompletableFuture<Result<Ack>> adminAdjust(Actor admin, long clanId, long deltaDep, long deltaPrize, String reason);
    /** Recovery task body: every 60 s on the DB thread for this node; also at boot. @return rows reconciled. */
    CompletableFuture<Integer> recoverPending();
}
