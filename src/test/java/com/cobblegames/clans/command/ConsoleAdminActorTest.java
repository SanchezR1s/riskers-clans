package com.cobblegames.clans.command;

import com.cobblegames.clans.model.Actor;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.command.CommandOutput;
import net.minecraft.text.Text;
import net.minecraft.util.math.Vec2f;
import net.minecraft.util.math.Vec3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The console / RCON runs /clanadmin: it is the staff actor "consola", feedback reaches its CommandOutput, players are unchanged. */
class ConsoleAdminActorTest {

    private static ServerCommandSource source(int level, List<String> sink) {
        CommandOutput out = new CommandOutput() {
            @Override public void sendMessage(Text message) { sink.add(message.getString()); }
            @Override public boolean shouldReceiveFeedback() { return true; }
            @Override public boolean shouldTrackOutput() { return true; }
            @Override public boolean shouldBroadcastConsoleToOps() { return false; }
        };
        return new ServerCommandSource(out, Vec3d.ZERO, Vec2f.ZERO, null, level, "Server", Text.literal("Server"), null, null);
    }

    @Test
    void consoleIsStaffActor() throws CommandSyntaxException {
        Actor a = MembershipCommands.adminActor(source(4, new ArrayList<>()));
        assertEquals(MembershipCommands.CONSOLE_UUID, a.uuid());
        assertEquals("consola", a.name());
        assertTrue(a.staff());
        assertFalse(a.onlineMode());
    }

    @Test
    void sourceWithoutAdminPermissionStillFails() {
        assertThrows(CommandSyntaxException.class, () -> MembershipCommands.adminActor(source(0, new ArrayList<>())));
    }

    @Test
    void playerOnlyActorStillRejectsConsole() {
        assertThrows(CommandSyntaxException.class, () -> MembershipCommands.actor(source(4, new ArrayList<>())));
    }

    @Test
    void feedbackReachesConsoleOutput() {
        List<String> sink = new ArrayList<>();
        MembershipCommands.say(source(4, sink), Text.literal("listo"));
        assertEquals(List.of("listo"), sink);
    }
}
