package com.cobblegames.clans.command;

import com.cobblegames.clans.membership.ClanDirectory;
import com.cobblegames.clans.membership.ClanService;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.membership.MembershipQueries;
import com.cobblegames.clans.membership.MembershipRules;
import com.cobblegames.clans.model.Ack;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MemberRow;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.mojang.brigadier.arguments.IntegerArgumentType;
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
import net.minecraft.text.ClickEvent;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The membership subcommands of /clan (design 8.1): invitar, aceptar, rechazar, solicitar, solicitudes, admitir, denegar, invitaciones,
 * salir, expulsar, ascender (alias promover), degradar, transferir, reclamar, disolver, lema, reclutar, info, miembros, buscar.
 * {@link #literals} returns the builders; ClanCommands attaches them under the /clan root (which carries the riskers_clans.use check).
 *
 * Rules every handler follows: build the Actor on the server thread (cheap), make ONE service call that returns a future, and reply from
 * MainThread.apply. Reads (info, buscar) come from the snapshot with no IO; rosters/invites/requests are one async DB read. Nothing here
 * calls get() or join(). User text (clan names, motto, request messages) is only ever inserted as literal Text.
 * Every Ceremony GUI action maps to one of these as plain command text, e.g. /clan expulsar Pepe, /clan reclutar abierto.
 */
public final class MembershipCommands {
    private MembershipCommands() {}

    private static final String ACT_TRANSFER = "transferir";
    private static final String ACT_DISBAND = "disolver";

    private static final SuggestionProvider<ServerCommandSource> ONLINE_PLAYERS =
            (ctx, b) -> CommandSource.suggestMatching(ctx.getSource().getServer().getPlayerNames(), b);

    /** Fallback when the command module's ConfirmationStore is not registered. Server thread only, 30 s TTL (UX timer, not game state). */
    private static final class LocalConfirmations implements ConfirmationStore {
        private final Map<String, Long> pending = new HashMap<>();
        @Override public void put(UUID player, String action, String argument) {
            long now = System.currentTimeMillis();
            if (pending.size() > 256) pending.values().removeIf(t -> t < now);
            pending.put(player + "|" + action + "|" + argument, now + MembershipRules.liveExtra().confirmSeconds() * 1000L);
        }
        @Override public boolean consume(UUID player, String action, String argument) {
            Long t = pending.remove(player + "|" + action + "|" + argument);
            return t != null && t >= System.currentTimeMillis();
        }
    }

    private static final LocalConfirmations LOCAL = new LocalConfirmations();

    public static List<LiteralArgumentBuilder<ServerCommandSource>> literals(Supplier<ServiceRegistry> sv) {
        List<LiteralArgumentBuilder<ServerCommandSource>> out = new ArrayList<>();

        out.add(CommandManager.literal("invitar")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> invite(sv, c))));
        out.add(CommandManager.literal("aceptar")
                .executes(c -> acceptOnly(sv, c))
                .then(CommandManager.argument("clan", StringArgumentType.greedyString()).suggests(clanNames(sv, false)).executes(c -> accept(sv, c))));
        out.add(CommandManager.literal("rechazar")
                .then(CommandManager.argument("clan", StringArgumentType.greedyString()).suggests(clanNames(sv, false)).executes(c -> decline(sv, c))));
        out.add(CommandManager.literal("solicitar")
                .then(CommandManager.argument("clan", StringArgumentType.string()).suggests(clanNames(sv, true))
                        .executes(c -> requestJoin(sv, c, ""))
                        .then(CommandManager.argument("mensaje", StringArgumentType.greedyString())
                                .executes(c -> requestJoin(sv, c, StringArgumentType.getString(c, "mensaje"))))));
        out.add(CommandManager.literal("invitaciones").executes(c -> invitations(sv, c)));
        out.add(CommandManager.literal("solicitudes").executes(c -> requests(sv, c)));
        out.add(CommandManager.literal("admitir")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).executes(c -> answer(sv, c, true))));
        out.add(CommandManager.literal("denegar")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).executes(c -> answer(sv, c, false))));
        out.add(CommandManager.literal("salir").executes(c -> leave(sv, c)));
        out.add(CommandManager.literal("expulsar")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> kick(sv, c))));
        for (String name : new String[] {"ascender", "promover"}) {
            out.add(CommandManager.literal(name)
                    .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> promote(sv, c, true))));
        }
        out.add(CommandManager.literal("degradar")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS).executes(c -> promote(sv, c, false))));
        out.add(CommandManager.literal("transferir")
                .then(CommandManager.argument("jugador", StringArgumentType.word()).suggests(ONLINE_PLAYERS)
                        .executes(c -> transfer(sv, c, false))
                        .then(CommandManager.literal("confirmar").executes(c -> transfer(sv, c, true)))));
        out.add(CommandManager.literal("reclamar").executes(c -> claim(sv, c)));
        out.add(CommandManager.literal("disolver")
                .executes(c -> disband(sv, c, "ask"))
                .then(CommandManager.literal("confirmar").executes(c -> disband(sv, c, "confirm")))
                .then(CommandManager.literal("cancelar").executes(c -> disband(sv, c, "cancel"))));
        out.add(CommandManager.literal("lema")
                .executes(c -> motto(sv, c, ""))
                .then(CommandManager.argument("texto", StringArgumentType.greedyString()).executes(c -> motto(sv, c, StringArgumentType.getString(c, "texto")))));
        out.add(CommandManager.literal("reclutar")
                .then(CommandManager.literal("abierto").executes(c -> recruiting(sv, c, Recruiting.OPEN)))
                .then(CommandManager.literal("solicitud").executes(c -> recruiting(sv, c, Recruiting.REQUEST)))
                .then(CommandManager.literal("cerrado").executes(c -> recruiting(sv, c, Recruiting.CLOSED))));
        out.add(CommandManager.literal("info")
                .executes(c -> info(sv, c, ""))
                .then(CommandManager.argument("clan", StringArgumentType.greedyString()).suggests(clanNames(sv, false))
                        .executes(c -> info(sv, c, StringArgumentType.getString(c, "clan")))));
        out.add(CommandManager.literal("miembros").executes(c -> members(sv, c)));
        for (String name : new String[] {"buscar", "directorio"}) {
            out.add(CommandManager.literal(name)
                    .executes(c -> directory(sv, c, 1))
                    .then(CommandManager.argument("pagina", IntegerArgumentType.integer(1)).executes(c -> directory(sv, c, IntegerArgumentType.getInteger(c, "pagina")))));
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    private static ClanSnapshot snap(Supplier<ServiceRegistry> sv) {
        SnapshotHolder h = svc(sv, SnapshotHolder.class);
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }

    private static ConfirmationStore confirmations(Supplier<ServiceRegistry> sv) {
        ConfirmationStore s = svc(sv, ConfirmationStore.class);
        return s != null ? s : LOCAL;
    }

    static void say(ServerCommandSource src, Text t) { src.sendFeedback(() -> t, false); }

    private static int unavailable(ServerCommandSource src) {
        say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
        return 0;
    }

    static Actor actor(ServerCommandSource src) throws CommandSyntaxException {
        ServerPlayerEntity p = src.getPlayerOrThrow();
        UUID u = p.getUuid();
        // Premium accounts keep their Mojang (version 4) UUID; cracked ones get an offline (version 3) UUID via LibreLogin.
        boolean online = u.version() == 4;
        return new Actor(u, p.getGameProfile().getName(), online, PermissionNodes.admin(src));
    }

    /** Audit identity of the server console / RCON when it runs a /clanadmin command (never a roster member). */
    public static final UUID CONSOLE_UUID = new UUID(0L, 0L);
    public static final String CONSOLE_NAME = "consola";

    /**
     * Actor of a /clanadmin command: the in-game player as in {@link #actor}, or the console / RCON (a source that is not a player but passes
     * the admin check) as the staff actor {@link #CONSOLE_UUID}. Players keep the normal path, so their permission checks are unchanged.
     */
    static Actor adminActor(ServerCommandSource src) throws CommandSyntaxException {
        if (src.getEntity() instanceof ServerPlayerEntity) return actor(src);
        if (src.getEntity() == null && PermissionNodes.admin(src)) return new Actor(CONSOLE_UUID, CONSOLE_NAME, false, true);
        return actor(src);
    }

    /** Render a failed Result in Spanish. */
    static void sayError(ServerCommandSource src, Result.Err<?> e) { say(src, MembershipMessages.error(e.code(), e.detail())); }

    /** Server-thread completion of a service future. */
    static <T> void reply(ServerCommandSource src, CompletableFuture<Result<T>> f, Consumer<T> onOk) {
        MainThread.apply(f, r -> {
            if (r instanceof Result.Ok<T> ok) onOk.accept(ok.value());
            else if (r instanceof Result.Err<T> err) sayError(src, err);
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
    }

    private static SuggestionProvider<ServerCommandSource> clanNames(Supplier<ServiceRegistry> sv, boolean quoted) {
        return (ctx, b) -> {
            List<String> names = new ArrayList<>();
            for (ClanView v : snap(sv).clans().values()) names.add(quoted && v.name().indexOf(' ') >= 0 ? "\"" + v.name() + "\"" : v.name());
            return CommandSource.suggestMatching(names, b);
        };
    }

    private static Optional<ServerPlayerEntity> onlinePlayer(ServerCommandSource src, String name) {
        return Optional.ofNullable(src.getServer().getPlayerManager().getPlayer(name));
    }

    /** Roster lookup by cached name: one async DB read of the actor's own clan, then the action on the server thread. */
    private interface MemberAction { void run(ServerCommandSource src, Actor a, MemberRow target); }

    private static int withMember(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String arg, MemberAction action) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (q == null) return unavailable(src);
        Optional<PlayerClanView> mine = snap(sv).playerOf(a.uuid());
        if (mine.isEmpty()) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        String name = StringArgumentType.getString(c, arg);
        MainThread.apply(q.members(mine.get().clanId()), roster -> {
            for (MemberRow m : roster) {
                if (m.nameCache().equalsIgnoreCase(name)) {
                    action.run(src, a, m);
                    return;
                }
            }
            say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "target"));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ writes

    private static int invite(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        // The invitee must be online on THIS node (names are only resolvable from the live player list; no disk or DB lookup on the server thread).
        Optional<ServerPlayerEntity> target = onlinePlayer(src, StringArgumentType.getString(c, "jugador"));
        if (target.isEmpty()) {
            say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "player"));
            return 0;
        }
        UUID tu = target.get().getUuid();
        String tn = target.get().getGameProfile().getName();
        reply(src, svc.invite(a, tu, tn), v -> say(src, MembershipMessages.text("ok.invite_sent", "jugador", tn)));
        return 1;
    }

    private static int accept(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        String name = unquote(StringArgumentType.getString(c, "clan"));
        reply(src, svc.acceptInvite(a, name), view -> say(src, MembershipMessages.text("ok.joined", "clan", view.name())));
        return 1;
    }

    /**
     * Bare /clan aceptar (0.1.8): new players type it without the clan name. Exactly one live invitation = accept it; several = list them
     * (click to fill the command); none = say so. One read on the DB thread, then the normal accept.
     */
    private static int acceptOnly(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (svc == null || q == null) return unavailable(src);
        MainThread.apply(q.invitesOf(a.uuid()), list -> {
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("invites.empty"));
            } else if (list.size() == 1) {
                reply(src, svc.acceptInvite(a, list.get(0).clanName()), view -> say(src, MembershipMessages.text("ok.joined", "clan", view.name())));
            } else {
                say(src, MembershipMessages.text("invites.pick"));
                for (MembershipQueries.InviteInfo i : list) {
                    MutableText line = (MutableText) MembershipMessages.text("invites.line", "clan", i.clanName(), "tiempo", MembershipRules.formatDuration(i.secondsLeft()));
                    say(src, line.styled(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, MembershipMessages.line("click.accept", "clan", i.clanName())))));
                }
            }
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int decline(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        String name = unquote(StringArgumentType.getString(c, "clan"));
        reply(src, svc.declineInvite(a, name), v -> say(src, MembershipMessages.text("ok.invite_declined", "clan", name)));
        return 1;
    }

    private static int requestJoin(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String message) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        String name = StringArgumentType.getString(c, "clan");
        reply(src, svc.requestJoin(a, name, message), v -> {
            // an OPEN clan admits at once, a REQUEST clan queues the request
            boolean joined = snap(sv).playerOf(a.uuid()).isPresent();
            say(src, joined ? MembershipMessages.text("ok.joined", "clan", name) : MembershipMessages.text("ok.request_sent", "clan", name));
        });
        return 1;
    }

    private static int answer(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, boolean accept) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (svc == null || q == null) return unavailable(src);
        String name = StringArgumentType.getString(c, "jugador");
        MainThread.apply(q.requestsOf(a.uuid()), r -> {
            if (r instanceof Result.Err<List<MembershipQueries.RequestInfo>> err) {
                sayError(src, err);
                return;
            }
            List<MembershipQueries.RequestInfo> list = ((Result.Ok<List<MembershipQueries.RequestInfo>>) r).value();
            for (MembershipQueries.RequestInfo ri : list) {
                if (ri.name().equalsIgnoreCase(name)) {
                    reply(src, svc.answerRequest(a, ri.uuid(), accept),
                            v -> say(src, MembershipMessages.text(accept ? "ok.request_accepted" : "ok.request_denied", "jugador", ri.name())));
                    return;
                }
            }
            say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "request"));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int leave(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        reply(src, svc.leave(a), v -> say(src, MembershipMessages.text("ok.left", "tiempo", MembershipRules.formatDuration(MembershipRules.live().leaveCooldownS()))));
        return 1;
    }

    private static int kick(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(c.getSource());
        return withMember(sv, c, "jugador", (src, a, m) ->
                reply(src, svc.kick(a, m.uuid()), v -> say(src, MembershipMessages.text("ok.kicked", "jugador", m.nameCache()))));
    }

    private static int promote(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, boolean up) throws CommandSyntaxException {
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(c.getSource());
        return withMember(sv, c, "jugador", (src, a, m) ->
                reply(src, up ? svc.promote(a, m.uuid()) : svc.demote(a, m.uuid()),
                        v -> say(src, MembershipMessages.text(up ? "ok.promoted" : "ok.demoted", "jugador", m.nameCache()))));
    }

    private static int transfer(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, boolean confirmed) throws CommandSyntaxException {
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(c.getSource());
        ConfirmationStore store = confirmations(sv);
        return withMember(sv, c, "jugador", (src, a, m) -> {
            String key = m.uuid().toString();
            if (confirmed && !store.consume(a.uuid(), ACT_TRANSFER, key)) {
                say(src, MembershipMessages.text("usage.confirm_expired"));
                return;
            }
            MainThread.apply(svc.transferLeadership(a, m.uuid(), confirmed), r -> {
                if (r instanceof Result.Ok) {
                    say(src, MembershipMessages.text("ok.transferred", "jugador", m.nameCache()));
                } else if (r instanceof Result.Err<Ack> err) {
                    if (err.code() == ErrorCode.NEEDS_CONFIRMATION) {
                        store.put(a.uuid(), ACT_TRANSFER, key);
                        say(src, MembershipMessages.text("confirm.transfer", "jugador", m.nameCache()));
                    } else {
                        sayError(src, err);
                    }
                }
            }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        });
    }

    private static int claim(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        reply(src, svc.claimLeadership(a), v -> say(src, MembershipMessages.text("ok.claimed")));
        return 1;
    }

    /** /clan disolver (asks), /clan disolver confirmar (leader schedules, officer gives the second confirmation), /clan disolver cancelar. */
    private static int disband(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String mode) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        ConfirmationStore store = confirmations(sv);
        switch (mode) {
            case "cancel" -> reply(src, svc.cancelDisband(a), v -> say(src, MembershipMessages.text("ok.disband_cancelled")));
            case "confirm" -> {
                Optional<PlayerClanView> mine = snap(sv).playerOf(a.uuid());
                if (mine.isPresent() && mine.get().role() == ClanRole.OFFICER) {
                    reply(src, svc.confirmDisband(a), v -> say(src, MembershipMessages.text("ok.disband_confirmed")));
                } else if (!store.consume(a.uuid(), ACT_DISBAND, "")) {
                    say(src, MembershipMessages.text("usage.confirm_expired"));
                } else {
                    reply(src, svc.requestDisband(a, true), v -> say(src, MembershipMessages.text("ok.disband_scheduled")));
                }
            }
            default -> MainThread.apply(svc.requestDisband(a, false), r -> {
                if (r instanceof Result.Err<Ack> err) {
                    if (err.code() == ErrorCode.NEEDS_CONFIRMATION) {
                        store.put(a.uuid(), ACT_DISBAND, "");
                        long bank = parseLong(MembershipRules.detailArg(err.detail()));
                        Optional<ClanView> view = snap(sv).clanOf(a.uuid());
                        String clanName = view.map(ClanView::name).orElse("");
                        int memberCount = view.map(ClanView::memberCount).orElse(2);   // unknown = keep the warning
                        say(src, MembershipMessages.text("confirm.disband", "clan", clanName, "banco", bank));
                        SettingsHolder st = svc(sv, SettingsHolder.class);
                        long threshold = st == null ? 0L : st.get().num(SettingKeys.DISSOLVE_BANK_THRESHOLD);
                        if (MembershipRules.needsSecondOfficer(bank, threshold, memberCount)) say(src, MembershipMessages.text("confirm.disband_second", "umbral", threshold));
                    } else {
                        sayError(src, err);
                    }
                } else {
                    say(src, MembershipMessages.text("ok.disband_scheduled"));
                }
            }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        }
        return 1;
    }

    private static int motto(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String text) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        reply(src, svc.setMotto(a, text), v -> say(src, MembershipMessages.text(text.isBlank() ? "ok.motto_cleared" : "ok.motto_set")));
        return 1;
    }

    private static int recruiting(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, Recruiting r) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        ClanService svc = svc(sv, ClanService.class);
        if (svc == null) return unavailable(src);
        reply(src, svc.setRecruiting(a, r), v -> say(src, MembershipMessages.text("ok.recruiting_set", "modo", MembershipMessages.recruiting(r))));
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ reads

    private static int invitations(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (q == null) return unavailable(src);
        MainThread.apply(q.invitesOf(a.uuid()), list -> {
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("invites.empty"));
                return;
            }
            say(src, MembershipMessages.text("invites.title"));
            for (MembershipQueries.InviteInfo i : list) {
                MutableText line = (MutableText) MembershipMessages.text("invites.line", "clan", i.clanName(), "tiempo", MembershipRules.formatDuration(i.secondsLeft()));
                say(src, line.styled(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, MembershipMessages.line("click.accept", "clan", i.clanName())))));
            }
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int requests(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (q == null) return unavailable(src);
        MainThread.apply(q.requestsOf(a.uuid()), r -> {
            if (r instanceof Result.Err<List<MembershipQueries.RequestInfo>> err) {
                sayError(src, err);
                return;
            }
            List<MembershipQueries.RequestInfo> list = ((Result.Ok<List<MembershipQueries.RequestInfo>>) r).value();
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("requests.empty"));
                return;
            }
            say(src, MembershipMessages.text("requests.title"));
            for (MembershipQueries.RequestInfo ri : list) {
                MutableText line = (MutableText) MembershipMessages.text("requests.line", "jugador", ri.name(), "mensaje", ri.message().isEmpty() ? MembershipMessages.word("value.none", "-") : ri.message());
                say(src, line.styled(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, MembershipMessages.line("click.admit", "jugador", ri.name())))));
            }
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int members(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = actor(src);
        MembershipQueries q = svc(sv, MembershipQueries.class);
        if (q == null) return unavailable(src);
        Optional<ClanView> mine = snap(sv).clanOf(a.uuid());
        if (mine.isEmpty()) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        ClanView clan = mine.get();
        MainThread.apply(q.members(clan.id()), roster -> {
            List<MemberRow> sorted = new ArrayList<>(roster);
            sorted.sort((x, y) -> x.role() != y.role() ? x.role().compareTo(y.role()) : x.nameCache().compareToIgnoreCase(y.nameCache()));
            say(src, MembershipMessages.text("members.title", "clan", clan.name(), "usados", sorted.size(), "max", clan.maxSlots()));
            for (MemberRow m : sorted) say(src, MembershipMessages.text("members.line", "rol", MembershipMessages.role(m.role()), "jugador", m.nameCache()));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int info(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String clanName) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        ClanSnapshot s = snap(sv);
        Optional<ClanView> view;
        if (clanName.isBlank()) {
            Actor a = actor(src);
            view = s.clanOf(a.uuid());
            if (view.isEmpty()) {
                say(src, MembershipMessages.text("info.none"));
                return 0;
            }
        } else {
            String n = unquote(clanName).trim();
            ClanView found = null;
            for (ClanView v : s.clans().values()) if (v.name().equalsIgnoreCase(n)) found = v;
            if (found == null) {
                say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "clan"));
                return 0;
            }
            view = Optional.of(found);
        }
        sendInfo(src, view.get());
        return 1;
    }

    static void sendInfo(ServerCommandSource src, ClanView v) {
        say(src, MembershipMessages.text("info.title", "clan", v.name(), "tag", v.tag().plain()));
        say(src, MembershipMessages.text("info.leader", "valor", v.leaderName().isEmpty() ? MembershipMessages.word("value.none", "-") : v.leaderName()));
        say(src, MembershipMessages.text("info.level", "nivel", v.level(), "usados", v.memberCount(), "max", v.maxSlots(), "xp", v.xp()));
        say(src, MembershipMessages.text("info.state", "valor", MembershipMessages.state(v.state()), "reclutamiento", MembershipMessages.recruiting(v.recruiting())));
        say(src, MembershipMessages.text("info.bank", "valor", v.bankTotal()));
        if (!v.motto().isEmpty()) say(src, MembershipMessages.text("info.motto", "valor", v.motto()));
        if (v.rankPos() > 0) say(src, MembershipMessages.text("info.rank", "valor", v.rankPos(), "division", v.division() == null ? "" : MembershipMessages.division(v.division())));
    }

    private static int directory(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, int page) {
        ServerCommandSource src = c.getSource();
        List<ClanView> all = ClanDirectory.recruiting(snap(sv).clans().values());
        if (all.isEmpty()) {
            say(src, MembershipMessages.text("dir.empty"));
            return 1;
        }
        int p = ClanDirectory.clampPage(all.size(), page);
        say(src, MembershipMessages.text("dir.title", "pagina", p, "paginas", ClanDirectory.pages(all.size())));
        for (ClanView v : ClanDirectory.page(all, p)) {
            MutableText line = (MutableText) MembershipMessages.text("dir.line", "clan", v.name(), "tag", v.tag().plain(), "nivel", v.level(),
                    "usados", v.memberCount(), "max", v.maxSlots(), "modo", MembershipMessages.recruiting(v.recruiting()));
            say(src, line.styled(s -> s.withClickEvent(new ClickEvent(ClickEvent.Action.SUGGEST_COMMAND, MembershipMessages.line("click.request", "clan", v.name())))));
        }
        say(src, MembershipMessages.text("dir.hint"));
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ small helpers

    static String unquote(String s) {
        String t = s == null ? "" : s.trim();
        if (t.length() >= 2 && t.startsWith("\"") && t.endsWith("\"")) return t.substring(1, t.length() - 1);
        return t;
    }

    private static long parseLong(String s) {
        try { return Long.parseLong(s); } catch (NumberFormatException e) { return 0L; }
    }
}
