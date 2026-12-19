package com.cobblegames.clans.chat;

import com.cobblegames.clans.ClansMod;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.minecraft.network.message.SignedMessage;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.function.Supplier;

/**
 * Public-chat interception for the toggle mode.
 * <p><b>Why this hook.</b> CarbonChat (3.0.0-beta.32, Fabric) owns the public chat: {@code FabricChatHandler implements
 * ServerMessageEvents.AllowChatMessage} and {@code CarbonChatFabric.registerChatListener} registers it with {@code ALLOW_CHAT_MESSAGE.register(handler)},
 * i.e. in {@link Event#DEFAULT_PHASE}; it renders and sends the message itself and then returns false. Fabric invokes the listeners of an
 * ALLOW event phase by phase and stops at the first {@code false}. BanManager's mute check is registered the same way (default phase). So a
 * listener in a phase ordered BEFORE the default phase runs before Carbon and BanManager, and returning false there keeps the message away from
 * Carbon (no public chat, no Discord bridge, no cross-server Carbon relay). Load order between mods is irrelevant: the order is the phase graph.
 * The mute check is therefore done by us ({@link ChatMute}). Setting {@code chatToggleIntercept false} turns the interception off live.
 * <p><b>Why a second, earlier entry point (0.1.8.2).</b> Discord-MC-Chat (DMCC 2.7.1) injects at HEAD of
 * {@code ServerPlayNetworkHandler.handleDecoratedMessage}, i.e. BEFORE {@code PlayerManager.broadcast} where Fabric fires ALLOW_CHAT_MESSAGE, and relays the
 * line to the public Discord channel itself. {@link com.cobblegames.clans.mixin.ClanChatEarlyMixin} (priority 500 &lt; DMCC's default 1000: the LOWER number runs
 * first at HEAD; proven on the exported class, see CLAUDE.md; 2000 was tried and ran AFTER DMCC) calls {@link #earlyConsume} and cancels the method, so neither DMCC nor any ALLOW listener sees
 * a toggle-mode line. The ALLOW listener stays as a fallback (mixin not applied); {@link #lastConsumed} makes sure one message is never processed twice.
 */
public final class ChatHooks {
    private ChatHooks() {}

    /** Remembers (by identity) the last message the early path consumed; the fallback asks it once and the mark is cleared. */
    static final class ConsumeOnce {
        private volatile Object last;
        void mark(Object message) { last = message; }
        /** @return true if {@code message} is the marked one (and clears the mark). */
        boolean takeIfMarked(Object message) {
            Object l = last;
            if (message == null || l != message) return false;
            last = null;
            return true;
        }
        void clear() { last = null; }
    }

    /** Phase that runs before {@link Event#DEFAULT_PHASE}. */
    public static final Identifier EARLY = Identifier.of(ClansMod.MOD_ID, "clan_chat_early");

    /** Server thread, no I/O. @return true = consume the message. */
    @FunctionalInterface
    public interface Interceptor {
        boolean consume(ServerPlayerEntity sender, SignedMessage message);
    }

    /** Interceptor used by the mixin; set by {@link #installLive}. */
    private static volatile Interceptor early;
    /** The last message the early path consumed (server thread; identity). A fallback pass over the same object must not process it again. */
    private static final ConsumeOnce lastConsumed = new ConsumeOnce();
    /** Set by the mixin plugin when the transformation of the target class happened (any thread). */
    public static volatile boolean mixinApplied;

    /**
     * Mixin entry (server thread). @return true = the message was consumed, cancel {@code handleDecoratedMessage}.
     * Never throws: a failure here must not break public chat, the ALLOW fallback still covers the message.
     */
    public static boolean earlyConsume(ServerPlayerEntity sender, SignedMessage message) {
        Interceptor i = early;
        if (i == null) return false;   // the live interceptor itself ignores a null sender
        try {
            if (!i.consume(sender, message)) return false;
            lastConsumed.mark(message);
            return true;
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] chat de clan: fallo en el hook temprano ({}), queda el respaldo ALLOW_CHAT_MESSAGE", t.toString());
            return false;
        }
    }

    /** Test hook. */
    static void resetForTests() { early = null; lastConsumed.clear(); }
    static void setEarlyForTests(Interceptor i) { early = i; }

    /** Orders {@link #EARLY} before the default phase and registers the listener there. */
    public static void install(Event<ServerMessageEvents.AllowChatMessage> event, Interceptor interceptor) {
        event.addPhaseOrdering(EARLY, Event.DEFAULT_PHASE);
        event.register(EARLY, (message, sender, params) -> {
            if (lastConsumed.takeIfMarked(message)) return false;   // already handled by the early path
            return !interceptor.consume(sender, message);
        });
        ClansMod.LOGGER.info("[RiskersClans] chat de clan: escucha ALLOW_CHAT_MESSAGE en la fase {} (antes de Carbon/BanManager, fase default)", EARLY);
    }

    /** Production wiring: resolves the service lazily (it only exists once the DB boot has finished). */
    public static void installLive(Supplier<ClanChatService> service) {
        Interceptor live = (sender, message) -> {
            ClanChatService s = service.get();
            if (s == null || sender == null || !s.toggled(sender.getUuid())) return false;
            boolean consumed = s.interceptPublic(sender.getUuid(), sender.getGameProfile().getName(), message.getContent().getString());
            if (consumed) ClansMod.LOGGER.debug("[RiskersClans] chat de clan: mensaje de {} desviado del chat publico", sender.getGameProfile().getName());
            return consumed;
        };
        early = live;
        install(ServerMessageEvents.ALLOW_CHAT_MESSAGE, live);
    }
}
