package com.cobblegames.clans.display;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.node.NodeState;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.tag.TagDrafts;
import com.cobblegames.clans.tag.TagService;
import com.mojang.authlib.GameProfile;
import eu.pb4.placeholders.api.PlaceholderContext;
import eu.pb4.placeholders.api.PlaceholderResult;
import eu.pb4.placeholders.api.Placeholders;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;
import net.minecraft.util.UserCache;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Registers EVERY key of {@link PlaceholderKeys} (namespace riskers_clans) with pb4 Placeholders. Callbacks run on whatever thread asks
 * (TAB, Carbon, Ceremony, the server thread): they only read the immutable snapshot through {@link PlaceholderValues} and always answer a
 * string. On any failure the answer is the EMPTY string, never {@code PlaceholderResult.invalid()} (which would leak raw percent text).
 */
public final class PlaceholderRegistrar implements ClanPlaceholders {
    private final Supplier<TagService> tags;
    private final Supplier<TagDrafts> drafts;
    private final Supplier<NodeState> nodeState;
    private volatile boolean registered;
    private volatile java.util.function.Predicate<UUID> nameTag = u -> true;

    /** Set before {@link #register}. */
    public void nameTagGate(java.util.function.Predicate<UUID> allowed) { this.nameTag = allowed; }

    public PlaceholderRegistrar(Supplier<TagService> tags, Supplier<TagDrafts> drafts, Supplier<NodeState> nodeState) {
        this.tags = tags;
        this.drafts = drafts;
        this.nodeState = nodeState;
    }

    @Override
    public synchronized void register(SnapshotHolder snapshot, SettingsHolder settings, ConfigManager config) {
        if (registered) return;
        PlaceholderValues values = new PlaceholderValues(snapshot, settings, config::current, tags, drafts, nodeState,
                () -> System.currentTimeMillis() / 1000L);
        values.nameTagGate(nameTag);
        for (String key : PlaceholderKeyList.all()) {
            Identifier id = Identifier.of(PlaceholderKeys.NAMESPACE, key);
            Placeholders.register(id, (ctx, arg) -> {
                try {
                    String v = values.value(key, arg, viewer(ctx), namesOf(ctx));
                    return PlaceholderResult.value(v == null ? "" : v);
                } catch (Throwable t) {
                    return PlaceholderResult.value("");
                }
            });
        }
        registered = true;
        ClansMod.LOGGER.info("[RiskersClans] {} placeholders riskers_clans:* registrados", PlaceholderKeyList.all().size());
    }

    private static UUID viewer(PlaceholderContext ctx) {
        if (ctx.player() != null) return ctx.player().getUuid();
        GameProfile gp = ctx.gameProfile();
        return gp == null ? null : gp.getId();
    }

    /** Name lookup through the in-memory user cache (concurrent map, no disk access on a lookup by uuid). */
    private static Function<UUID, String> namesOf(PlaceholderContext ctx) {
        MinecraftServer server = ctx.server();
        return uuid -> {
            try {
                UserCache cache = server == null ? null : server.getUserCache();
                if (cache == null) return "";
                Optional<GameProfile> p = cache.getByUuid(uuid);
                return p.map(GameProfile::getName).orElse("");
            } catch (Throwable t) {
                return "";
            }
        };
    }
}
