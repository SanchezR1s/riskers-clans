package com.cobblegames.clans.claims;

import io.github.flemmli97.flan.api.ClaimHandler;
import io.github.flemmli97.flan.api.data.IPermissionContainer;
import io.github.flemmli97.flan.claim.Claim;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;

/** Flan-typed {@link ClaimLocator}; loaded ONLY through {@link FlanSupport}. Server thread. */
public final class FlanClaimLocator implements ClaimLocator {
    @Override
    public Located locate(ServerPlayerEntity player) {
        ServerWorld world = player.getServerWorld();
        BlockPos pos = player.getBlockPos();
        IPermissionContainer c = ClaimHandler.getPermissionStorage(world).getForPermissionCheck(pos);
        if (!(c instanceof Claim claim)) return Located.NONE;
        boolean viaSub = claim.isSubclaim() || claim.getSubClaim(pos) != null;
        Claim top = claim.isSubclaim() && claim.parentClaim() != null ? claim.parentClaim() : claim;
        String dim = world.getRegistryKey().getValue().toString();
        if (top.isAdminClaim() || top.getOwner() == null) return new Located(Kind.ADMIN, top.getClaimID(), null, dim, "", viaSub);
        String name = "";
        try {
            name = top.getClaimName();
        } catch (RuntimeException ignored) {
            // a claim name with a stray % can break Flan's own formatting; the label falls back to the position
        }
        return new Located(Kind.PLAYER, top.getClaimID(), top.getOwner(), dim, name == null ? "" : name, viaSub);
    }

    @Override
    public Found find(net.minecraft.server.MinecraftServer server, String dimension, java.util.UUID claimId, int x, int y, int z) {
        net.minecraft.util.Identifier id = net.minecraft.util.Identifier.tryParse(dimension);
        if (id == null) return new Found(true, false, null, false);
        ServerWorld world = server.getWorld(net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD, id));
        if (world == null) return new Found(true, false, null, false);
        Claim claim = io.github.flemmli97.flan.claim.ClaimStorage.get(world).getFromUUID(claimId);
        if (claim == null) return new Found(true, false, null, false);
        return new Found(true, true, claim.isAdminClaim() ? null : claim.getOwner(), claim.insideClaim(new BlockPos(x, y, z)));
    }
}
