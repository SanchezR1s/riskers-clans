package com.cobblegames.clans.claims;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.SharedClaimDao;
import com.google.gson.JsonObject;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Share rows live in MariaDB, the decision lives in memory ({@link SharedClaimIndex}). Every method is one transaction on the DB thread;
 * the audit row commits with the change it describes. After a commit the index is rebuilt and published BEFORE the future completes.
 * Audit actions: claim.share, claim.unshare, claim.share_dropped (system: owner left the clan or the clan was disbanded).
 */
public final class DefaultSharedClaimService implements SharedClaimService {
    private final Database db;
    private final Daos daos;
    private final SharedClaimDao dao;
    private final AuditLog audit;
    private final Consumer<SharedClaimIndex> publisher;
    private volatile SharedClaimIndex current = SharedClaimIndex.EMPTY;

    public DefaultSharedClaimService(Database db, Daos daos, SharedClaimDao dao, AuditLog audit, Consumer<SharedClaimIndex> publisher) {
        this.db = db;
        this.daos = daos;
        this.dao = dao;
        this.audit = audit;
        this.publisher = publisher;
    }

    @Override public SharedClaimIndex index() { return current; }

    @Override
    public CompletableFuture<Result<ShareResult>> share(Actor actor, UUID claimId, String dimension, String label) {
        String server = db.nodeId();
        return db.tx(tx -> {
            Optional<MemberRow> member = daos.members().byUuid(tx, actor.uuid());
            if (member.isEmpty()) return Result.<ShareResult>err(ErrorCode.NOT_IN_CLAN);
            long clanId = member.get().clanId();
            Optional<ClanRow> clan = daos.clans().byId(tx, clanId);
            if (clan.isEmpty() || clan.get().state() == ClanState.DISBANDED) return Result.<ShareResult>err(ErrorCode.NOT_IN_CLAN);

            Optional<SharedClaim> existing = dao.find(tx, server, claimId);
            if (existing.isPresent() && existing.get().clanId() == clanId && existing.get().ownerUuid().equals(actor.uuid())) {
                return Result.ok(new ShareResult(existing.get(), false));
            }
            // re-sharing with a new clan replaces the row and does not count twice against the limit
            boolean replacing = existing.isPresent() && existing.get().ownerUuid().equals(actor.uuid());
            if (!replacing && dao.countByOwner(tx, server, actor.uuid()) >= com.cobblegames.clans.config.LiveRules.get().claimsMaxPerOwner()) return Result.<ShareResult>err(ErrorCode.LIMIT_REACHED, "claim");

            SharedClaim row = new SharedClaim(server, claimId, actor.uuid(), clanId, dimension == null ? "" : dimension,
                    label == null ? "" : label, replacing ? existing.get().createdAt() : tx.now());
            dao.upsert(tx, row);
            audit.appendInTx(tx, ActorKind.PLAYER, actor.uuid(), clanId, "claim.share",
                    detail("claim", claimId, "dimension", row.dimension(), "label", row.label(), "node", server,
                            "previousOwner", existing.map(e -> e.ownerUuid().toString()).orElse("")));
            return Result.ok(new ShareResult(row, true));
        }).thenCompose(r -> republish().thenApply(v -> r));
    }

    @Override
    public CompletableFuture<Result<SharedClaim>> unshare(Actor actor, UUID claimId) {
        String server = db.nodeId();
        return db.tx(tx -> {
            Optional<SharedClaim> existing = dao.find(tx, server, claimId);
            if (existing.isEmpty()) return Result.<SharedClaim>err(ErrorCode.NOT_FOUND, "claim");
            SharedClaim c = existing.get();
            boolean own = c.ownerUuid().equals(actor.uuid());
            if (!own && !actor.staff()) return Result.<SharedClaim>err(ErrorCode.NO_PERMISSION, "claim_owner");
            dao.delete(tx, server, claimId);
            audit.appendInTx(tx, own ? ActorKind.PLAYER : ActorKind.ADMIN, actor.uuid(), c.clanId(),
                    "claim.unshare", detail("claim", claimId, "owner", c.ownerUuid(), "label", c.label(), "node", server));
            return Result.ok(c);
        }).thenCompose(r -> republish().thenApply(v -> r));
    }

    @Override
    public CompletableFuture<Void> reload() { return republish(); }

    /** One transaction: drop orphans (one audit row each), then read the server's rows. A DB error keeps the last published index. */
    private CompletableFuture<Void> republish() {
        String server = db.nodeId();
        return db.tx(tx -> {
            List<SharedClaim> orphans = dao.orphans(tx, server);
            for (SharedClaim o : orphans) {
                if (dao.delete(tx, server, o.claimId())) {
                    audit.appendInTx(tx, ActorKind.SYSTEM, o.ownerUuid(), o.clanId(), "claim.share_dropped",
                            detail("claim", o.claimId(), "reason", "owner_not_in_clan", "node", server));
                }
            }
            return dao.byServer(tx, server);
        }).thenAccept(rows -> {
            SharedClaimIndex next = SharedClaimIndex.of(rows);
            current = next;
            publisher.accept(next);
        });
    }

    static String detail(Object... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) o.addProperty(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return o.toString();
    }
}
