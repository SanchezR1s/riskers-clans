package com.cobblegames.clans.command;

import com.cobblegames.clans.node.NodeMode;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.tree.CommandNode;
import net.minecraft.server.command.ServerCommandSource;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Shape of the full /clan, /clanes and /clanadmin trees: every Ceremony GUI action is a command. No server needed (nothing is executed). */
class ClanCommandTreeTest {

    private static Set<String> children(CommandNode<ServerCommandSource> n) {
        Set<String> s = new TreeSet<>();
        for (CommandNode<ServerCommandSource> c : n.getChildren()) s.add(c.getName());
        return s;
    }

    @Test
    void clanTreeHasEveryGuiAction() {
        CommandDispatcher<ServerCommandSource> d = new CommandDispatcher<>();
        ClanCommands.register(d, () -> null, NodeMode.FULL);
        assertNotNull(d.getRoot().getChild("clan"));
        assertNotNull(d.getRoot().getChild("clanes"));
        Set<String> names = children(d.getRoot().getChild("clan"));
        for (String expected : new String[] {"crear", "depositar", "banco", "nivel", "impuesto", "misiones", "ranking", "top", "premios", "ayuda",
                "tag", "invitar", "aceptar", "salir", "expulsar", "info", "buscar", "disolver", "lema", "reclutar"}) {
            assertTrue(names.contains(expected), "missing /clan " + expected + " in " + names);
        }
        Set<String> tag = children(d.getRoot().getChild("clan").getChild("tag"));
        for (String expected : new String[] {"texto", "color", "emoji", "borde", "efecto", "nombre-color", "probar", "aplicar", "descartar", "desbloqueos"}) {
            assertTrue(tag.contains(expected), "missing /clan tag " + expected + " in " + tag);
        }
        Set<String> tax = children(d.getRoot().getChild("clan").getChild("impuesto"));
        assertTrue(tax.containsAll(Set.of("pagar", "pausa")), tax.toString());
    }

    @Test
    void adminTreeHasStaffActions() {
        CommandDispatcher<ServerCommandSource> d = new CommandDispatcher<>();
        ClanAdminCommands.register(d, () -> null);
        Set<String> names = children(d.getRoot().getChild("clanadmin"));
        for (String expected : new String[] {"estado", "ajuste", "config", "emergencia", "nodos", "pendientes", "recargar", "migrar-uuid", "semana",
                "premio", "tag", "contribuir", "miembro", "expulsar", "lider", "restaurar", "composer"}) {
            assertTrue(names.contains(expected), "missing /clanadmin " + expected + " in " + names);
        }
    }
}
