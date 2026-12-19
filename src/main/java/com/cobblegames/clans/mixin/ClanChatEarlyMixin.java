package com.cobblegames.clans.mixin;

import com.cobblegames.clans.chat.ChatHooks;
import net.minecraft.network.message.SignedMessage;
import net.minecraft.server.network.ServerPlayNetworkHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Keeps a clan-chat toggle line away from chat bridges that hook {@code handleDecoratedMessage} at HEAD (Discord-MC-Chat). Priority 500: with the
 * default 1000 of DMCC, the LOWER number puts our HEAD callback FIRST in the method (verified on the exported class; 2000 put it second).
 * {@code require = 0}: if the method ever changes, the mod boots and the ALLOW_CHAT_MESSAGE fallback in ChatHooks still covers public chat.
 */
@Mixin(value = ServerPlayNetworkHandler.class, priority = 500)
public abstract class ClanChatEarlyMixin {
    @Shadow public ServerPlayerEntity player;
    @Shadow protected abstract void checkForSpam();

    @Inject(method = "handleDecoratedMessage", at = @At("HEAD"), cancellable = true, require = 0)
    private void riskersclans$clanChatEarly(SignedMessage message, CallbackInfo ci) {
        if (ChatHooks.earlyConsume(player, message)) {
            checkForSpam();   // vanilla would have run it right after broadcast
            ci.cancel();
        }
    }
}
