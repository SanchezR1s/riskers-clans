package com.cobblegames.clans.command;

import com.cobblegames.clans.bank.BankService;
import com.cobblegames.clans.bank.ClanCreationService;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.membership.MembershipRules;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.MissionView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.model.TagSpec;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.NodeMode;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.prize.PrizeService;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.cobblegames.clans.tag.TagCatalog;
import com.cobblegames.clans.tag.TagDrafts;
import com.cobblegames.clans.tag.TagEdits;
import com.cobblegames.clans.tag.TagInput;
import com.cobblegames.clans.tag.TagPolicy;
import com.cobblegames.clans.tag.TagService;
import com.cobblegames.clans.tax.TaxEngine;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.LongArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import me.lucko.fabric.api.permissions.v0.Permissions;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.text.Text;

import java.text.NumberFormat;
import java.util.List;
import java.util.Locale;
import java.util.function.Supplier;

/**
 * /clan (alias /clanes) Brigadier tree, design 8.1. Every Ceremony GUI action is one of these subcommands. Each handler builds the Actor on the
 * server thread, makes ONE service call that returns a future, and replies from MainThread.apply. Pure reads (banco, nivel, misiones, ranking,
 * ayuda, tag probar) use the snapshot only. No JDBC, no get()/join().
 * The membership subcommands come from {@link MembershipCommands#literals}.
 */
public final class ClanCommands {
    private ClanCommands() {}

    private static final int PAGE = 10;

    public static void register(CommandDispatcher<ServerCommandSource> d, Supplier<ServiceRegistry> sv, NodeMode mode) {
        for (String root : new String[] {"clan", "clanes"}) {
            LiteralArgumentBuilder<ServerCommandSource> r = CommandManager.literal(root)
                    .requires(s -> PermissionNodes.use(s));
            for (LiteralArgumentBuilder<ServerCommandSource> l : MembershipCommands.literals(sv)) r.then(l);

            r.then(CommandManager.literal("crear")
                    .then(CommandManager.argument("nombre", StringArgumentType.string())
                            .then(CommandManager.argument("tag", StringArgumentType.word()).executes(c -> create(sv, c)))));
            r.then(CommandManager.literal("renombrar")
                    .then(CommandManager.argument("nombre", StringArgumentType.string())
                            .executes(c -> rename(sv, c, false))
                            .then(CommandManager.literal("confirmar").executes(c -> rename(sv, c, true)))));
            r.then(CommandManager.literal("depositar")
                    .then(CommandManager.argument("monto", LongArgumentType.longArg(1)).executes(c -> deposit(sv, c))));
            r.then(CommandManager.literal("banco").executes(c -> bank(sv, c)));
            r.then(CommandManager.literal("nivel")
                    .executes(c -> level(sv, c))
                    .then(CommandManager.literal("comprar").executes(c -> buyLevel(sv, c))));
            r.then(CommandManager.literal("impuesto")
                    .executes(c -> tax(sv, c))
                    .then(CommandManager.literal("pagar").executes(c -> taxPay(sv, c)))
                    .then(CommandManager.literal("pausa").executes(c -> taxPause(sv, c))));
            r.then(CommandManager.literal("misiones").executes(c -> missions(sv, c)));
            for (String name : new String[] {"ranking", "top"}) {
                r.then(CommandManager.literal(name)
                        .executes(c -> ranking(sv, c, 1))
                        .then(CommandManager.literal("pasada").executes(c -> lastWeek(sv, c)))
                        .then(CommandManager.literal("anterior").executes(c -> lastWeek(sv, c)))
                        .then(CommandManager.argument("pagina", IntegerArgumentType.integer(1)).executes(c -> ranking(sv, c, IntegerArgumentType.getInteger(c, "pagina")))));
            }
            r.then(CommandManager.literal("premios").executes(c -> prizes(sv, c)));
            r.then(CommandManager.literal("ayuda").executes(ClanCommands::help));
            r.then(CommandManager.literal("menu").executes(c -> menu(sv, c, mode))
                    .then(CommandManager.argument("clave", com.mojang.brigadier.arguments.StringArgumentType.word()).executes(c -> menuKey(c))));
            r.executes(c -> menu(sv, c, mode));   // bare /clan: Ceremony main menu, or /clan ayuda without Ceremony
            r.then(tagTree(sv));
            r.then(ClaimCommands.literal(sv));
            r.then(HomeCommands.literal("base", sv, mode));
            r.then(HomeCommands.literal("home", sv, mode));
            r.then(ChatCommands.clanLiteral(sv));
            r.then(ShopCommands.literal("tienda", sv, mode));
            r.then(ShopCommands.literal("bloques", sv, mode));
            d.register(r);
        }
    }

    // ------------------------------------------------------------------------------------------------ tag editor

    private static LiteralArgumentBuilder<ServerCommandSource> tagTree(Supplier<ServiceRegistry> sv) {
        LiteralArgumentBuilder<ServerCommandSource> t = CommandManager.literal("tag");
        // greedy everywhere: players type "<ABC>", "[star]" or "red aplicar" (TagInput cleans it)
        t.then(CommandManager.literal("texto")
                .then(CommandManager.argument("valor", StringArgumentType.greedyString()).executes(c -> draft(sv, c, "texto"))));
        for (String[] kind : new String[][] {{"color", "color"}, {"emoji", "emoji"}, {"borde", "borde"}, {"efecto", "efecto"},
                {"nombre-color", "nombre-color"}, {"color-jugador", "nombre-color"}, {"color-nombre", "nombre-color"}}) {
            t.then(CommandManager.literal(kind[0])
                    .executes(c -> draft(sv, c, kind[1] + ":"))
                    .then(CommandManager.argument("valor", StringArgumentType.greedyString()).executes(c -> draft(sv, c, kind[1]))));
        }
        t.then(CommandManager.literal("probar").executes(c -> tagPreview(sv, c)));
        t.then(CommandManager.literal("aplicar").executes(c -> tagApply(sv, c)));
        t.then(CommandManager.literal("descartar").executes(c -> tagDiscard(sv, c)));
        t.then(CommandManager.literal("desbloqueos").executes(c -> tagUnlocks(sv, c)));
        t.executes(c -> tagUnlocks(sv, c));
        return t;
    }

    /**
     * One editor field. The value is cleaned by {@link TagInput}; an edit that makes the draft invalid is refused at once and NOT stored
     * (0.1.0 stored it and every later aplicar failed). A new draft starts from the clan's stored tag, so changing the emoji keeps the colour.
     */
    private static int draft(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, String kind) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TagDrafts drafts = svc(sv, TagDrafts.class);
        TagService tags = svc(sv, TagService.class);
        PlayerClanView mine = snap(sv).players().get(a.uuid());
        if (drafts == null || tags == null) return unavailable(src);
        if (mine == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        boolean clear = kind.endsWith(":");
        String k = clear ? kind.substring(0, kind.length() - 1) : kind;
        TagCatalog cat = svc(sv, TagCatalog.class);
        TagInput.Parsed in = TagInput.parse(k, clear ? "" : StringArgumentType.getString(c, "valor"),
                cat == null ? java.util.Map.of() : cat.aliases(k));
        String value = in.value();
        TagSpec base = snap(sv).clan(mine.clanId()).map(ClanView::tagSpec).orElse(null);
        TagEdits.Outcome out = TagEdits.apply(drafts.get(a.uuid()) != null ? drafts.get(a.uuid()) : base, k, value, spec -> tags.preview(a, spec));
        if (!out.accepted()) {
            MembershipCommands.sayError(src, out.error());
            say(src, MembershipMessages.text("ok.tag_draft_kept"));
            return 0;
        }
        TagSpec next = out.next();
        drafts.update(a.uuid(), next, ignored -> next);
        if (in.apply()) return tagApply(sv, c);
        say(src, MembershipMessages.text("ok.tag_draft"));
        return 1;
    }

    private static int tagPreview(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TagDrafts drafts = svc(sv, TagDrafts.class);
        TagService tags = svc(sv, TagService.class);
        if (drafts == null || tags == null) return unavailable(src);
        TagSpec d = drafts.get(a.uuid());
        if (d == null) {
            say(src, MembershipMessages.text("ok.tag_no_draft"));
            return 0;
        }
        Result<TagRender> r = tags.preview(a, d);
        if (r instanceof Result.Ok<TagRender> ok) say(src, MembershipMessages.text("ok.tag_preview", "tag", MembershipMessages.legacy(ok.value().tab())));
        else if (r instanceof Result.Err<TagRender> err) MembershipCommands.sayError(src, err);
        return 1;
    }

    private static int tagApply(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TagDrafts drafts = svc(sv, TagDrafts.class);
        TagService tags = svc(sv, TagService.class);
        if (drafts == null || tags == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        TagSpec d = drafts.get(a.uuid());
        if (d == null) {
            say(src, MembershipMessages.text("ok.tag_no_draft"));
            return 0;
        }
        MembershipCommands.reply(src, tags.setTag(a, d), render -> {
            drafts.clear(a.uuid());
            say(src, MembershipMessages.text("ok.tag_applied", "tag", render.plain()));
        });
        return 1;
    }

    private static int tagDiscard(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TagDrafts drafts = svc(sv, TagDrafts.class);
        if (drafts != null) drafts.clear(a.uuid());
        say(src, MembershipMessages.text("ok.tag_draft_cleared"));
        return 1;
    }

    private static int tagUnlocks(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TagService tags = svc(sv, TagService.class);
        PlayerClanView mine = snap(sv).players().get(a.uuid());
        if (tags == null) return unavailable(src);
        if (mine == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        for (TagService.UnlockInfo u : tags.unlocks(mine.clanId())) {
            say(src, MembershipMessages.text("view.unlock_line", "tipo", MembershipMessages.label("tag.kind.", u.kind(), u.kind()), "id", u.name(),
                    "estado", u.unlocked() ? MembershipMessages.plain("view.unlock_ok") : u.reasonEs()));
        }
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ economy

    /** /clan renombrar "Nombre" shows the cost; /clan renombrar "Nombre" confirmar pays from the bank and renames (leader, 0.1.3). */
    private static int rename(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, boolean confirmed) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        com.cobblegames.clans.tag.ClanRenameService svc = svc(sv, com.cobblegames.clans.tag.ClanRenameService.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        String name = StringArgumentType.getString(c, "nombre");
        MainThread.apply(svc.rename(a, name, confirmed), r -> {
            if (r instanceof Result.Ok<com.cobblegames.clans.tag.ClanRenameService.Quote> ok) {
                say(src, MembershipMessages.text("ok.renamed", "clan", ok.value().name(), "coste", fmt(ok.value().cost())));
            } else if (r instanceof Result.Err<com.cobblegames.clans.tag.ClanRenameService.Quote> err) {
                if (err.code() == ErrorCode.NEEDS_CONFIRMATION) {
                    // detail = name|cost|cooldownSeconds (a clan name never contains '|': TextRules charset)
                    String[] d = (err.detail() == null ? "" : err.detail()).split(java.util.regex.Pattern.quote("|"), -1);
                    String clean = d.length == 3 ? d[0] : name;
                    long cost = 0, wait = 0;
                    try { if (d.length == 3) { cost = Long.parseLong(d[1]); wait = Long.parseLong(d[2]); } } catch (NumberFormatException ignored) { }
                    say(src, MembershipMessages.text("confirm.rename", "clan", clean, "coste", fmt(cost), "comando",
                            "/clan renombrar \"" + clean + "\" confirmar", "espera_renombre", com.cobblegames.clans.membership.MembershipRules.formatDuration(wait)));
                } else {
                    MembershipCommands.sayError(src, err);
                }
            }
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    private static int create(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanCreationService svc = svc(sv, ClanCreationService.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        String name = StringArgumentType.getString(c, "nombre");
        String tag = StringArgumentType.getString(c, "tag").toUpperCase(Locale.ROOT);
        TagSpec spec = TagPolicy.normalize(new TagSpec(tag, "", "", "", "", ""));
        MembershipCommands.reply(src, svc.create(a, name, spec), v -> say(src, MembershipMessages.text("ok.created", "clan", v.name())));
        return 1;
    }

    private static int deposit(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        BankService svc = svc(sv, BankService.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        long amount = LongArgumentType.getLong(c, "monto");
        MembershipCommands.reply(src, svc.deposit(a, amount), r -> {
            if (r.refunded()) say(src, MembershipMessages.text("ok.deposited_refunded"));
            else say(src, MembershipMessages.text("ok.deposited", "monto", fmt(r.amount()), "total", fmt(r.bankTotalAfter())));
        });
        return 1;
    }

    private static int bank(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanView v = snap(sv).clanOf(a.uuid()).orElse(null);
        if (v == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        say(src, MembershipMessages.text("view.header", "clan", v.name(), "tag", v.tag() == null ? "" : v.tag().plain()));
        say(src, MembershipMessages.text("view.bank", "dep", fmt(v.bankDep()), "prize", fmt(v.bankPrize()), "total", fmt(v.bankTotal())));
        return 1;
    }

    private static int level(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanView v = snap(sv).clanOf(a.uuid()).orElse(null);
        if (v == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        ClanSettings s = settings(sv);
        say(src, MembershipMessages.text("view.level", "nivel", v.level(), "xp", fmt(v.xp())));
        if (com.cobblegames.clans.xp.LiveXpState.effective()) {
            // node-local snapshot of the credit (no IO here): what already arrived this week; the extras (ranking, streak, rival, all-missions bonus) come on Monday
            long liveXp = com.cobblegames.clans.xp.LiveXpState.liveWeek(v.id());
            if (liveXp > 0) say(src, MembershipMessages.text("view.level_live", "xp_semana", fmt(liveXp)));
        }
        if (v.level() >= MembershipRules.liveExtra().maxLevel()) say(src, MembershipMessages.text("view.level_max"));
        else say(src, MembershipMessages.text("view.level_next", "xp", fmt(s.levelXp(v.level() + 1)), "costo", fmt(s.levelCost(v.level() + 1))));
        return 1;
    }

    private static int buyLevel(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        BankService svc = svc(sv, BankService.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        MembershipCommands.reply(src, svc.buyLevel(a), v -> say(src, MembershipMessages.text("ok.level_up", "nivel", v.level(), "plazas", v.maxSlots())));
        return 1;
    }

    private static int tax(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanView v = snap(sv).clanOf(a.uuid()).orElse(null);
        if (v == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        if (v.nextTax() <= 0) say(src, MembershipMessages.text("view.tax_none"));
        else say(src, MembershipMessages.text("view.tax", "monto", fmt(v.nextTax()), "estado", MembershipMessages.state(v.state()), "semanas", v.unpaidWeeks()));
        return 1;
    }

    private static int taxPay(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TaxEngine svc = svc(sv, TaxEngine.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        MembershipCommands.reply(src, svc.payCurrentWeek(a), v -> say(src, MembershipMessages.text("ok.tax_paid")));
        return 1;
    }

    private static int taxPause(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        TaxEngine svc = svc(sv, TaxEngine.class);
        if (svc == null) return unavailable(src);
        if (denyNode(sv, src)) return 0;
        MembershipCommands.reply(src, svc.pauseTax(a), v -> say(src, MembershipMessages.text("ok.tax_paused")));
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ reads

    private static int missions(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanView v = snap(sv).clanOf(a.uuid()).orElse(null);
        if (v == null) {
            say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        say(src, MembershipMessages.text("view.missions_header"));
        if (v.missions().isEmpty()) say(src, MembershipMessages.text("view.missions_none"));
        for (MissionView m : v.missions()) {
            long pct = m.target() <= 0 ? 0 : Math.min(100, m.progress() * 100 / m.target());
            say(src, MembershipMessages.text("view.mission_line", "tipo", com.cobblegames.clans.mission.MissionTexts.label(m.type()), "progreso", fmt(m.progress()),
                    "meta", fmt(m.target()), "pct", pct, "bonus", m.type().optional ? MembershipMessages.word("view.mission_bonus", " (bonus)") : ""));
            String desc = com.cobblegames.clans.mission.MissionTexts.description(m.type(), m.pointsPerUnit());
            if (!desc.isEmpty()) say(src, MembershipMessages.text("view.mission_desc", "desc", MembershipMessages.muted(desc)));
        }
        if (!v.missions().isEmpty()) say(src, MembershipMessages.text("view.missions_footer"));
        return 1;
    }

    private static int ranking(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, int page) {
        ServerCommandSource src = c.getSource();
        ClanSnapshot s = snap(sv);
        List<Long> order = s.ranking();
        if (order.isEmpty()) {
            say(src, MembershipMessages.text("view.ranking_empty"));
            return 0;
        }
        int from = (page - 1) * com.cobblegames.clans.config.LiveRules.get().rankingPageSize();
        say(src, MembershipMessages.text("view.ranking_header", "division", MembershipMessages.word("division.global", "global"), "pagina", page));
        for (int i = from; i < Math.min(order.size(), from + com.cobblegames.clans.config.LiveRules.get().rankingPageSize()); i++) {
            ClanView v = s.clans().get(order.get(i));
            if (v == null) continue;
            say(src, MembershipMessages.text("view.ranking_line", "pos", i + 1, "nombre", v.name(), "tag", v.tag() == null ? "" : v.tag().plain(),
                    "nivel", v.level(), "puntos", fmt(Math.round(v.score()))));
        }
        net.minecraft.server.network.ServerPlayerEntity me = src.getPlayer();
        if (me != null) {
            java.util.Optional<ClanView> mine = s.clanOf(me.getUuid());
            if (mine.isPresent() && mine.get().rankPos() > 0) {
                ClanView mv = mine.get();
                say(src, MembershipMessages.text("view.ranking_you", "pos", mv.rankPos(), "division", MembershipMessages.division(mv.division()), "nombre", mv.name()));
            }
            say(src, MembershipMessages.text("view.ranking_lastweek_hint").styled(st -> st.withClickEvent(
                    new net.minecraft.text.ClickEvent(net.minecraft.text.ClickEvent.Action.RUN_COMMAND, "/clan ranking pasada"))));
        }
        return 1;
    }

    /** /clan ranking pasada: the clan's result of the previous closed week (clan_week_clan row), read on the DB thread. */
    private static int lastWeek(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        com.cobblegames.clans.week.LastWeekService svc = svc(sv, com.cobblegames.clans.week.LastWeekService.class);
        if (svc == null) return unavailable(src);
        java.util.Optional<ClanView> clan = snap(sv).clanOf(a.uuid());
        if (clan.isEmpty()) { say(src, MembershipMessages.text("view.lastweek_noclan")); return 0; }
        ClanView cv = clan.get();
        MainThread.apply(svc.forClan(cv.id(), cv.name(), a.uuid()), v -> printLastWeek(src, v), e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** Chat rendering of a {@link com.cobblegames.clans.week.LastWeekService.View} (player command and /clanadmin semana pasada). */
    static void printLastWeek(ServerCommandSource src, com.cobblegames.clans.week.LastWeekService.View v) {

            if (!v.found()) { say(src, MembershipMessages.text("view.lastweek_none")); return; }
            say(src, MembershipMessages.text("view.lastweek_header", "clan", v.clanName(), "semana", weekLabel(v.weekId())));
            if (v.rankPos() > 0) {
                say(src, MembershipMessages.text("view.lastweek_pos", "pos", v.rankPos(), "total", v.clansInDivision(),
                        "division", MembershipMessages.division(v.division()), "puntos", fmt(Math.round(v.score()))));
            } else {
                say(src, MembershipMessages.text("view.lastweek_nopos", "division", MembershipMessages.division(v.division())));
            }
            say(src, MembershipMessages.text("view.lastweek_missions", "hechas", v.missionsDone(), "total", v.missionsTotal()));
            if (v.hasRival()) {
                say(src, MembershipMessages.text(v.rivalWon() ? "view.lastweek_rival_won" : "view.lastweek_rival_lost",
                        "rival", v.rivalName().isEmpty() ? "?" : v.rivalName()));
            }
            if (v.hasPersonal()) {
                say(src, MembershipMessages.text("view.lastweek_personal", "puntos", fmt(v.personalPoints()),
                        "meta", v.quotaMet() ? MembershipMessages.word("week.personal_met", "meta personal cumplida") : MembershipMessages.word("week.personal_unmet", "meta personal sin cumplir")));
            }
    }

    /** week_id = Monday yyyymmdd -> "dd/MM". */
    private static String weekLabel(int weekId) {
        String s = String.valueOf(weekId);
        return s.length() == 8 ? s.substring(6, 8) + "/" + s.substring(4, 6) : s;
    }

    private static int prizes(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        PrizeService svc = svc(sv, PrizeService.class);
        if (svc == null) {
            // display nodes never build the prize service: say so in Spanish instead of the generic maintenance text
            var cfg = com.cobblegames.clans.ClansMod.config() == null ? null : com.cobblegames.clans.ClansMod.config().current();
            if (cfg != null && !cfg.nodeMode.allowsWrites) { say(src, MembershipMessages.error(ErrorCode.NODE_READ_ONLY, "")); return 0; }
            return unavailable(src);
        }
        MainThread.apply(svc.forPlayer(a.uuid()), list -> {
            if (list.isEmpty()) {
                say(src, MembershipMessages.text("view.prizes_none"));
                return;
            }
            say(src, MembershipMessages.text("view.prizes_header"));
            for (PrizeService.PrizeView p : list) {
                say(src, MembershipMessages.text("view.prize_line", "tipo", MembershipMessages.label("prize.kind.", p.kind(), pretty(p.kind())), "estado", MembershipMessages.label("prize.state.", p.state().name().toLowerCase(Locale.ROOT), p.state().name().toLowerCase(Locale.ROOT))));
            }
        }, e -> say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** Bare /clan and /clan menu. Snapshot only (no I/O); the Ceremony open is a console command, so it never waits on anything. */
    private static int menu(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, NodeMode mode) {
        ServerCommandSource src = c.getSource();
        net.minecraft.server.network.ServerPlayerEntity p = src.getPlayer();
        if (p == null || !ClanMenus.ceremonyLoaded()) return help(c);
        ClanSnapshot s = snap(sv);
        PlayerClanView mine = s.players().get(p.getUuid());
        ClanView clan = mine == null ? null : s.clans().get(mine.clanId());
        if (!ClanMenus.open(p, ClanMenus.choose(mode, mine, clan))) return help(c);
        return 1;
    }

    /** /clan menu &lt;clave&gt;: opens a menu listed in menus.json "extra" only ("menus" keys are chosen by the rules, never by hand). Pure lookup, then the same console open. */
    private static int menuKey(CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        net.minecraft.server.network.ServerPlayerEntity p = src.getPlayer();
        String id = ClanMenus.config().resolveExtra(com.mojang.brigadier.arguments.StringArgumentType.getString(c, "clave"));
        if (p == null || id == null || !ClanMenus.open(p, id)) return help(c);
        return 1;
    }

    private static int help(CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        say(src, MembershipMessages.text("view.help_header"));
        // data-driven: help.line.1, 2, 3 ... (blank lines are skipped); add or remove lines in messages_es.json. A gap of up to 3 missing numbers is
        // tolerated (help.line.11 only exists as a .live variant in the menu texts, which used to cut the list before help.line.12 = /clan base)
        for (int i = 1, miss = 0; i <= 40 && miss <= 3; i++) {
            if (!MembershipMessages.has("help.line." + i)) { miss++; continue; }
            miss = 0;
            if (!MembershipMessages.plain("help.line." + i).isBlank()) say(src, MembershipMessages.text("help.line." + i));
        }
        // staff-only lines: help.staff.1, 2, ... shown to anyone with the admin permission
        if (com.cobblegames.clans.command.ClanAdminCommands.isAdmin(src)) {
            for (int i = 1; i <= 40 && MembershipMessages.has("help.staff." + i); i++) {
                if (!MembershipMessages.plain("help.staff." + i).isBlank()) say(src, MembershipMessages.text("help.staff." + i));
            }
        }
        return 1;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private static void say(ServerCommandSource src, Text t) { MembershipCommands.say(src, t); }

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    private static ClanSnapshot snap(Supplier<ServiceRegistry> sv) {
        SnapshotHolder h = svc(sv, SnapshotHolder.class);
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }

    private static ClanSettings settings(Supplier<ServiceRegistry> sv) {
        SettingsHolder h = svc(sv, SettingsHolder.class);
        return h == null ? ClanSettings.defaults() : h.get();
    }

    private static int unavailable(ServerCommandSource src) {
        say(src, MembershipMessages.error(ErrorCode.MAINTENANCE, ""));
        return 0;
    }

    /** Writes on a node that cannot write (display nodes, read-only, DB down): answer in Spanish without calling the service. */
    private static boolean denyNode(Supplier<ServiceRegistry> sv, ServerCommandSource src) {
        SyncService sync = svc(sv, SyncService.class);
        NodeState st = sync == null ? NodeState.BOOTING : sync.state();
        if (st == NodeState.READY) return false;
        say(src, MembershipMessages.error(st == NodeState.READ_ONLY ? ErrorCode.NODE_READ_ONLY : ErrorCode.MAINTENANCE, ""));
        return true;
    }

    static String fmt(long n) { return NumberFormat.getIntegerInstance(Locale.forLanguageTag("es-CL")).format(n); }

    static String pretty(String enumName) {
        String s = enumName.toLowerCase(Locale.ROOT).replace('_', ' ');
        return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }
}
