package com.cobblegames.clans.command;

import com.cobblegames.clans.chat.ClanChatService;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.node.ServiceRegistry;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.text.Text;

import java.util.List;
import java.util.function.Supplier;

/** /cc [mensaje] (names from config.json chat.aliases), /clan chat [on|off] and /clanadmin espiar [on|off]. Server thread, memory only, no I/O. */
public final class ChatCommands {
    private ChatCommands() {}

    /** Top-level aliases: /cc <mensaje> sends, bare /cc flips the mode. */
    public static void registerRoots(CommandDispatcher<ServerCommandSource> d, Supplier<ServiceRegistry> sv, List<String> aliases) {
        for (String name : aliases) {
            d.register(CommandManager.literal(name).requires(PermissionNodes::use)
                    .executes(c -> toggle(sv, c, null))
                    .then(CommandManager.argument("mensaje", StringArgumentType.greedyString()).executes(c -> send(sv, c))));
        }
    }

    /** Subtree for /clan chat. */
    public static LiteralArgumentBuilder<ServerCommandSource> clanLiteral(Supplier<ServiceRegistry> sv) {
        return CommandManager.literal("chat")
                .executes(c -> toggle(sv, c, null))
                .then(CommandManager.literal("on").executes(c -> toggle(sv, c, Boolean.TRUE)))
                .then(CommandManager.literal("off").executes(c -> toggle(sv, c, Boolean.FALSE)))
                .then(CommandManager.literal("activar").executes(c -> toggle(sv, c, Boolean.TRUE)))
                .then(CommandManager.literal("desactivar").executes(c -> toggle(sv, c, Boolean.FALSE)));
    }

    /** Subtree for /clanadmin espiar. */
    public static LiteralArgumentBuilder<ServerCommandSource> spyLiteral(Supplier<ServiceRegistry> sv) {
        return CommandManager.literal("espiar")
                .executes(c -> spy(sv, c, null))
                .then(CommandManager.literal("on").executes(c -> spy(sv, c, Boolean.TRUE)))
                .then(CommandManager.literal("off").executes(c -> spy(sv, c, Boolean.FALSE)));
    }

    private static ClanChatService svc(Supplier<ServiceRegistry> sv) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(ClanChatService.class).orElse(null);
    }

    private static void say(ServerCommandSource src, Text t) { MembershipCommands.say(src, t); }

    private static ServerPlayerEntity player(ServerCommandSource src) {
        ServerPlayerEntity p = src.getPlayer();
        if (p == null) say(src, MembershipMessages.text("chat.console"));
        return p;
    }

    private static int send(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) {
        ServerCommandSource src = c.getSource();
        ServerPlayerEntity p = player(src);
        if (p == null) return 0;
        ClanChatService s = svc(sv);
        if (s == null) { say(src, MembershipMessages.text("chat.err.unavailable")); return 0; }
        ClanChatService.Sent r = s.send(p.getUuid(), p.getGameProfile().getName(), StringArgumentType.getString(c, "mensaje"));
        if (!r.ok()) { say(src, ClanChatService.reply(r)); return 0; }
        return 1;
    }

    private static int toggle(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, Boolean desired) {
        ServerCommandSource src = c.getSource();
        ServerPlayerEntity p = player(src);
        if (p == null) return 0;
        ClanChatService s = svc(sv);
        if (s == null) { say(src, MembershipMessages.text("chat.err.unavailable")); return 0; }
        ClanChatService.ToggleResult r = s.toggle(p.getUuid(), desired);
        say(src, ClanChatService.reply(r));
        return r == ClanChatService.ToggleResult.ON || r == ClanChatService.ToggleResult.OFF ? 1 : 0;
    }

    private static int spy(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, Boolean desired) {
        ServerCommandSource src = c.getSource();
        ServerPlayerEntity p = player(src);
        if (p == null) return 0;
        if (!PermissionNodes.chatSpy(src)) { say(src, MembershipMessages.text("chat.spy.denied")); return 0; }
        ClanChatService s = svc(sv);
        if (s == null) { say(src, MembershipMessages.text("chat.err.unavailable")); return 0; }
        boolean on = s.spy(p.getUuid(), desired);
        say(src, MembershipMessages.text(s.spyAuto() ? (on ? "chat.spy.on_auto" : "chat.spy.off_auto") : (on ? "chat.spy.on" : "chat.spy.off")));
        return 1;
    }
}
