package com.cobblegames.clans.membership;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.admin.AuditLog;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.config.ClansConfig;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.model.ActorKind;
import com.cobblegames.clans.model.AuditEntry;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.PlayerRow;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.store.Daos;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SyncService;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Every 10 minutes on workers nodes (FULL). Plan on the DB thread with one read pass, then ONE transaction per clan that re-checks
 * everything under the clan lock (two nodes running it at once is harmless):
 * 1. purge expired invites / requests / cooldowns / reservations,
 * 2. due 72 h disbands (second-officer confirmation required above dissolveBankThreshold),
 * 3. leader unseen for 21 days: hand over to the oldest officer with 14+ days in the clan, never to a plain member (design 8.3).
 * Chained futures only: the body of a step never waits on another DB call (single DB thread).
 */
public final class DefaultMembershipMaintenance implements MembershipMaintenance {
    private static final long NO_SUCCESSOR_REPEAT_S = 86_400L;

    private final Database db;
    private final Daos daos;
    private final SyncService sync;
    private final AuditLog audit;
    private final DisbandService disband;
    private final DefaultClanService clans;
    private final SettingsHolder settings;
    private final ConfigManager config;
    private final Supplier<Notifier> notifier;

    public DefaultMembershipMaintenance(Database db, Daos daos, SyncService sync, AuditLog audit, DisbandService disband, DefaultClanService clans,
                                        SettingsHolder settings, ConfigManager config, Supplier<Notifier> notifier) {
        this.db = db; this.daos = daos; this.sync = sync; this.audit = audit; this.disband = disband; this.clans = clans;
        this.settings = settings; this.config = config; this.notifier = notifier;
    }

    private record Plan(List<Long> disbands, List<Long> inactiveLeaders) {}

    private record Disbanded(String clanName, List<UUID> members) {}

    @Override
    public CompletableFuture<Integer> runOnce() {
        ClansConfig cfg = config.current();
        if (!cfg.nodeMode.runsWorkers || cfg.readOnly || sync.state() != NodeState.READY) return CompletableFuture.completedFuture(0);
        return db.tx(tx -> {
            daos.social().purgeExpired(tx, tx.now());
            long now = tx.now();
            // Retention: dedup keys older than 4 weeks and mission batch markers older than 48 h are useless (batches retry within seconds).
            try {
                int oldWeek = new com.cobblegames.clans.week.WeekCalendar(java.time.ZoneId.of(cfg.timezone)).weekIdOf(now - 28L * 86_400L);
                try (java.sql.PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_event_dedup WHERE week_id<?")) {
                    ps.setInt(1, oldWeek);
                    ps.executeUpdate();
                }
                try (java.sql.PreparedStatement ps = tx.conn().prepareStatement("DELETE FROM clan_progress_batches WHERE ts<?")) {
                    ps.setLong(1, now - 172_800L);
                    ps.executeUpdate();
                }
            } catch (java.time.DateTimeException bad) {
                // invalid timezone is rejected at config validation; nothing to purge then
            }
            // Free the UNIQUE name/tag of clans disbanded more than 30 days ago (the row itself stays for the audit trail).
            try (java.sql.PreparedStatement ps = tx.conn().prepareStatement(
                    "UPDATE clans SET name_key=CONCAT(?,id), tag_key=CONCAT(?,id) WHERE state='DISBANDED' AND disbanded_at>0 AND disbanded_at<? AND name_key NOT LIKE ?")) {
                ps.setString(1, MembershipRules.RELEASED_KEY_PREFIX);
                ps.setString(2, MembershipRules.RELEASED_KEY_PREFIX);
                ps.setLong(3, now - MembershipRules.live().nameReservationS());
                ps.setString(4, MembershipRules.RELEASED_KEY_PREFIX + "%");
                ps.executeUpdate();
            }
            Map<Long, List<MemberRow>> byClan = new HashMap<>();
            for (MemberRow m : daos.members().all(tx)) byClan.computeIfAbsent(m.clanId(), k -> new ArrayList<>()).add(m);
            List<Long> due = new ArrayList<>();
            List<Long> inactive = new ArrayList<>();
            for (ClanRow c : daos.clans().allLive(tx)) {
                if (c.state() == ClanState.DISBANDED) continue;
                if (MembershipRules.disbandDue(c.dissolveRequestedAt(), now)) due.add(c.id());
                MemberRow leader = null;
                for (MemberRow m : byClan.getOrDefault(c.id(), List.of())) if (m.uuid().equals(c.leaderUuid())) leader = m;
                if (leader != null) {
                    long seen = daos.players().byUuid(tx, leader.uuid()).map(PlayerRow::lastSeen).orElse(0L);
                    if (MembershipRules.leaderInactive(MembershipRules.lastActivity(leader.lastSeen(), seen, leader.joinedAt()), now)) inactive.add(c.id());
                }
            }
            return new Plan(due, inactive);
        }).thenCompose(plan -> {
            CompletableFuture<Integer> chain = CompletableFuture.completedFuture(0);
            for (long id : plan.disbands()) chain = chain.thenCompose(n -> disbandOne(id).thenApply(ok -> n + (ok ? 1 : 0)));
            for (long id : plan.inactiveLeaders()) chain = chain.thenCompose(n -> handOverOne(id).thenApply(ok -> n + (ok ? 1 : 0)));
            return chain;
        }).exceptionally(e -> {
            if (!Database.isUnavailable(e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e)) {
                ClansMod.LOGGER.warn("[RiskersClans] mantenimiento de membresia: {}", e.toString());
            }
            return 0;
        });
    }

    /** @return true when the clan was disbanded. */
    private CompletableFuture<Boolean> disbandOne(long id) {
        return db.tx(tx -> {
            ClanRow clan = daos.clans().lockById(tx, id).orElse(null);
            if (clan == null || clan.state() == ClanState.DISBANDED) return (Disbanded) null;
            if (!MembershipRules.disbandDue(clan.dissolveRequestedAt(), tx.now())) return (Disbanded) null;
            List<UUID> members = new ArrayList<>();
            for (MemberRow m : daos.members().byClan(tx, id)) members.add(m.uuid());
            long threshold = settings.get().num(SettingKeys.DISSOLVE_BANK_THRESHOLD);
            if (MembershipRules.needsSecondOfficer(clan.bankTotal(), threshold, members.size())
                    && !clans.hasSecondConfirmation(tx, id, clan.dissolveRequestedAt())) {
                return (Disbanded) null; // waits for an officer's confirmation (or a cancel); a solo leader never waits
            }
            disband.disbandInTx(tx, clan, "leader");
            audit.appendInTx(tx, ActorKind.SYSTEM, MembershipRules.SYSTEM, id, "disband.execute", DefaultClanService.json("req", clan.dissolveRequestedAt()));
            return new Disbanded(clan.name(), members);
        }).thenCompose(done -> {
            if (done == null) return CompletableFuture.completedFuture(false);
            Notifier n = notifier.get();
            if (n != null) {
                for (UUID u : done.members()) {
                    try { n.toPlayer(u, MembershipMessages.text("notify.disbanded", "clan", done.clanName())); } catch (RuntimeException ignored) { }
                }
            }
            return sync.refreshClans(List.of(id)).handle((v, e) -> true);
        });
    }

    /** @return true when a hand-over happened. */
    private CompletableFuture<Boolean> handOverOne(long id) {
        record Result2(UUID newLeader, String clanName, boolean noSuccessorNew) {}
        return db.tx(tx -> {
            ClanRow clan = daos.clans().lockById(tx, id).orElse(null);
            if (clan == null || clan.state() == ClanState.DISBANDED) return (Result2) null;
            long now = tx.now();
            List<MemberRow> all = daos.members().byClan(tx, id);
            MemberRow leader = null;
            for (MemberRow m : all) if (m.uuid().equals(clan.leaderUuid())) leader = m;
            if (leader == null) return (Result2) null;
            long seen = daos.players().byUuid(tx, leader.uuid()).map(PlayerRow::lastSeen).orElse(0L);
            if (!MembershipRules.leaderInactive(MembershipRules.lastActivity(leader.lastSeen(), seen, leader.joinedAt()), now)) return (Result2) null;
            Optional<MemberRow> succ = MembershipRules.successor(all, now);
            if (succ.isEmpty()) {
                for (AuditEntry e : daos.audit().byClanAction(tx, id, "leader.inactive_no_successor", 3)) {
                    if ("leader.inactive_no_successor".equals(e.action()) && now - e.at() < NO_SUCCESSOR_REPEAT_S) return (Result2) null;
                }
                audit.appendInTx(tx, ActorKind.SYSTEM, MembershipRules.SYSTEM, id, "leader.inactive_no_successor", DefaultClanService.json("leader", leader.uuid()));
                return new Result2(null, clan.name(), true);
            }
            clans.handoverInTx(tx, clan, leader, succ.get(), all, clan.leaderXferUntil(), ActorKind.SYSTEM, MembershipRules.SYSTEM, "auto");
            return new Result2(succ.get().uuid(), clan.name(), false);
        }).thenCompose(r -> {
            if (r == null) return CompletableFuture.completedFuture(false);
            Notifier n = notifier.get();
            if (r.noSuccessorNew()) {
                if (n != null) {
                    try {
                        n.toStaff(MembershipMessages.text("notify.staff_no_successor", "clan", r.clanName()));
                        n.toClan(id, MembershipMessages.text("notify.clan_no_successor"));
                    } catch (RuntimeException ignored) { }
                }
                return CompletableFuture.completedFuture(false);
            }
            return sync.refreshClans(List.of(id)).handle((v, e) -> {
                if (n != null) {
                    try { n.toPlayer(r.newLeader(), MembershipMessages.text("notify.new_leader", "clan", r.clanName())); } catch (RuntimeException ignored) { }
                }
                return true;
            });
        });
    }
}
