package com.cobblegames.clans.command;

import com.cobblegames.clans.admin.AdminService;
import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.mission.MissionEventSink;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanRow;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.db.Database;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagService;
import com.cobblegames.clans.week.WeeklyService;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.BoolArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * /clanadmin per design 9.1 (permission riskers_clans.admin, OP 2 fallback). Membership literals come from {@link MembershipAdminCommands}.
 * Every handler makes one service call returning a future and replies from MainThread.apply; nothing blocks the server thread.
 * Mutations are audited by the service layer.
 */
public final class ClanAdminCommands {
    private ClanAdminCommands() {}

    private static boolean admin(ServerCommandSource s) { return PermissionNodes.admin(s); }

    static boolean isAdmin(ServerCommandSource s) { return admin(s); }

    public static void register(CommandDispatcher<ServerCommandSource> d, Supplier<ServiceRegistry> sv) {
        LiteralArgumentBuilder<ServerCommandSource> r = CommandManager.literal("clanadmin").requires(ClanAdminCommands::admin);
        for (LiteralArgumentBuilder<ServerCommandSource> l : MembershipAdminCommands.literals(sv)) r.then(l);

        r.then(CommandManager.literal("estado")
                .then(CommandManager.argument("id", LongArgumentType.longArg(1))
                        .then(CommandManager.literal("activo").executes(c -> setState(sv, c, ClanState.ACTIVE)))
                        .then(CommandManager.literal("gracia").executes(c -> setState(sv, c, ClanState.GRACE)))
                        .then(CommandManager.literal("congelado").executes(c -> setState(sv, c, ClanState.FROZEN)))));
        r.then(CommandManager.literal("ajuste")
                .then(CommandManager.argument("id", LongArgumentType.longArg(1))
                        .then(CommandManager.argument("deposito", LongArgumentType.longArg())
                                .then(CommandManager.argument("premios", LongArgumentType.longArg())
                                        .then(CommandManager.argument("razon", StringArgumentType.greedyString()).executes(c -> adjust(sv, c)))))));
        r.then(CommandManager.literal("config")
                .executes(c -> configList(c))
                .then(CommandManager.literal("reset")
                        .then(CommandManager.argument("clave", StringArgumentType.word()).executes(c -> configReset(sv, c))))
                .then(CommandManager.argument("clave", StringArgumentType.word())
                        .executes(c -> configShow(c))
                        .then(CommandManager.argument("valor", StringArgumentType.greedyString()).executes(c -> setting(sv, c)))));
        r.then(CommandManager.literal("emergencia")
                .then(CommandManager.argument("activo", BoolArgumentType.bool()).executes(c -> killSwitch(sv, c))));
        r.then(CommandManager.literal("nodos").executes(c -> nodes(sv, c)));
        r.then(ChatCommands.spyLiteral(sv));
        r.then(CommandManager.literal("pendientes").executes(c -> pending(sv, c)));
        r.then(CommandManager.literal("recargar").executes(c -> reload(sv, c))
                .then(CommandManager.literal("todos").executes(c -> reloadAll(sv, c))));
        r.then(CommandManager.literal("composer").then(CommandManager.literal("limpiar").executes(c -> composerScrub(sv, c))));
        r.then(CommandManager.literal("catalogo").then(CommandManager.literal("diff").executes(c -> catalogDiff(sv, c))));
        r.then(CommandManager.literal("mensajes")
                .then(CommandManager.literal("faltantes").executes(c -> messageLines(sv, c, null)))
                .then(CommandManager.argument("clave", StringArgumentType.word()).executes(c -> messageLines(sv, c, StringArgumentType.getString(c, "clave")))));
        r.then(CommandManager.literal("menus").then(CommandManager.literal("render").executes(c -> menusRender(sv, c))));
        r.then(CommandManager.literal("menu").then(CommandManager.literal("probar")
                .then(CommandManager.argument("id", StringArgumentType.word()).executes(c -> menuTest(c, false))
                        .then(CommandManager.argument("jugador", StringArgumentType.word()).executes(c -> menuTest(c, true))))));
        r.then(CommandManager.literal("migrar-uuid")
                .then(CommandManager.argument("viejo", StringArgumentType.word())
                        .then(CommandManager.argument("nuevo", StringArgumentType.word()).executes(c -> migrate(sv, c)))));
        r.then(CommandManager.literal("semana")
                .then(CommandManager.literal("estado").executes(c -> weekStatus(sv, c)))
                .then(CommandManager.literal("pasada").then(CommandManager.argument("buscar", StringArgumentType.word()).executes(c -> lastWeek(sv, c))))
                .then(CommandManager.literal("simular").then(CommandManager.argument("semana", IntegerArgumentType.integer(1)).executes(c -> week(sv, c, "simular"))))
                .then(CommandManager.literal("cerrar").then(CommandManager.argument("semana", IntegerArgumentType.integer(1)).executes(c -> week(sv, c, "cerrar"))))
                .then(CommandManager.literal("reabrir").then(CommandManager.argument("semana", IntegerArgumentType.integer(1)).executes(c -> week(sv, c, "reabrir")))));
        r.then(CommandManager.literal("xplive")
                .then(CommandManager.literal("estado").executes(c -> xpLive(sv, c, "estado", 0, 0L, false)))
                .then(CommandManager.literal("sweep").executes(c -> xpLive(sv, c, "sweep", 0, 0L, false)))
                .then(CommandManager.literal("verificar").then(CommandManager.argument("semana", IntegerArgumentType.integer(1))
                        .executes(c -> xpLive(sv, c, "verificar", IntegerArgumentType.getInteger(c, "semana"), 0L, false))))
                .then(CommandManager.literal("corregir").then(CommandManager.argument("semana", IntegerArgumentType.integer(1))
                        .executes(c -> xpLive(sv, c, "corregir", IntegerArgumentType.getInteger(c, "semana"), 0L, false))
                        .then(CommandManager.literal("confirmar").executes(c -> xpLive(sv, c, "corregir", IntegerArgumentType.getInteger(c, "semana"), 0L, true)))))
                .then(CommandManager.literal("revertir").then(CommandManager.argument("semana", IntegerArgumentType.integer(1))
                        .executes(c -> xpLive(sv, c, "revertir", IntegerArgumentType.getInteger(c, "semana"), 0L, false))
                        .then(CommandManager.literal("confirmar").executes(c -> xpLive(sv, c, "revertir", IntegerArgumentType.getInteger(c, "semana"), 0L, true)))
                        .then(CommandManager.argument("clan", LongArgumentType.longArg(1))
                                .executes(c -> xpLive(sv, c, "revertir", IntegerArgumentType.getInteger(c, "semana"), LongArgumentType.getLong(c, "clan"), false))
                                .then(CommandManager.literal("confirmar").executes(c -> xpLive(sv, c, "revertir", IntegerArgumentType.getInteger(c, "semana"),
                                        LongArgumentType.getLong(c, "clan"), true)))))));
        r.then(CommandManager.literal("premio")
                .then(CommandManager.literal("reenviar").then(CommandManager.argument("id", LongArgumentType.longArg(1)).executes(c -> resend(sv, c)))));
        r.then(CommandManager.literal("tag")
                .then(CommandManager.literal("forzar").then(CommandManager.argument("id", LongArgumentType.longArg(1))
                        .then(CommandManager.argument("tag", StringArgumentType.word()).executes(c -> forceTag(sv, c)))))
                .then(CommandManager.literal("rerender").executes(c -> tagRerender(sv, c)))
                .then(CommandManager.literal("revision").executes(c -> tagQueue(sv, c)))
                .then(CommandManager.literal("aprobar").then(CommandManager.argument("id", LongArgumentType.longArg(1)).executes(c -> tagDecision(sv, c, true))))
                .then(CommandManager.literal("rechazar").then(CommandManager.argument("id", LongArgumentType.longArg(1)).executes(c -> tagDecision(sv, c, false)))));
        r.then(CommandManager.literal("contribuir")
                .then(CommandManager.argument("jugador", StringArgumentType.word())
                        .then(CommandManager.argument("tipo", StringArgumentType.word())
                                .then(CommandManager.argument("puntos", LongArgumentType.longArg(1)).executes(c -> contribute(sv, c))))));
        d.register(r);
    }

    // ------------------------------------------------------------------------------------------------ handlers

    private static int setState(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, ClanState st) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        long id = LongArgumentType.getLong(c, "id");
        MembershipCommands.reply(src, svc.setState(MembershipCommands.adminActor(src), id, st, "comando"),
                v -> say(src, MembershipMessages.text("admin.state_set", "clan", id, "estado", MembershipMessages.state(st))));
        return 1;
    }

    private static int adjust(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        BankService svc = svc(sv, BankService.class);
        if (readOnlyNode(sv, src)) return 0;
        if (svc == null) return unavailable(src);
        long id = LongArgumentType.getLong(c, "id");
        MembershipCommands.reply(src, svc.adminAdjust(MembershipCommands.adminActor(src), id, LongArgumentType.getLong(c, "deposito"),
                        LongArgumentType.getLong(c, "premios"), StringArgumentType.getString(c, "razon")),
                v -> say(src, MembershipMessages.text("admin.adjusted", "clan", id)));
        return 1;
    }

    private static int setting(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        String key = StringArgumentType.getString(c, "clave");
        String value = StringArgumentType.getString(c, "valor");
        String bad = com.cobblegames.clans.config.SettingSpecs.validate(key, value, liveSettings());
        if (bad != null) { say(src, MembershipMessages.text("admin.setting_invalid", "motivo", bad)); return 0; }
        MembershipCommands.reply(src, svc.setSetting(MembershipCommands.adminActor(src), key, value),
                v -> say(src, MembershipMessages.text("admin.setting_set", "clave", key, "valor", value)));
        return 1;
    }

    private static com.cobblegames.clans.config.ClanSettings liveSettings() {
        var rt = com.cobblegames.clans.ClansMod.runtime();
        return rt == null ? com.cobblegames.clans.config.ClanSettings.defaults() : rt.settings().get();
    }

    /** In-memory read of the current snapshot: no IO. */
    private static int configList(CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        say(src, MembershipMessages.text("admin.config_header"));
        for (String line : com.cobblegames.clans.config.SettingSpecs.describe(liveSettings())) say(src, MembershipMessages.text("admin.config_line", "linea", line));
        say(src, MembershipMessages.text("admin.config_footer"));
        return 1;
    }

    private static int configShow(CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        String key = StringArgumentType.getString(c, "clave");
        var spec = com.cobblegames.clans.config.SettingSpecs.find(key);
        if (spec.isEmpty()) {
            String cur = liveSettings().raw().get(key);
            if (cur == null) { say(src, MembershipMessages.text("admin.setting_invalid", "motivo", "Clave desconocida: " + key)); return 0; }
            say(src, MembershipMessages.text("admin.config_line", "linea", key + " = " + cur + " (sin especificacion)"));
            return 1;
        }
        var s = spec.get();
        say(src, MembershipMessages.text("admin.config_line", "linea", s.key() + " = " + liveSettings().raw().getOrDefault(key, s.def())));
        say(src, MembershipMessages.text("admin.config_line", "linea", "defecto " + s.def() + " | rango " + s.rangeText() + " | " + s.desc()));
        return 1;
    }

    private static int configReset(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        String key = StringArgumentType.getString(c, "clave");
        var spec = com.cobblegames.clans.config.SettingSpecs.find(key);
        if (spec.isEmpty()) { say(src, MembershipMessages.text("admin.setting_invalid", "motivo", "Clave desconocida: " + key)); return 0; }
        String def = spec.get().def();
        MembershipCommands.reply(src, svc.setSetting(MembershipCommands.adminActor(src), key, def),
                v -> say(src, MembershipMessages.text("admin.setting_set", "clave", key, "valor", def)));
        return 1;
    }

    private static int killSwitch(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        boolean on = BoolArgumentType.getBool(c, "activo");
        MembershipCommands.reply(src, svc.killSwitch(MembershipCommands.adminActor(src), on),
                v -> say(src, MembershipMessages.text(on ? "admin.killswitch_on" : "admin.killswitch_off")));
        return 1;
    }

    private static int nodes(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.nodes(), list -> {
            say(src, MembershipMessages.text("admin.nodes_header"));
            long now = System.currentTimeMillis() / 1000L;
            var cm = com.cobblegames.clans.ClansMod.config();
            String me = cm == null || cm.current() == null ? "" : cm.current().nodeId;
            String mine = list.stream().filter(x -> x.node().equals(me)).map(x -> x.configHash()).findFirst().orElse("");
            list.forEach(n -> say(src, MembershipMessages.text("admin.node_line", "nodo", n.node(), "version", n.version(),
                    "esquema", n.schemaVersion(), "hace", com.cobblegames.clans.membership.MembershipRules.formatDuration(Math.max(0, now - n.lastSeen())),
                    "config", mine.isEmpty() || n.configHash().isEmpty() ? MembershipMessages.plain("admin.node_config_none") : n.configHash().equals(mine) ? MembershipMessages.plain("admin.node_config_same") : MembershipMessages.plain("admin.node_config_diff"))));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int pending(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.pendingLedger(20), list -> {
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("admin.pending_none"));
                return;
            }
            say(src, MembershipMessages.text("admin.pending_header"));
            list.forEach(e -> say(src, MembershipMessages.text("admin.pending_line", "id", e.id(), "tipo", e.kind().name(), "monto", e.amount(),
                    "clan", e.clanId(), "jugador", e.uuid(), "estado", e.state().name())));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int reload(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.reloadConfig(), lines -> {
            if (!com.cobblegames.clans.config.ConfigManager.hasErrors(lines)) say(src, MembershipMessages.text("admin.reloaded"));
            lines.forEach(l -> say(src, MembershipMessages.text("admin.reload_line", "linea", l)));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** C12: /clanadmin recargar todos: cluster token (every node reloads at its next heartbeat) + this node right now. */
    private static int reloadAll(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        var cfg = com.cobblegames.clans.ClansMod.config() == null ? null : com.cobblegames.clans.ClansMod.config().current();
        int hb = cfg == null ? 30 : cfg.sync.heartbeatSeconds;
        MembershipCommands.reply(src, svc.reloadAll(MembershipCommands.adminActor(src)), ok -> {
            say(src, MembershipMessages.text("admin.reload_all_sent", "segundos", hb));
            MainThread.apply(svc.reloadConfig(), lines -> lines.forEach(l -> say(src, MembershipMessages.text("admin.reload_line", "linea", l))),
                    e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        });
        return 1;
    }

    /** Rollback: hand back the Carbon nicknames we composed (ownership record of this node) (async, replies from the main thread). */
    private static int composerScrub(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        var svc = svc(sv, com.cobblegames.clans.compose.NicknameComposerService.class);
        if (svc == null) { say(src, MembershipMessages.text("admin.composer_scrub_none")); return 0; }
        say(src, MembershipMessages.text("admin.composer_scrub_start"));
        MainThread.apply(svc.scrub(), rep -> say(src, scrubMessage(rep)),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    static net.minecraft.text.Text scrubMessage(com.cobblegames.clans.compose.NicknameComposerService.ScrubReport r) {
        return switch (r.status()) {
            case STILL_ENABLED -> MembershipMessages.text("admin.composer_scrub_enabled");
            case NO_CARBON -> MembershipMessages.text("admin.composer_scrub_nocarbon");
            case GYMS_NOT_READY -> MembershipMessages.text("admin.composer_scrub_gymsnotready");
            case BUSY -> MembershipMessages.text("admin.composer_scrub_busy");
            case OK -> MembershipMessages.text(r.timedOut() ? "admin.composer_scrub_partial" : "admin.composer_scrub_done",
                    "total", r.total(), "limpiados", r.cleared(), "lideres", r.leaders(), "ajenos", r.foreign(), "fallos", r.failed());
        };
    }

    private static int catalogDiff(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.catalogDiff(), lines -> lines.forEach(l -> say(src, MembershipMessages.text("admin.reload_line", "linea", l))),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** /clanadmin mensajes [clave|faltantes]: preview of a catalogue key or the missing/drift report (DB executor, memory only). */
    private static int messageLines(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String key) {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(key == null ? svc.messagesMissing() : svc.messagePreview(key),
                lines -> lines.forEach(l -> say(src, MembershipMessages.text("admin.reload_line", "linea", l))),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** /clanadmin menus render: re-renders config/ceremony/guis/clan_*.conf from the jar templates + menus_text_es.json and asks Ceremony to re-register (DB executor). */
    private static int menusRender(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        var renderer = svc(sv, com.cobblegames.clans.menus.MenuConfRenderer.class);
        Database db = svc(sv, Database.class);
        if (renderer == null || db == null) return unavailable(src);
        MainThread.apply(db.executor().submit(() -> renderer.render(true, true).line()),
                line -> say(src, MembershipMessages.text("admin.reload_line", "linea", line)),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** /clanadmin menu probar &lt;id&gt; [jugador]: opens a menu id through menus.json (no IO, same console open). */
    private static int menuTest(CommandContext<ServerCommandSource> c, boolean named) {
        ServerCommandSource src = c.getSource();
        String id = StringArgumentType.getString(c, "id");
        ServerPlayerEntity target = null;
        try {
            target = named ? src.getServer().getPlayerManager().getPlayer(StringArgumentType.getString(c, "jugador")) : src.getPlayer();
        } catch (RuntimeException ignored) { }
        if (target == null) { say(src, MembershipMessages.text("admin.not_online")); return 0; }
        String resolved = com.cobblegames.clans.command.ClanMenus.config().resolveKey(id);
        boolean ok = com.cobblegames.clans.command.ClanMenus.open(target, resolved != null ? resolved : id);
        say(src, MembershipMessages.text(ok ? "admin.menu_opened" : "admin.menu_failed", "menu", resolved != null ? resolved : id));
        return ok ? 1 : 0;
    }

    private static int migrate(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        AdminService svc = svc(sv, AdminService.class);
        if (svc == null) return unavailable(src);
        UUID oldU;
        UUID newU;
        try {
            oldU = UUID.fromString(StringArgumentType.getString(c, "viejo"));
            newU = UUID.fromString(StringArgumentType.getString(c, "nuevo"));
        } catch (IllegalArgumentException e) {
            say(src, MembershipMessages.error(ErrorCode.NOT_FOUND, "player"));
            return 0;
        }
        MembershipCommands.reply(src, svc.migrateUuid(MembershipCommands.adminActor(src), oldU, newU), v -> say(src, MembershipMessages.text("admin.uuid_migrated")));
        return 1;
    }

    /** /clanadmin semana pasada <nombre del clan o del lider>: read-only result of the previous week (DB thread, SELECT). */
    private static int lastWeek(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        com.cobblegames.clans.week.LastWeekService svc = svc(sv, com.cobblegames.clans.week.LastWeekService.class);
        com.cobblegames.clans.sync.SnapshotHolder h = svc(sv, com.cobblegames.clans.sync.SnapshotHolder.class);
        if (svc == null || h == null) return unavailable(src);
        String q = StringArgumentType.getString(c, "buscar");
        com.cobblegames.clans.model.ClanView found = null;
        for (com.cobblegames.clans.model.ClanView v : h.get().clans().values()) {
            if (v.name().equalsIgnoreCase(q) || (v.leaderName() != null && v.leaderName().equalsIgnoreCase(q))) { found = v; break; }
        }
        if (found == null) { say(src, MembershipMessages.text("view.lastweek_noclan")); return 0; }
        MainThread.apply(svc.forClan(found.id(), found.name(), new java.util.UUID(0L, 0L)), v -> ClanCommands.printLastWeek(src, v),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int weekStatus(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        WeeklyService svc = svc(sv, WeeklyService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.status(), st -> printWeek(src, st, "admin.week_status"), e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int week(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String action) {
        ServerCommandSource src = c.getSource();
        WeeklyService svc = svc(sv, WeeklyService.class);
        if (readOnlyNode(sv, src)) return 0;
        if (svc == null) return unavailable(src);
        int weekId = IntegerArgumentType.getInteger(c, "semana");
        switch (action) {
            case "simular" -> MainThread.apply(svc.simulate(weekId), st -> printWeek(src, st, "admin.week_simulated"), e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
            case "cerrar" -> MainThread.apply(svc.forceClose(weekId), st -> printWeek(src, st, "admin.week_closed"), e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
            default -> MembershipCommands.reply(src, svc.reopen(weekId), v -> say(src, MembershipMessages.text("admin.ok")));
        }
        return 1;
    }

    private static void printWeek(ServerCommandSource src, WeeklyService.WeekStatus st, String key) {
        say(src, MembershipMessages.text(key, "semana", st.weekId(), "estado", st.status(),
                "cierra", com.cobblegames.clans.membership.MembershipRules.formatDuration(Math.max(0, st.closeAt() - System.currentTimeMillis() / 1000L))));
        st.jobs().forEach(j -> say(src, MembershipMessages.text("admin.week_job", "paso", j.step(), "estado", j.state(), "nodo", j.ownerNode())));
    }

    private static int resend(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        PrizeService svc = svc(sv, PrizeService.class);
        if (readOnlyNode(sv, src)) return 0;
        if (svc == null) return unavailable(src);
        MembershipCommands.reply(src, svc.adminResend(MembershipCommands.adminActor(src), LongArgumentType.getLong(c, "id")),
                v -> say(src, MembershipMessages.text("admin.prize_resent")));
        return 1;
    }

    private static int forceTag(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        TagService svc = svc(sv, TagService.class);
        if (svc == null) return unavailable(src);
        long id = LongArgumentType.getLong(c, "id");
        TagSpec spec = TagPolicy.normalize(new TagSpec(StringArgumentType.getString(c, "tag").toUpperCase(Locale.ROOT), "", "", "", "", ""));
        MembershipCommands.reply(src, svc.adminSetTag(MembershipCommands.adminActor(src), id, spec), v -> say(src, MembershipMessages.text("admin.tag_forced", "clan", id)));
        return 1;
    }

    /** C4: after editing tag_catalog.json (render block, effect stops) re-renders every clan tag with the active catalogue, off-thread. */
    private static int tagRerender(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        com.cobblegames.clans.tag.TierResolver res = svc(sv, com.cobblegames.clans.tag.TierResolver.class);
        if (res == null) return unavailable(src);
        say(src, MembershipMessages.text("admin.tag_rerender_start"));
        MainThread.apply(res.resolveAll(), (Integer n) -> say(src, MembershipMessages.text("admin.tag_rerender_done", "n", n == null ? 0 : n)),
                e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int tagQueue(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        TagService svc = svc(sv, TagService.class);
        if (svc == null) return unavailable(src);
        MainThread.apply(svc.reviewQueue(), (List<ClanRow> list) -> {
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("admin.tag_queue_none"));
                return;
            }
            say(src, MembershipMessages.text("admin.tag_queue_header"));
            list.forEach(r -> say(src, MembershipMessages.text("admin.tag_queue_line", "id", r.id(), "nombre", r.name(), "tag", r.tagText())));
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int tagDecision(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, boolean approve) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        TagService svc = svc(sv, TagService.class);
        if (svc == null) return unavailable(src);
        MembershipCommands.reply(src, svc.reviewDecision(MembershipCommands.adminActor(src), LongArgumentType.getLong(c, "id"), approve),
                v -> say(src, MembershipMessages.text("admin.tag_decided")));
        return 1;
    }

    /** /clanadmin xplive estado|sweep|verificar|revertir|corregir. Every handler is one service call; reads/writes run on the DB thread. */
    private static int xpLive(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String action, int week, long clan, boolean confirm) {
        ServerCommandSource src = c.getSource();
        com.cobblegames.clans.xp.LiveXpService svc = svc(sv, com.cobblegames.clans.xp.LiveXpService.class);
        if (svc == null) return unavailable(src);
        boolean writes = !action.equals("estado") && !action.equals("verificar");
        if (writes && readOnlyNode(sv, src)) return 0;
        java.util.concurrent.CompletableFuture<List<String>> f = switch (action) {
            case "estado" -> svc.estado();
            case "verificar" -> svc.verificar(week);
            case "corregir" -> svc.corregir(week, confirm);
            case "revertir" -> svc.revertir(week, clan, confirm);
            default -> svc.sweep(true).thenApply(n -> List.of("Barrido completo: " + n + " clan(es) recibieron XP en vivo"));
        };
        MainThread.apply(f, lines -> lines.forEach(l -> say(src, net.minecraft.text.Text.literal(l))), e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int contribute(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        MissionEventSink sink = svc(sv, MissionEventSink.class);
        if (readOnlyNode(sv, src)) return 0;
        if (sink == null) return unavailable(src);
        MissionType type;
        try {
            type = MissionType.valueOf(StringArgumentType.getString(c, "tipo").toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            say(src, MembershipMessages.text("admin.bad_type"));
            return 0;
        }
        String name = StringArgumentType.getString(c, "jugador");
        ServerPlayerEntity p = src.getServer().getPlayerManager().getPlayer(name);
        if (p == null) {
            say(src, MembershipMessages.text("admin.not_online"));
            return 0;
        }
        long pts = LongArgumentType.getLong(c, "puntos");
        long maxPts = com.cobblegames.clans.config.LiveRules.get().adminContributeMax();
        if (pts > maxPts) { say(src, MembershipMessages.text("admin.contribute_max", "max", maxPts)); return 0; }
        // O(1), counter only; the flusher writes it off-thread
        sink.recordExternal(p.getUuid(), type, pts, 0L, "clanadmin");
        say(src, MembershipMessages.text("admin.contributed", "jugador", name));
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private static void say(ServerCommandSource src, net.minecraft.text.Text t) { MembershipCommands.say(src, t); }

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    /**
     * Writes on a DISPLAY / DISPLAY_MENU node (or readOnly): the same NODE_READ_ONLY answer as the player commands and the admin service
     * (0.1.1 said "no disponible" or hit an INSERT grant error). A display node's sync state is READY, so the node mode decides, not the state.
     */
    private static boolean readOnlyNode(Supplier<ServiceRegistry> sv, ServerCommandSource src) {
        var cm = com.cobblegames.clans.ClansMod.config();
        var cfg = cm == null ? null : cm.current();
        com.cobblegames.clans.sync.SyncService sync = svc(sv, com.cobblegames.clans.sync.SyncService.class);
        boolean ro = (cfg != null && (cfg.readOnly || !cfg.nodeMode.allowsWrites))
                || (sync != null && sync.state() == com.cobblegames.clans.node.NodeState.READ_ONLY);
        if (!ro) return false;
        say(src, MembershipMessages.error(ErrorCode.NODE_READ_ONLY, ""));
        return true;
    }

    private static int unavailable(ServerCommandSource src) {
        say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
        return 0;
    }
}
