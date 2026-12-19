package com.cobblegames.clans.command;

import com.cobblegames.clans.claims.ClaimLocator;
import com.cobblegames.clans.claims.SharedClaimService;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.SharedClaim;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;

import java.util.List;
import java.util.function.Supplier;

/**
 * /clan claim compartir | dejar | lista : opt-in sharing of ONE Flan claim with the owner's clan. The locator (Flan) runs on the server thread
 * (in-memory); the write goes through {@link SharedClaimService} and replies from MainThread. Lista reads the published index only.
 */
public final class ClaimCommands {
    private ClaimCommands() {}

    public static LiteralArgumentBuilder<ServerCommandSource> literal(Supplier<ServiceRegistry> sv) {
        LiteralArgumentBuilder<ServerCommandSource> t = CommandManager.literal("claim");
        t.then(CommandManager.literal("compartir").executes(c -> share(sv, c)));
        t.then(CommandManager.literal("dejar").executes(c -> unshare(sv, c)));
        t.then(CommandManager.literal("lista").executes(c -> list(sv, c)));
        t.executes(c -> list(sv, c));
        return t;
    }

    private static int share(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        SharedClaimService svc = svc(sv, SharedClaimService.class);
        if (svc == null) return unavailable(src);
        ClaimLocator loc = svc(sv, ClaimLocator.class);
        if (loc == null) return fail(src, "claim.no_flan");
        if (denyNode(sv, src)) return 0;
        ServerPlayerEntity p = src.getPlayerOrThrow();
        ClaimLocator.Located l = loc.locate(p);
        if (l.kind() == ClaimLocator.Kind.NONE) return fail(src, "claim.not_inside");
        if (l.kind() == ClaimLocator.Kind.ADMIN) return fail(src, "claim.admin");
        if (!a.uuid().equals(l.owner())) return fail(src, "claim.not_owner");
        if (snap(sv).playerOf(a.uuid()).isEmpty()) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NOT_IN_CLAN, ""));
            return 0;
        }
        String label = label(l, p);
        MembershipCommands.reply(src, svc.share(a, l.claimId(), l.dimension(), label), r -> {
            String clan = snap(sv).clanOf(a.uuid()).map(v -> v.name()).orElse("");
            MembershipCommands.say(src, MembershipMessages.text(r.changed() ? "ok.claim_shared" : "ok.claim_already", "claim", r.claim().label(), "clan", clan));
            if (l.viaSubclaim()) MembershipCommands.say(src, MembershipMessages.text("ok.claim_sub_note"));
        });
        return 1;
    }

    private static int unshare(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        SharedClaimService svc = svc(sv, SharedClaimService.class);
        if (svc == null) return unavailable(src);
        ClaimLocator loc = svc(sv, ClaimLocator.class);
        if (loc == null) return fail(src, "claim.no_flan");
        if (denyNode(sv, src)) return 0;
        ClaimLocator.Located l = loc.locate(src.getPlayerOrThrow());
        if (l.kind() == ClaimLocator.Kind.NONE) return fail(src, "claim.not_inside");
        if (l.claimId() == null) return fail(src, "claim.admin");
        MembershipCommands.reply(src, svc.unshare(a, l.claimId()),
                r -> MembershipCommands.say(src, MembershipMessages.text("ok.claim_unshared", "claim", r.label())));
        return 1;
    }

    private static int list(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        SharedClaimService svc = svc(sv, SharedClaimService.class);
        if (svc == null) return unavailable(src);
        List<SharedClaim> mine = svc.index().ownedBy(a.uuid());
        if (mine.isEmpty()) {
            MembershipCommands.say(src, MembershipMessages.text("view.claim_none"));
            return 1;
        }
        MembershipCommands.say(src, MembershipMessages.text("view.claim_header", "n", mine.size()));
        ClanSnapshot s = snap(sv);
        for (SharedClaim sc : mine) {
            String clan = s.clan(sc.clanId()).map(v -> v.name()).orElse("?");
            MembershipCommands.say(src, MembershipMessages.text("view.claim_line", "claim", sc.label(), "dim", MembershipMessages.label("dimension.", sc.dimension(), sc.dimension()), "clan", clan));
        }
        return 1;
    }

    private static String label(ClaimLocator.Located l, ServerPlayerEntity p) {
        String n = l.name() == null ? "" : l.name().trim();
        int max = MembershipMessages.intWord("claim.label_max", 60, 8, 255);
        if (!n.isEmpty()) return n.length() > max ? n.substring(0, max) : n;
        return MembershipMessages.line("claim.default_label", "x", p.getBlockX(), "z", p.getBlockZ());
    }

    private static int fail(ServerCommandSource src, String key) {
        MembershipCommands.say(src, MembershipMessages.text(key));
        return 0;
    }

    private static int unavailable(ServerCommandSource src) {
        MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NODE_READ_ONLY, ""));
        return 0;
    }

    private static boolean denyNode(Supplier<ServiceRegistry> sv, ServerCommandSource src) {
        SyncService sync = svc(sv, SyncService.class);
        NodeState st = sync == null ? NodeState.BOOTING : sync.state();
        if (st == NodeState.READY) return false;
        MembershipCommands.say(src, MembershipMessages.error(st == NodeState.READ_ONLY ? ErrorCode.NODE_READ_ONLY : ErrorCode.MAINTENANCE, ""));
        return true;
    }

    private static <S> S svc(Supplier<ServiceRegistry> sv, Class<S> type) {
        ServiceRegistry r = sv.get();
        return r == null ? null : r.find(type).orElse(null);
    }

    private static ClanSnapshot snap(Supplier<ServiceRegistry> sv) {
        SnapshotHolder h = svc(sv, SnapshotHolder.class);
        return h == null ? ClanSnapshot.EMPTY : h.get();
    }
}
