package com.cobblegames.clans.command;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.Actor;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.ErrorCode;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Result;
import com.cobblegames.clans.node.MainThread;
import com.cobblegames.clans.node.NodeMode;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.shop.ShopCatalog;
import com.cobblegames.clans.shop.ShopRules;
import com.cobblegames.clans.shop.ShopService;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.sync.SyncService;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.suggestion.SuggestionProvider;
import net.minecraft.command.CommandSource;
import net.minecraft.command.argument.IdentifierArgumentType;
import net.minecraft.entity.ItemEntity;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.server.command.CommandManager;
import net.minecraft.server.command.ServerCommandSource;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/**
 * /clan tienda [precio &lt;bloque&gt; | comprar &lt;bloque&gt; &lt;cantidad&gt; [confirmar]] (0.1.8). The leader and officers pay building blocks from the
 * clan bank at the server block shop's price. Server thread: catalogue lookups (volatile map), the item registry, the hand-over. The charge is
 * one transaction on the DB thread ({@link ShopService}); the reply comes back through MainThread.apply. Nothing here blocks.
 */
public final class ShopCommands {
    private ShopCommands() {}

    public static LiteralArgumentBuilder<ServerCommandSource> literal(String name, Supplier<ServiceRegistry> sv, NodeMode mode) {
        SuggestionProvider<ServerCommandSource> blocks = (ctx, b) -> {
            ShopCatalog cat = svc(sv, ShopCatalog.class);
            return cat == null ? b.buildFuture() : CommandSource.suggestMatching(cat.entries().keySet(), b);
        };
        LiteralArgumentBuilder<ServerCommandSource> t = CommandManager.literal(name);
        t.executes(c -> info(sv, c));
        t.then(CommandManager.literal("precio")
                .then(CommandManager.argument("bloque", IdentifierArgumentType.identifier()).suggests(blocks)
                        .executes(c -> price(sv, c, 64))
                        .then(CommandManager.argument("cantidad", IntegerArgumentType.integer(1, ShopRules.HARD_MAX_UNITS))
                                .executes(c -> price(sv, c, IntegerArgumentType.getInteger(c, "cantidad"))))));
        t.then(CommandManager.literal("comprar")
                .then(CommandManager.argument("bloque", IdentifierArgumentType.identifier()).suggests(blocks)
                        .then(CommandManager.argument("cantidad", IntegerArgumentType.integer(1, ShopRules.HARD_MAX_UNITS))
                                .executes(c -> buy(sv, c, mode, false))
                                .then(CommandManager.literal("confirmar").executes(c -> buy(sv, c, mode, true))))));
        return t;
    }

    private static int info(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanSettings st = settings(sv);
        if (!ShopRules.enabled(st)) return failKey(src, "shop.disabled");
        ClanSnapshot snap = snap(sv);
        PlayerClanView mine = snap.players().get(a.uuid());
        if (mine == null) return fail(src, ErrorCode.NOT_IN_CLAN, "");
        ClanView v = snap.clans().get(mine.clanId());
        ShopCatalog cat = svc(sv, ShopCatalog.class);
        MembershipCommands.say(src, MembershipMessages.text("shop.header"));
        MembershipCommands.say(src, MembershipMessages.text("shop.info", "bloques", cat == null ? 0 : cat.entries().size(),
                "total", v == null ? "0" : ClanCommands.fmt(v.bankTotal())));
        MembershipCommands.say(src, MembershipMessages.text(ShopRules.canBuy(st, mine.role()) ? "shop.how" : "shop.how_member"));
        return 1;
    }

    private static int price(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, int units) throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        MembershipCommands.actor(src);
        if (!ShopRules.enabled(settings(sv))) return failKey(src, "shop.disabled");
        ShopService shop = svc(sv, ShopService.class);
        ShopCatalog cat = svc(sv, ShopCatalog.class);
        if (shop == null || cat == null) return fail(src, ErrorCode.NODE_READ_ONLY, "");
        String id = IdentifierArgumentType.getIdentifier(c, "bloque").toString();
        ShopCatalog.Entry e = cat.find(id);
        Result<Long> q = shop.quote(id, units);
        if (e == null || q instanceof Result.Err<Long>) {
            if (q instanceof Result.Err<Long> err) MembershipCommands.sayError(src, err);
            return 0;
        }
        MembershipCommands.say(src, MembershipMessages.text("shop.price", "bloque", e.name(), "cantidad", units,
                "coste", ClanCommands.fmt(((Result.Ok<Long>) q).value())));
        return 1;
    }

    private static int buy(Supplier<ServiceRegistry> sv, CommandContext<ServerCommandSource> c, NodeMode mode, boolean confirmed)
            throws CommandSyntaxException {
        ServerCommandSource src = c.getSource();
        Actor a = MembershipCommands.actor(src);
        ClanSettings st = settings(sv);
        if (!ShopRules.enabled(st)) return failKey(src, "shop.disabled");
        if (denyNode(sv, src, mode)) return 0;
        ShopService shop = svc(sv, ShopService.class);
        ShopCatalog cat = svc(sv, ShopCatalog.class);
        if (shop == null || cat == null) return fail(src, ErrorCode.MAINTENANCE, "");
        ClanSnapshot snap = snap(sv);
        PlayerClanView mine = snap.players().get(a.uuid());
        if (mine == null) return fail(src, ErrorCode.NOT_IN_CLAN, "");
        if (!ShopRules.canBuy(st, mine.role())) return fail(src, ErrorCode.NO_PERMISSION, "shop_role");
        Identifier ident = IdentifierArgumentType.getIdentifier(c, "bloque");
        String id = ident.toString();
        int units = IntegerArgumentType.getInteger(c, "cantidad");
        ShopCatalog.Entry e = cat.find(id);
        // the item must exist on THIS server too (a menu may list a block of a mod that is not installed here)
        if (e == null || !Registries.ITEM.containsId(ident)) return fail(src, ErrorCode.NOT_FOUND, "shop_item");
        Result<Long> q = shop.quote(id, units);
        if (q instanceof Result.Err<Long> err) {
            MembershipCommands.sayError(src, err);
            return 0;
        }
        long cost = ((Result.Ok<Long>) q).value();
        // Refuse what does not fit BEFORE charging: overflow would be dropped on the ground, where an item-clear task or the 5 min despawn can
        // delete it. The drop in deliver() stays only as the fallback for an inventory that changed between this check and the hand-over.
        ServerPlayerEntity buyer = src.getPlayerOrThrow();
        int room = freeUnits(buyer, ident);
        if (units > room) {
            MembershipCommands.say(src, MembershipMessages.text("shop.err.space", "cantidad", units, "caben", room));
            return 0;
        }
        if (!confirmed) {
            ClanView v = snap.clans().get(mine.clanId());
            MembershipCommands.say(src, MembershipMessages.text("shop.confirm", "bloque", e.name(), "cantidad", units, "coste", ClanCommands.fmt(cost),
                    "total", v == null ? "0" : ClanCommands.fmt(v.bankTotal()), "comando", "/clan tienda comprar " + id + " " + units + " confirmar"));
            return 1;
        }
        MainThread.apply(shop.buy(a, id, units), r -> {
            if (r instanceof Result.Err<ShopService.Receipt> err) {
                if (err.code() == ErrorCode.INSUFFICIENT_FUNDS) MembershipCommands.say(src, MembershipMessages.text("shop.err.funds", "coste", ClanCommands.fmt(cost)));
                else MembershipCommands.sayError(src, err);
                return;
            }
            ShopService.Receipt rc = ((Result.Ok<ShopService.Receipt>) r).value();
            ServerPlayerEntity p = src.getServer().getPlayerManager().getPlayer(a.uuid());
            if (p == null || p.isRemoved() || !deliver(p, ident, rc.units())) {
                // buyer gone (or the item vanished) between the charge and the hand-over: put the money back
                MainThread.apply(shop.refund(rc, "undelivered"), x -> { }, x -> { });
                if (p != null) MembershipCommands.say(src, MembershipMessages.text("shop.refunded", "coste", ClanCommands.fmt(rc.cost())));
                return;
            }
            MembershipCommands.say(src, MembershipMessages.text("shop.bought", "bloque", rc.name(), "cantidad", rc.units(),
                    "coste", ClanCommands.fmt(rc.cost()), "total", ClanCommands.fmt(rc.bankAfter())));
            ClansMod.LOGGER.info("[RiskersClans] tienda del clan: {} compro {} x {} por {} (clan {}, op {})", a.name(), rc.units(), rc.item(),
                    rc.cost(), rc.clanId(), rc.opId());
            if (ShopRules.announces(settings(sv), rc.cost())) {
                Notifier n = svc(sv, Notifier.class);
                if (n != null) n.toClan(rc.clanId(), MembershipMessages.text("shop.announce", "jugador", a.name(), "bloque", rc.name(),
                        "cantidad", rc.units(), "coste", ClanCommands.fmt(rc.cost()), "total", ClanCommands.fmt(rc.bankAfter())));
            }
        }, e2 -> MembershipCommands.say(src, MembershipMessages.error(ErrorCode.INTERNAL, "")));
        return 1;
    }

    /** Server thread. How many units of the item fit in the 36 main slots right now (empty slots + room left in stacks of the same item). */
    static int freeUnits(ServerPlayerEntity p, Identifier ident) {
        if (!Registries.ITEM.containsId(ident)) return 0;
        ItemStack probe = new ItemStack(Registries.ITEM.get(ident));
        if (probe.isEmpty()) return 0;
        int max = Math.max(1, probe.getMaxCount());
        List<ItemStack> main = p.getInventory().main;
        int[] slots = new int[main.size()];
        for (int i = 0; i < slots.length; i++) {
            ItemStack s = main.get(i);
            slots[i] = s.isEmpty() ? 0 : (ItemStack.areItemsAndComponentsEqual(s, probe) ? s.getCount() : -1);
        }
        return ShopRules.capacity(max, slots);
    }

    /** Server thread. Inventory first, the rest dropped at the buyer's feet as HIS items (like /give). @return false when nothing could be given. */
    static boolean deliver(ServerPlayerEntity p, Identifier ident, int units) {
        if (!Registries.ITEM.containsId(ident)) return false;
        Item item = Registries.ITEM.get(ident);
        int max = Math.max(1, new ItemStack(item).getMaxCount());
        List<ItemStack> stacks = new ArrayList<>();
        for (int left = units; left > 0; left -= max) stacks.add(new ItemStack(item, Math.min(max, left)));
        for (ItemStack stack : stacks) {
            if (stack.isEmpty()) return false;   // an item that cannot be stacked into existence (air): refund
        }
        for (ItemStack stack : stacks) {
            boolean all = p.getInventory().insertStack(stack);
            if (all && stack.isEmpty()) continue;
            ItemEntity dropped = p.dropItem(stack, false);
            if (dropped != null) {
                dropped.resetPickupDelay();
                dropped.setOwner(p.getUuid());
            }
        }
        p.currentScreenHandler.sendContentUpdates();
        return true;
    }

    // ------------------------------------------------------------------------------------------------ plumbing

    private static boolean denyNode(Supplier<ServiceRegistry> sv, ServerCommandSource src, NodeMode mode) {
        if (!mode.allowsWrites) {
            MembershipCommands.say(src, MembershipMessages.error(ErrorCode.NODE_READ_ONLY, ""));
            return true;
        }
        SyncService sync = svc(sv, SyncService.class);
        NodeState st = sync == null ? NodeState.BOOTING : sync.state();
        if (st == NodeState.READY) return false;
        MembershipCommands.say(src, MembershipMessages.error(st == NodeState.READ_ONLY ? ErrorCode.NODE_READ_ONLY : ErrorCode.MAINTENANCE, ""));
        return true;
    }

    private static int fail(ServerCommandSource src, ErrorCode code, String detail) {
        MembershipCommands.say(src, MembershipMessages.error(code, detail));
        return 0;
    }

    private static int failKey(ServerCommandSource src, String key) {
        MembershipCommands.say(src, MembershipMessages.text(key));
        return 0;
    }

    private static ClanSettings settings(Supplier<ServiceRegistry> sv) {
        SettingsHolder h = svc(sv, SettingsHolder.class);
        return h == null ? ClanSettings.defaults() : h.get();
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
