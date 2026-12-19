package com.cobblegames.clans.command;

import com.cobblegames.clans.membership.ClanService;
import com.cobblegames.clans.membership.DisbandService;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.membership.MembershipQueries;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.command.CommandSource;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * Membership part of /clanadmin (design 9.1; permission riskers_clans.admin, every action lands in clan_audit through the service):
 * miembro anadir|mover|quitar, lider, expulsar, restaurar. {@link #literals} returns builders for ClanAdminCommands to attach.
 * Players are resolved from the live player list, a literal UUID, or the cached name of any clan member (one async read). Clans by exact name
 * (quote names with spaces) from the snapshot; a restore uses the numeric clan id because disbanded clans are not in the snapshot.
 */
public final class MembershipAdminCommands {
    private MembershipAdminCommands() {}

    private static final SuggestionProvider<ServerCommandSource> ONLINE_PLAYERS =
            (ctx, b) -> CommandSource.suggestMatching(ctx.getSource().getServer().getPlayerNames(), b);
    private static final SuggestionProvider<ServerCommandSource> ROLES =
            (ctx, b) -> CommandSource.suggestMatching(new String[] {"miembro", "oficial", "lider"}, b);

    private static boolean admin(ServerCommandSource s) { return PermissionNodes.admin(s); }

    public static List<LiteralArgumentBuilder<ServerCommandSource>> literals(Supplier<ServiceRegistry> sv) {
        List<LiteralArgumentBuilder<ServerCommandSource>> out = new ArrayList<>();

        for (String verb : new String[] {"anadir", "mover"}) {
            out.add(CommandManager.literal("miembro").requires(MembershipAdminCommands::admin)
                    .then(CommandManager.literal(verb)
                            .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS)
                                    .then(CommandManager.argument("clan", StringArgumentType.string()).suggests(clanNames(sv))
                                            .executes(c -> move(sv, c, ClanRole.MEMBER))
                                            .then(CommandManager.argument("rol", StringArgumentType.word()).suggests(ROLES)
                                                    .executes(c -> move(sv, c, parseRole(StringArgumentType.getString(c, "rol")))))))));
        }
        out.add(CommandManager.literal("miembro").requires(MembershipAdminCommands::admin)
                .then(CommandManager.literal("quitar")
                        .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> remove(sv, c)))));
        out.add(CommandManager.literal("expulsar").requires(MembershipAdminCommands::admin)
                .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> remove(sv, c))));
        out.add(CommandManager.literal("lider").requires(MembershipAdminCommands::admin)
                .then(CommandManager.argument("clan", StringArgumentType.string()).suggests(clanNames(sv))
                        .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS)
                                .executes(c -> move(sv, c, ClanRole.LEADER)))));
        out.add(CommandManager.literal("restaurar").requires(MembershipAdminCommands::admin)
                .then(CommandManager.argument("id", LongArgumentType.longArg(1L)).executes(c -> restore(sv, c))));
        return out;
    }

    private static ClanRole parseRole(String s) {
        return switch (s.toLowerCase(java.util.Locale.ROOT)) {
            case "lider", "leader" -> ClanRole.LEADER;
            case "oficial", "officer" -> ClanRole.OFFICER;
            default -> ClanRole.MEMBER;
        };
    }

    private static SuggestionProvider<ServerCommandSource> clanNames(Supplier<ServiceRegistry> sv) {
        return (ctx, b) -> {
            List<String> names = new ArrayList<>();
            ClanSnapshot s = snapshot(sv);
            for (ClanView v : s.clans().values()) names.add(v.name().indexOf(' ') >= 0 ? "\"" + v.name() + "\"" : v.name());
            return CommandSource.suggestMatching(names, b);
        };
    }

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    private static ClanSnapshot snapshot(Supplier<ServiceRegistry> sv) {
        SnapshotHolder h = svc(sv, SnapshotHolder.class);
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }

    private static Optional<ClanView> clanByName(Supplier<ServiceRegistry> sv, String raw) {
        String n = MembershipCommands.unquote(raw).trim();
        for (ClanView v : snapshot(sv).clans().values()) if (v.name().equalsIgnoreCase(n)) return Optional.of(v);
        return Optional.empty();
    }

    /** Live player, literal UUID, or cached name of any clan member. Completes on the DB thread for the last case; callers hop to the server thread. */
    private static CompletableFuture<Optional<UUID>> resolve(Supplier<ServiceRegistry> sv, ServerCommandSource src, String name) {
        ServerPlayerEntity online = src.getServer().getPlayerManager().getPlayer(name);
        if (online != null) return CompletableFuture.completedFuture(Optional.of(online.getUuid()));
        try {
            return CompletableFuture.completedFuture(Optional.of(UUID.fromString(name)));
        } catch (IllegalArgumentException notUuid) {
            // fall through to the roster lookup
        }
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (q == null) return CompletableFuture.completedFuture(Optional.empty());
        return q.findMemberByName(name).thenApply(m -> m.map(MemberRow::uuid));
    }

    private static int move(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, ClanRole role) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.adminActor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
            return 0;
        }
        Optional<ClanView> clan = clanByName(sv, StringArgumentType.getString(c, "clan"));
        if (clan.isEmpty()) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "clan"));
            return 0;
        }
        String name = StringArgumentType.getString(c, "jugador");
        ClanView cv = clan.get();
        MainThread.apply(resolve(sv, src, name), uuid -> {
            if (uuid.isEmpty()) {
                MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "player"));
                return;
            }
            MembershipCommands.reply(src, svc.adminForceMove(a, uuid.get(), cv.id(), role), v -> MembershipCommands.say(src,
                    role == ClanRole.LEADER
                            ? MembershipMessages.text("ok.forced_leader", "jugador", name, "clan", cv.name())
                            : MembershipMessages.text("ok.forced_move", "jugador", name, "clan", cv.name(), "rol", MembershipMessages.role(role))));
        }, e -> MembershipCommands.say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int remove(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.adminActor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
            return 0;
        }
        String name = StringArgumentType.getString(c, "jugador");
        MainThread.apply(resolve(sv, src, name), uuid -> {
            if (uuid.isEmpty()) {
                MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "player"));
                return;
            }
            MembershipCommands.reply(src, svc.adminForceMove(a, uuid.get(), 0L, ClanRole.MEMBER),
                    v -> MembershipCommands.say(src, MembershipMessages.text("ok.forced_remove", "jugador", name)));
        }, e -> MembershipCommands.say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int restore(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.adminActor(src);
        DisbandService ds = svc(sv, DisbandService.class);
        if (ds == null) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
            return 0;
        }
        long id = LongArgumentType.getLong(c, "id");
        MembershipCommands.reply(src, ds.restore(a, id), v -> MembershipCommands.say(src, MembershipMessages.text("ok.restored")));
        return 1;
    }
}
