package com.cobblegames.clans.admin;

import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.store.AuditDao;

import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Append-only clan_audit writer. {@link #append} queues its own transaction on the DB thread and never blocks the caller;
 * {@link #appendInTx} joins a service's open transaction so the audit row commits or rolls back with the change it describes.
 */
public final class DefaultAuditLog implements AuditLog {
    private final Database db;
    private final AuditDao dao;

    public DefaultAuditLog(Database db, AuditDao dao) {
        this.db = db;
        this.dao = dao;
    }

    @Override
    public CompletableFuture<Void> append(ActorKind kind, UUID actor, long clanId, String action, String detailJson) {
        return db.tx(tx -> {
            appendInTx(tx, kind, actor, clanId, action, detailJson);
            return (Void) null;
        });
    }

    @Override
    public void appendInTx(Tx tx, ActorKind kind, UUID actor, long clanId, String action, String detailJson) throws SQLException {
        dao.append(tx, new AuditEntry(0L, tx.now(), tx.node(), actor, kind == null ? ActorKind.SYSTEM : kind, clanId,
                action == null ? "" : action, detailJson == null || detailJson.isEmpty() ? "{}" : detailJson));
    }
}
