package com.cobblegames.clans.claims;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.claims.ShareAccess.PermClass;
import com.cobblegames.clans.claims.ShareAccess.Verdict;
import com.cobblegames.clans.sync.ClanSnapshot;
import io.github.flemmli97.flan.api.ClaimHandler;
import io.github.flemmli97.flan.api.data.IPermissionContainer;
import io.github.flemmli97.flan.api.fabric.PermissionCheckEvent;
import io.github.flemmli97.flan.api.permission.BuiltinPermission;
import io.github.flemmli97.flan.api.permission.ClaimPermission;
import io.github.flemmli97.flan.api.permission.PermissionManager;
import io.github.flemmli97.flan.claim.Claim;
import io.github.flemmli97.flan.config.ConfigHandler;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.ActionResult;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;

/**
 * Flan {@code PermissionCheckEvent.CHECK} listener (Flan-typed: loaded ONLY through {@link FlanSupport}). Runs on the server thread, possibly many
 * times per tick, so: no I/O, no lock, no allocation; players without a clan, servers without shares and edit permissions return before any
 * Flan lookup. Never calls canInteract (the event fires inside it). The decision itself is {@link ShareAccess#decide}.
 * SUCCESS = allow, PASS = Flan decides as usual. We never answer FAIL.
 */
public final class FlanPermissionListener {
    private FlanPermissionListener() {}

    private static volatile boolean warned;

    /** Called reflectively by FlanSupport. */
    public static void register() {
        PermissionCheckEvent.CHECK.register(FlanPermissionListener::check);
    }

    static ActionResult check(ServerPlayerEntity player, Identifier perm, BlockPos pos) {
        try {
            if (player == null || perm == null || pos == null) return ActionResult.PASS;
            SharedClaimIndex index = SharedClaimsState.index();
            if (index.isEmpty()) return ActionResult.PASS;
            ClanSnapshot snap = SharedClaimsState.snapshot();
            boolean real = player.getClass() == ServerPlayerEntity.class; // same test as Flan's own fake-player detection
            if (!ShareAccess.eligible(index, snap, player.getUuid(), real)) return ActionResult.PASS;
            if (perm.equals(BuiltinPermission.EDITCLAIM) || perm.equals(BuiltinPermission.EDITPERMS)) return ActionResult.PASS;

            IPermissionContainer c = ClaimHandler.getPermissionStorage(player.getServerWorld()).getForPermissionCheck(pos);
            if (!(c instanceof Claim claim)) return ActionResult.PASS; // global (unclaimed) area
            boolean sub = claim.isSubclaim() || claim.getSubClaim(pos) != null;
            PermClass pc = classify(player, perm);
            Verdict v = ShareAccess.decide(index, snap, player.getUuid(), real, pc, claim.getClaimID(), claim.getOwner(), sub);
            return v == Verdict.ALLOW ? ActionResult.SUCCESS : ActionResult.PASS;
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                ClansMod.LOGGER.warn("[RiskersClans] error en el permiso de Flan (se deja decidir a Flan): {}", t.toString());
            }
            return ActionResult.PASS;
        }
    }

    private static PermClass classify(ServerPlayerEntity player, Identifier perm) {
        PermissionManager pm = PermissionManager.getInstance();
        if (pm.isGlobalPermission(perm)) return PermClass.GLOBAL;
        if (ConfigHandler.CONFIG.globallyDefined(player.getServerWorld(), perm)) return PermClass.GLOBAL;
        ClaimPermission cp = pm.get(perm);
        if (cp != null && cp.requireExplicitSet) return PermClass.EXPLICIT;
        return PermClass.NORMAL;
    }
}
