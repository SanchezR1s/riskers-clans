package com.cobblegames.clans.membership;

import com.cobblegames.clans.command.MembershipAdminCommands;
import com.cobblegames.clans.command.MembershipCommands;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.ParseResults;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Shape of the Brigadier tree only (no server, no source): every membership action of the Ceremony GUIs exists as a Spanish subcommand and
 * the argument syntax parses completely. Execution is covered by DefaultClanServiceH2Test (service) and by the rig (commands).
 */
class MembershipCommandTreeTest {

    private static CommandDispatcher<ServerCommandSource> dispatcher() {
        CommandDispatcher<ServerCommandSource> d = new CommandDispatcher<>();
        LiteralArgumentBuilder<ServerCommandSource> root = CommandManager.literal("clan");
        for (LiteralArgumentBuilder<ServerCommandSource> l : MembershipCommands.literals(() -> null)) root.then(l);
        d.register(root);
        return d;
    }

    private static boolean parses(CommandDispatcher<ServerCommandSource> d, String line) {
        ParseResults<ServerCommandSource> p = d.parse(line, null);
        return p.getExceptions().isEmpty() && !p.getReader().canRead() && p.getContext().getCommand() != null;
    }

    @Test
    void everyMembershipActionOfTheMenusIsASubcommand() {
        CommandDispatcher<ServerCommandSource> d = dispatcher();
        Set<String> names = new TreeSet<>();
        for (CommandNode<ServerCommandSource> n : d.getRoot().getChild("clan").getChildren()) names.add(n.getName());
        for (String expected : new String[] {"invitar", "aceptar", "rechazar", "solicitar", "invitaciones", "solicitudes", "admitir", "denegar",
                "salir", "expulsar", "ascender", "promover", "degradar", "transferir", "reclamar", "disolver", "lema", "reclutar", "info",
                "miembros", "buscar", "directorio"}) {
            assertTrue(names.contains(expected), "missing /clan " + expected + " in " + names);
        }
    }

    @Test
    void argumentSyntaxParsesCompletely() {
        CommandDispatcher<ServerCommandSource> d = dispatcher();
        for (String ok : new String[] {
                "clan invitar Pepe", "clan aceptar Los Rayos", "clan rechazar Rayos", "clan solicitar Rayos", "clan solicitar \"Los Rayos\" hola quiero entrar",
                "clan solicitudes", "clan invitaciones", "clan admitir Pepe", "clan denegar Pepe", "clan salir", "clan expulsar Pepe",
                "clan ascender Pepe", "clan promover Pepe", "clan degradar Pepe", "clan transferir Pepe", "clan transferir Pepe confirmar",
                "clan reclamar", "clan disolver", "clan disolver confirmar", "clan disolver cancelar", "clan lema", "clan lema Siempre juntos",
                "clan reclutar abierto", "clan reclutar solicitud", "clan reclutar cerrado", "clan info", "clan info Los Rayos", "clan miembros",
                "clan buscar", "clan buscar 2", "clan directorio"}) {
            assertTrue(parses(d, ok), "should parse: /" + ok);
        }
        for (String bad : new String[] {"clan invitar", "clan reclutar muchos", "clan buscar 0", "clan transferir", "clan expulsar"}) {
            assertFalse(parses(d, bad), "should NOT parse: /" + bad);
        }
    }

    @Test
    void adminTreeHasTheMembershipOperations() {
        CommandDispatcher<ServerCommandSource> d = new CommandDispatcher<>();
        LiteralArgumentBuilder<ServerCommandSource> root = CommandManager.literal("clanadmin");
        for (LiteralArgumentBuilder<ServerCommandSource> l : MembershipAdminCommands.literals(() -> null)) root.then(l);
        d.register(root);
        CommandNode<ServerCommandSource> r = d.getRoot().getChild("clanadmin");
        assertNotNull(r);
        Set<String> names = new TreeSet<>();
        for (CommandNode<ServerCommandSource> n : r.getChildren()) names.add(n.getName());
        assertEquals(Set.of("miembro", "expulsar", "lider", "restaurar"), names);
        Set<String> sub = new TreeSet<>();
        for (CommandNode<ServerCommandSource> n : r.getChild("miembro").getChildren()) sub.add(n.getName());
        assertEquals(Set.of("anadir", "mover", "quitar"), sub);
    }
}
