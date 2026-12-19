package com.cobblegames.clans.mixin;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.chat.ChatHooks;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

import java.util.List;
import java.util.Set;

/** Only reports: logs one boot line when the early chat hook was really woven into the target class. */
public final class ClansMixinPlugin implements IMixinConfigPlugin {
    @Override public void onLoad(String mixinPackage) { }
    @Override public String getRefMapperConfig() { return null; }
    @Override public boolean shouldApplyMixin(String targetClassName, String mixinClassName) { return true; }
    @Override public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) { }
    @Override public List<String> getMixins() { return null; }
    @Override public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) { }

    @Override
    public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
        ChatHooks.mixinApplied = true;
        ClansMod.LOGGER.info("[RiskersClans] chat de clan: hook temprano INSTALADO en ServerPlayNetworkHandler.handleDecoratedMessage (HEAD, prioridad 500, antes de Discord-MC-Chat)");
    }
}
