package com.cobblegames.clans.home;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.store.HomeDao;
import com.google.gson.JsonObject;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/** One transaction per call; the audit row commits with the change (actions home.set / home.clear). */
public final class DefaultHomeService implements HomeService {
    private final Database db;
    private final Daos daos;
    private final HomeDao dao;
    private final AuditLog audit;

    public DefaultHomeService(Database db, Daos daos, HomeDao dao, AuditLog audit) {
        this.db = db;
        this.daos = daos;
        this.dao = dao;
        this.audit = audit;
    }

    @Override
    public CompletableFuture<Optional<ClanHome>> find(long clanId) {
        return db.read(tx -> dao.get(tx, clanId).map(ClanHome::fromJson));
    }

    @Override
    public CompletableFuture<Result<ClanHome>> set(Actor actor, ClanHome home, ClanSettings settings) {
        return db.tx(tx -> {
            Optional<MemberRow> member = daos.members().byUuid(tx, actor.uuid());
            if (member.isEmpty()) return Result.<ClanHome>err(ErrorCode.NOT_IN_CLAN);
            long clanId = member.get().clanId();
            Optional<ClanRow> clan = daos.clans().byId(tx, clanId);
            if (clan.isEmpty() || clan.get().state() == ClanState.DISBANDED) return Result.<ClanHome>err(ErrorCode.NOT_IN_CLAN);
            if (!HomeRules.canSet(settings, member.get().role())) return Result.<ClanHome>err(ErrorCode.NO_PERMISSION, "home_role");
            String json = home.toJson();
            if (json.length() > ClanHome.MAX_JSON) return Result.<ClanHome>err(ErrorCode.CONFLICT, "home_too_long");
            Optional<ClanHome> previous = dao.get(tx, clanId).map(ClanHome::fromJson);
            dao.put(tx, clanId, json);
            audit.appendInTx(tx, ActorKind.PLAYER, actor.uuid(), clanId, "home.set",
                    detail("server", home.server(), "dimension", home.dimension(), "x", home.x(), "y", home.y(), "z", home.z(),
                            "claim", home.claimId(), "owner", home.owner(),
                            "previous", previous.map(p -> p.server() + ":" + p.dimension() + ":" + p.x() + "," + p.y() + "," + p.z()).orElse("")));
            return Result.ok(home);
        });
    }

    @Override
    public CompletableFuture<Result<ClanHome>> clear(Actor actor, ClanSettings settings) {
        return db.tx(tx -> {
            Optional<MemberRow> member = daos.members().byUuid(tx, actor.uuid());
            if (member.isEmpty()) return Result.<ClanHome>err(ErrorCode.NOT_IN_CLAN);
            long clanId = member.get().clanId();
            if (!HomeRules.canSet(settings, member.get().role())) return Result.<ClanHome>err(ErrorCode.NO_PERMISSION, "home_role");
            Optional<ClanHome> existing = dao.get(tx, clanId).map(ClanHome::fromJson);
            if (!dao.delete(tx, clanId)) return Result.<ClanHome>err(ErrorCode.NOT_FOUND, "home");
            audit.appendInTx(tx, ActorKind.PLAYER, actor.uuid(), clanId, "home.clear",
                    detail("server", existing.map(ClanHome::server).orElse(""), "dimension", existing.map(ClanHome::dimension).orElse("")));
            return Result.ok(existing.orElse(null));
        });
    }

    private static String detail(Object... kv) {
        JsonObject o = new JsonObject();
        for (int i = 0; i + 1 < kv.length; i += 2) o.addProperty(String.valueOf(kv[i]), String.valueOf(kv[i + 1]));
        return o.toString();
    }
}
