package com.cobblegames.clans.tag;

import com.cobblegames.clans.peer.LuckPermsPort;
import net.luckperms.api.LuckPerms;
import net.luckperms.api.LuckPermsProvider;
import net.luckperms.api.context.ImmutableContextSet;
import net.luckperms.api.model.group.Group;
import net.luckperms.api.model.user.User;
import net.luckperms.api.node.Node;
import net.luckperms.api.node.matcher.NodeMatcher;
import net.luckperms.api.query.QueryOptions;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * LuckPerms API behind {@link LuckPermsPort}. Instantiated REFLECTIVELY by PeerLoader (public no-arg constructor) only when the luckperms
 * mod is loaded, so a node without LuckPerms never links these classes. Every call is async on LuckPerms own executor; nothing here
 * blocks or touches the server thread.
 *
 * <p>Rank resolution: the user is loaded (offline users included) and the groups it inherits in the configured context are intersected
 * with {@code tierGroups} (rank key to LP group name); the highest rank on the ladder wins. The context defaults to {@code server=survival}
 * (where the perks live) and can be overridden with the reserved key {@code "_context": "server=survival"} inside clan_settings.tierGroups.
 */
public final class LuckPermsPortImpl implements LuckPermsPort {
    /** Rank ladder, lowest to highest (audit of ranks). */
    static final List<String> LADDER = List.of("aprendiz", "experto", "elite", "pro", "maestro", "leyenda", "titan");
    private static final Duration TEMP_NODE_TTL = Duration.ofHours(1);

    public LuckPermsPortImpl() {}

    private LuckPerms lp() { return LuckPermsProvider.get(); }

    @Override
    public boolean available() {
        try {
            lp();
            return true;
        } catch (Throwable t) { // IllegalStateException while LP is not loaded yet, NoClassDefFoundError without the mod
            return false;
        }
    }

    // ---------------------------------------------------------------- rank
    @Override
    public CompletableFuture<Optional<String>> paidRankGroup(UUID user, Map<String, String> tierGroups) {
        try {
            if (tierGroups == null || tierGroups.keySet().stream().allMatch(k -> k.startsWith("_"))) return CompletableFuture.completedFuture(Optional.empty());
            QueryOptions options = QueryOptions.contextual(contextOf(tierGroups));
            return lp().getUserManager().loadUser(user).thenApply(u -> highestRank(u, tierGroups, options));
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    @Override
    public CompletableFuture<Optional<String>> paidRankGroupLoaded(UUID user, Map<String, String> tierGroups) {
        try {
            User loaded = lp().getUserManager().getUser(user);
            if (loaded == null) return paidRankGroup(user, tierGroups);
            if (tierGroups == null || tierGroups.keySet().stream().allMatch(k -> k.startsWith("_"))) return CompletableFuture.completedFuture(Optional.empty());
            return CompletableFuture.completedFuture(highestRank(loaded, tierGroups, QueryOptions.contextual(contextOf(tierGroups))));
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    private static ImmutableContextSet contextOf(Map<String, String> tierGroups) {
        var cm = com.cobblegames.clans.ClansMod.config();
        var cc = cm == null ? null : cm.current();
        String dflt = cc == null || cc.luckperms == null ? "server=survival" : cc.luckperms.defaultContext;
        String raw = tierGroups.getOrDefault("_context", dflt);
        int eq = raw.indexOf('=');
        if (eq <= 0) return ImmutableContextSet.of("server", "survival");
        net.luckperms.api.context.MutableContextSet set = net.luckperms.api.context.MutableContextSet.create();
        for (String pair : raw.split(";")) {
            int e = pair.indexOf('=');
            if (e > 0) set.add(pair.substring(0, e).trim(), pair.substring(e + 1).trim());
        }
        return set.isEmpty() ? ImmutableContextSet.of("server", "survival") : set.immutableCopy();
    }

    private static Optional<String> highestRank(User u, Map<String, String> tierGroups, QueryOptions options) {
        Collection<Group> groups = u.getInheritedGroups(options);
        List<String> names = new ArrayList<>(groups.size());
        for (Group g : groups) names.add(g.getName().toLowerCase(Locale.ROOT));
        return RankLadder.pick(names, tierGroups, RankLadder.ladderOf(tierGroups, LADDER));
    }

    // ---------------------------------------------------------------- temporary nodes (Courier send trick)
    @Override
    public CompletableFuture<Boolean> grantNode(UUID user, String node) {
        try {
            return lp().getUserManager().loadUser(user).thenCompose(u -> {
                u.data().add(net.luckperms.api.node.types.PermissionNode.builder(node).expiry(TEMP_NODE_TTL).build());
                return lp().getUserManager().saveUser(u).thenApply(v -> true);
            }).exceptionally(t -> false);
        } catch (Throwable t) {
            return CompletableFuture.completedFuture(false);
        }
    }

    @Override
    public CompletableFuture<Boolean> revokeNode(UUID user, String node) {
        try {
            return lp().getUserManager().loadUser(user).thenCompose(u -> {
                u.data().clear(n -> n.getKey().equals(node));
                return lp().getUserManager().saveUser(u).thenApply(v -> true);
            }).exceptionally(t -> false);
        } catch (Throwable t) {
            return CompletableFuture.completedFuture(false);
        }
    }

    @Override
    public CompletableFuture<Integer> sweepNodes(String prefix) {
        try {
            NodeMatcher<Node> matcher = NodeMatcher.keyStartsWith(prefix);
            CompletableFuture<Map<UUID, Collection<Node>>> found = lp().getUserManager().searchAll(matcher);
            return found.thenCompose(map -> {
                CompletableFuture<Integer> acc = CompletableFuture.completedFuture(0);
                for (Map.Entry<UUID, Collection<Node>> e : map.entrySet()) {
                    final UUID id = e.getKey();
                    final int count = e.getValue().size();
                    acc = acc.thenCompose(total -> lp().getUserManager().loadUser(id).thenCompose(u -> {
                        u.data().clear(n -> n.getKey().startsWith(prefix));
                        return lp().getUserManager().saveUser(u).thenApply(v -> total + count);
                    }).exceptionally(t -> total));
                }
                return acc;
            });
        } catch (Throwable t) {
            return CompletableFuture.failedFuture(t);
        }
    }

    @Override
    public CompletableFuture<Boolean> visible(UUID user, String node) {
        try {
            return lp().getUserManager().loadUser(user)
                    .thenApply(u -> u.getCachedData().getPermissionData().checkPermission(node).asBoolean())
                    .exceptionally(t -> false);
        } catch (Throwable t) {
            return CompletableFuture.completedFuture(false);
        }
    }
}
