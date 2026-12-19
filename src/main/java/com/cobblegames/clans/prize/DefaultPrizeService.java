package com.cobblegames.clans.prize;

import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.db.Tx;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.MemberWeekRow;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.PrizeRow;
import com.cobblegames.clans.model.PrizeState;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.week.Eligibility;
import com.cobblegames.clans.week.WeekJson;
import com.cobblegames.clans.week.WeekTuning;
import com.google.gson.JsonObject;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Item prizes. {@link #enqueueInTx} runs INSIDE the S3 transaction: top contributors (itemRecipientsPerClan, default 8), item-eligible only (qualified,
 * >= 10 h total play, online-mode or >= 10 h), one clan_prizes row each; the UNIQUE(clan, week, kind, uuid) key makes a re-run a no-op. Bank money prizes are
 * ledger rows written by S3, never here. No gems, no gem-shop items and no Pokemon: the preset id comes from clan_settings {@code prizePreset.<KIND>}
 * (default {@code clans_<kind>}), a Courier preset that staff defines.
 */
public final class DefaultPrizeService implements PrizeService {
    private static final int VIEW_LIMIT = 20;

    private final Database db;
    private final Daos daos;
    private final SettingsHolder settings;
    private final AuditLog audit;

    public DefaultPrizeService(Database db, Daos daos, SettingsHolder settings, AuditLog audit) {
        this.db = db;
        this.daos = daos;
        this.settings = settings;
        this.audit = audit;
    }

    @Override
    public int enqueueInTx(Tx tx, ClanRow clan, int weekId, List<MemberWeekRow> ranked, String prizeKind) throws SQLException {
        ClanSettings s = settings.get();
        int max = (int) Math.max(0L, s.num(SettingKeys.ITEM_RECIPIENTS_PER_CLAN));
        if (max == 0 || ranked == null || ranked.isEmpty()) return 0;
        String preset = WeekTuning.str(s, WeekTuning.ITEM_PRESET_PREFIX + prizeKind, "clans_" + prizeKind.toLowerCase(Locale.ROOT));
        List<MemberWeekRow> sorted = new ArrayList<>(ranked);
        sorted.sort(Comparator.comparingLong(MemberWeekRow::points).reversed().thenComparing(m -> m.uuid().toString()));
        int queued = 0;
        for (MemberWeekRow m : sorted) {
            if (queued >= max) break;
            if (!m.eligible()) continue;
            Optional<MemberRow> member = daos.members().byUuid(tx, m.uuid());
            if (member.isEmpty() || member.get().clanId() != clan.id()) continue;
            Optional<PlayerRow> pr = daos.players().byUuid(tx, m.uuid());
            long playtime = Math.max(pr.map(PlayerRow::playtimeS).orElse(0L), member.get().playtimeS());
            boolean online = pr.map(PlayerRow::onlineMode).orElse(member.get().onlineMode());
            // qualification was settled by S2 (eligible flag); here only the stricter item rules are added
            Eligibility.Inputs in = new Eligibility.Inputs(playtime, Long.MAX_VALUE / 4, true, WeekJson.byType(m.pointsByTypeJson()), online);
            if (!Eligibility.itemEligible(in, s)) continue;
            JsonObject payload = new JsonObject();
            payload.addProperty("preset", preset);
            payload.addProperty("kind", prizeKind);
            payload.addProperty("clan", clan.name());
            PrizeRow row = new PrizeRow(0L, clan.id(), weekId, m.uuid(), prizeKind, payload.toString(), PrizeState.PENDING, 0, "", 0L);
            if (daos.prizes().enqueue(tx, row)) queued++;
        }
        return queued;
    }

    @Override
    public CompletableFuture<List<PrizeView>> forPlayer(UUID player) {
        return db.read(tx -> {
            List<PrizeView> out = new ArrayList<>();
            for (PrizeRow r : daos.prizes().forPlayer(tx, player, VIEW_LIMIT)) {
                out.add(new PrizeView(r.id(), r.kind(), r.state(), daos.prizes().queuePosition(tx, r.id())));
            }
            return out;
        });
    }

    @Override
    public CompletableFuture<Result<Ack>> adminResend(Actor admin, long prizeId) {
        if (admin == null || !admin.staff()) return CompletableFuture.completedFuture(Result.err(ErrorCode.NO_PERMISSION));
        return db.tx(tx -> {
            Optional<PrizeRow> row = daos.prizes().byId(tx, prizeId);
            if (row.isEmpty()) return Result.<Ack>err(ErrorCode.NOT_FOUND);
            PrizeRow r = row.get();
            if (r.state() == PrizeState.SENDING) return Result.<Ack>err(ErrorCode.CONFLICT, "el envio esta en curso");
            if (r.state() == PrizeState.PENDING) return Result.ok(Ack.OK);
            daos.prizes().finish(tx, prizeId, PrizeState.PENDING);
            if (audit != null) {
                audit.appendInTx(tx, ActorKind.ADMIN, admin.uuid(), r.clanId(), "prize_resend",
                        "{\"prize\":" + prizeId + ",\"from\":\"" + r.state() + "\",\"player\":\"" + r.uuid() + "\"}");
            }
            return Result.ok(Ack.OK);
        });
    }
}
