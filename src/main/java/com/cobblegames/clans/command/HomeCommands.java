package com.cobblegames.clans.command;

import com.cobblegames.clans.claims.ClaimLocator;
import com.cobblegames.clans.claims.SharedClaimService;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.home.ClanHome;
import com.cobblegames.clans.home.GuardBlacklist;
import com.cobblegames.clans.home.HomeRules;
import com.cobblegames.clans.home.HomeService;
import com.cobblegames.clans.home.HomeTeleports;
import com.cobblegames.clans.home.ServerHomePort;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.NodeMode;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * /clan base [ir | fijar | ver | borrar | cancelar] and its alias /clan home. Bare = go to the clan base.
 * <p>Server thread: Flan lookups (in memory), Cobblemon battle check, the warm-up engine. The base itself lives in clan_meta and is read /
 * written on the DB thread ({@link HomeService}); the reply comes back through MainThread.apply. Nothing here blocks.
 */
public final class HomeCommands {
    private HomeCommands() {}

    public static LiteralArgumentBuilder<ServerCommandSource> literal(String name, Supplier<ServiceRegistry> sv, NodeMode mode) {
        LiteralArgumentBuilder<ServerCommandSource> t = CommandManager.literal(name);
        t.executes(c -> go(sv, c));
        for (String go : new String[] {"ir", "volver"}) t.then(CommandManager.literal(go).executes(c -> go(sv, c)));
        for (String set : new String[] {"fijar", "set", "establecer"}) t.then(CommandManager.literal(set).executes(c -> set(sv, c, mode)));
        for (String del : new String[] {"borrar", "quitar"}) t.then(CommandManager.literal(del).executes(c -> clear(sv, c, mode)));
        for (String info : new String[] {"ver", "info"}) t.then(CommandManager.literal(info).executes(c -> info(sv, c)));
        t.then(CommandManager.literal("cancelar").executes(c -> cancel(sv, c)));
        return t;
    }

    // ------------------------------------------------------------------------------------------------ ir

    private static int go(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ServerPlayerEntity p = src.getPlayerOrThrow();
        HomeService hs = svc(sv, HomeService.class);
        HomeTeleports tp = svc(sv, HomeTeleports.class);
        if (hs == null || tp == null) return fail(src, ErrorCode.MAINTENANCE);
        ClanSettings st = settings(sv);
        if (!HomeRules.enabled(st)) return failKey(src, "home.disabled");
        PlayerClanView mine = snap(sv).players().get(a.uuid());
        if (mine == null) return fail(src, ErrorCode.NOT_IN_CLAN);
        if (tp.isWarming(a.uuid())) return failKey(src, "home.err.pending");
        if (!a.staff()) {
            long cd = tp.cooldownLeft(a.uuid());
            if (cd > 0) {
                MembershipCommands.say(src, MembershipMessages.text("home.cooldown", "tiempo", MembershipMessages.durationShort(cd)));
                return 0;
            }
        }
        if (ServerHomePort.inCobblemonBattle(a.uuid())) return failKey(src, "home.err.battle");
        if (blocked(sv, st, p.getServerWorld().getRegistryKey().getValue().toString())) return failKey(src, "home.err.source_blocked");
        long clanId = mine.clanId();
        MainThread.apply(hs.find(clanId), opt -> {
            ServerPlayerEntity pl = src.getServer().getPlayerManager().getPlayer(a.uuid());
            if (pl == null) return;
            if (opt.isEmpty()) { MembershipCommands.say(src, MembershipMessages.text("home.none")); return; }
            ClanHome h = opt.get();
            ClanSettings live = settings(sv);
            String here = nodeId(sv);
            if (!h.server().equals(here)) {
                MembershipCommands.say(src, MembershipMessages.text("home.other_server", "servidor", serverName(h.server())));
                return;
            }
            String why = recheck(sv, a.uuid(), clanId, h);
            if (why != null) { MembershipCommands.say(src, MembershipMessages.text(why)); return; }
            HomeTeleports.Params prm = new HomeTeleports.Params(HomeRules.warmupSeconds(live), HomeRules.moveTolerance(live),
                    HomeRules.cooldownSeconds(live), a.staff());
            HomeTeleports.Started r = tp.start(a.uuid(), h, prm, id -> recheck(sv, id, clanId, h));
            switch (r.kind()) {
                case WARMING -> MembershipCommands.say(src, MembershipMessages.text("home.warmup", "s", r.arg()));
                case COOLDOWN -> MembershipCommands.say(src, MembershipMessages.text("home.cooldown", "tiempo", MembershipMessages.durationShort(r.arg())));
                case PENDING -> MembershipCommands.say(src, MembershipMessages.text("home.err.pending"));
                case REFUSED -> { if (!r.key().isEmpty()) MembershipCommands.say(src, MembershipMessages.text(r.key())); }
                case INSTANT -> { }
            }
        }, e -> MembershipCommands.say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, "")));
        return 1;
    }

    /**
     * Everything that can have changed since the player typed the command, checked again right before the teleport (server thread).
     * @return a catalogue key explaining the refusal, or null
     */
    static String recheck(Supplier<ServiceRegistry> sv, UUID player, long clanId, ClanHome h) {
        ClanSettings st = settings(sv);
        if (!HomeRules.enabled(st)) return "home.disabled";
        PlayerClanView mine = snap(sv).players().get(player);
        if (mine == null || mine.clanId() != clanId) return "home.err.not_member";
        MinecraftServer server = MainThread.server();
        if (server == null) return "home.err.offline";
        ServerPlayerEntity p = server.getPlayerManager().getPlayer(player);
        if (p == null) return "home.err.offline";
        if (blocked(sv, st, h.dimension())) return "home.err.dim_blocked";
        if (blocked(sv, st, p.getServerWorld().getRegistryKey().getValue().toString())) return "home.err.source_blocked";
        if (ServerHomePort.inCobblemonBattle(player)) return "home.err.battle";
        return claimProblem(sv, server, clanId, h);
    }

    /** The Flan side: claim still there, same owner, base point still inside it, owner still entitled. Null = fine (or Flan not here). */
    private static String claimProblem(Supplier<ServiceRegistry> sv, MinecraftServer server, long clanId, ClanHome h) {
        ClaimLocator loc = svc(sv, ClaimLocator.class);
        if (loc == null) return null;
        ClaimLocator.Found f = loc.find(server, h.dimension(), h.claimId(), h.x(), h.y(), h.z());
        if (!f.known()) return null;
        if (!f.exists() || !f.contains()) return "home.err.claim_gone";
        PlayerClanView ownerView = snap(sv).players().get(h.owner());
        ClanRole role = ownerView != null && ownerView.clanId() == clanId ? ownerView.role() : null;
        SharedClaimService shared = svc(sv, SharedClaimService.class);
        boolean sharedWithClan = shared != null && shared.index().get(h.claimId()) != null && shared.index().get(h.claimId()).clanId() == clanId;
        return HomeRules.claimValid(true, f.owner(), h.owner(), role, sharedWithClan) ? null : "home.err.claim_changed";
    }

    // ------------------------------------------------------------------------------------------------ fijar / borrar / ver / cancelar

    private static int set(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, NodeMode mode) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ServerPlayerEntity p = src.getPlayerOrThrow();
        HomeService hs = svc(sv, HomeService.class);
        if (hs == null) return fail(src, ErrorCode.MAINTENANCE);
        if (denyNode(sv, src, mode)) return 0;
        ClanSettings st = settings(sv);
        if (!HomeRules.enabled(st)) return failKey(src, "home.disabled");
        PlayerClanView mine = snap(sv).players().get(a.uuid());
        if (mine == null) return fail(src, ErrorCode.NOT_IN_CLAN);
        if (!HomeRules.canSet(st, mine.role())) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NO_PERMISSION, "home_role"));
            return 0;
        }
        ClaimLocator loc = svc(sv, ClaimLocator.class);
        if (loc == null) return failKey(src, "claim.no_flan");
        String dim = p.getServerWorld().getRegistryKey().getValue().toString();
        if (blocked(sv, st, dim)) return failKey(src, "home.err.source_blocked");
        ClaimLocator.Located l = loc.locate(p);
        if (l.kind() == ClaimLocator.Kind.NONE) return failKey(src, "home.err.not_inside");
        if (l.kind() == ClaimLocator.Kind.ADMIN) return failKey(src, "claim.admin");
        SharedClaimService shared = svc(sv, SharedClaimService.class);
        boolean sharedWithClan = shared != null && shared.index().get(l.claimId()) != null && shared.index().get(l.claimId()).clanId() == mine.clanId();
        if (!a.uuid().equals(l.owner()) && !sharedWithClan) return failKey(src, "home.err.claim_not_yours");
        ClanHome h = new ClanHome(nodeId(sv), l.dimension(), p.getBlockX(), p.getBlockY(), p.getBlockZ(),
                Math.round(p.getYaw()), Math.round(p.getPitch()), l.claimId(), l.owner());
        if (!h.fits()) return failKey(src, "home.err.too_long");
        MembershipCommands.reply(src, hs.set(a, h, st), r -> MembershipCommands.say(src, MembershipMessages.text("home.set_ok",
                "servidor", serverName(r.server()), "dim", dimName(r.dimension()), "x", r.x(), "y", r.y(), "z", r.z())));
        return 1;
    }

    private static int clear(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, NodeMode mode) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        HomeService hs = svc(sv, HomeService.class);
        if (hs == null) return fail(src, ErrorCode.MAINTENANCE);
        if (denyNode(sv, src, mode)) return 0;
        MembershipCommands.reply(src, hs.clear(a, settings(sv)), r -> MembershipCommands.say(src, MembershipMessages.text("home.cleared")));
        return 1;
    }

    private static int info(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        HomeService hs = svc(sv, HomeService.class);
        if (hs == null) return fail(src, ErrorCode.MAINTENANCE);
        PlayerClanView mine = snap(sv).players().get(a.uuid());
        if (mine == null) return fail(src, ErrorCode.NOT_IN_CLAN);
        MainThread.apply(hs.find(mine.clanId()), opt -> {
            if (opt.isEmpty()) { MembershipCommands.say(src, MembershipMessages.text("home.none")); return; }
            ClanHome h = opt.get();
            MembershipCommands.say(src, MembershipMessages.text("home.info", "servidor", serverName(h.server()), "dim", dimName(h.dimension()),
                    "x", h.x(), "y", h.y(), "z", h.z()));
        }, e -> MembershipCommands.say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, "")));
        return 1;
    }

    private static int cancel(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        UUID id = src.getPlayerOrThrow().getUuid();
        HomeTeleports tp = svc(sv, HomeTeleports.class);
        if (tp == null || !tp.cancel(id, "home.cancel.manual")) return failKey(src, "home.err.nothing_pending");
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private static boolean blocked(Supplier<ServiceRegistry> sv, ClanSettings st, String dimension) {
        GuardBlacklist g = svc(sv, GuardBlacklist.class);
        Set<String> guard = g != null && HomeRules.useGuard(st) ? g.dimensions() : Set.of();
        return HomeRules.blocked(dimension, HomeRules.blockedDimensions(st), guard);
    }

    private static String serverName(String id) { return MembershipMessages.label("server.", id, id); }

    private static String dimName(String id) { return MembershipMessages.label("dimension.", id, id); }

    private static String nodeId(Supplier<ServiceRegistry> sv) {
        Database db = svc(sv, Database.class);
        return db == null ? "" : db.nodeId();
    }

    private static ClanSettings settings(Supplier<ServiceRegistry> sv) {
        SettingsHolder h = svc(sv, SettingsHolder.class);
        return h == null ? ClanSettings.defaults() : h.get();
    }

    private static boolean denyNode(Supplier<ServiceRegistry> sv, ServerCommandSource src, NodeMode mode) {
        if (!mode.allowsWrites) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NODE_READ_ONLY, ""));
            return true;
        }
        SyncService sync = svc(sv, SyncService.class);
        NodeState st = sync == null ? NodeState.BOOTING : sync.state();
        if (st == NodeState.READY) return false;
        MembershipCommands.say(src, MembershipMessages.error(st == NodeState.READ_ONLY ? ErrorCode.NODE_READ_ONLY : ErrorCode.MAINTENANCE, ""));
        return true;
    }

    private static int fail(ServerCommandSource src, ErrorCode code) {
        MembershipCommands.say(src, MembershipMessages.error(code, ""));
        return 0;
    }

    private static int failKey(ServerCommandSource src, String key) {
        MembershipCommands.say(src, MembershipMessages.text(key));
        return 0;
    }

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    private static ClanSnapshot snap(Supplier<ServiceRegistry> sv) {
        SnapshotHolder h = svc(sv, SnapshotHolder.class);
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }
}
