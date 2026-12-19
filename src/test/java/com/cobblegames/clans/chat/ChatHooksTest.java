package com.cobblegames.clans.chat;

import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Proves the hook ordering the clan chat relies on, with Fabric's REAL {@code ServerMessageEvents.ALLOW_CHAT_MESSAGE}: Carbon registers its
 * handler with plain {@code register(handler)} (default phase; verified in carbonchat-fabric-3.0.0-beta.32 bytecode, CarbonChatFabric.registerChatListener),
 * so a listener in {@link ChatHooks#EARLY} runs first and, returning false, stops the chain before Carbon is reached.
 */
class ChatHooksTest {
    @Test
    void earlyPhaseRunsBeforeDefaultPhaseListenersAndCanCancelThem() {
        Event<ServerMessageEvents.AllowChatMessage> ev = ServerMessageEvents.ALLOW_CHAT_MESSAGE;
        List<String> calls = new ArrayList<>();
        // "Carbon" and "BanManager": default phase, registered BEFORE our hook is installed (load order must not matter)
        ev.register((m, s, p) -> { calls.add("carbon"); return false; });
        ev.register((m, s, p) -> { calls.add("banmanager"); return true; });
        boolean[] consume = {false};
        ChatHooks.install(ev, (sender, message) -> { calls.add("clans"); return consume[0]; });

        assertFalse(ev.invoker().allowChatMessage(null, null, null));      // not consumed: ours first, then Carbon (which returns false)
        assertEquals(List.of("clans", "carbon"), calls, "our phase is first, then the default phase in registration order");

        calls.clear();
        consume[0] = true;                                                 // toggled player: we cancel
        assertFalse(ev.invoker().allowChatMessage(null, null, null));
        assertEquals(List.of("clans"), calls, "Carbon and BanManager never see a consumed message");
    }

    @Test
    void consumeOnceMarkIsTakenExactlyOnceAndOnlyForTheSameObject() {
        ChatHooks.ConsumeOnce c = new ChatHooks.ConsumeOnce();
        Object m = new Object(), other = new Object();
        assertFalse(c.takeIfMarked(m), "nothing marked");
        c.mark(m);
        assertFalse(c.takeIfMarked(other), "a different message is processed normally");
        assertFalse(c.takeIfMarked(null));
        assertTrue(c.takeIfMarked(m), "fallback pass over the already consumed message is skipped");
        assertFalse(c.takeIfMarked(m), "mark is single use");
    }

    @Test
    void earlyPathReturnsTheInterceptorVerdict() {
        ChatHooks.resetForTests();
        int[] calls = {0};
        assertFalse(ChatHooks.earlyConsume(null, null), "not installed yet");
        ChatHooks.setEarlyForTests((s, msg) -> { calls[0]++; return true; });
        assertTrue(ChatHooks.earlyConsume(null, null));
        assertEquals(1, calls[0]);
        ChatHooks.resetForTests();
    }

    @Test
    void earlyPathLeavesNonToggledMessagesAndSurvivesAnInterceptorFailure() {
        ChatHooks.resetForTests();
        assertFalse(ChatHooks.earlyConsume(null, null), "not installed yet");
        ChatHooks.setEarlyForTests((s, msg) -> false);
        assertFalse(ChatHooks.earlyConsume(null, null));
        ChatHooks.setEarlyForTests((s, msg) -> { throw new IllegalStateException("boom"); });
        assertFalse(ChatHooks.earlyConsume(null, null), "a failure never breaks public chat");
        ChatHooks.resetForTests();
    }
}
