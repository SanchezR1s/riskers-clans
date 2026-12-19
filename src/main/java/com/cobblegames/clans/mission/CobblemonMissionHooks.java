package com.cobblegames.clans.mission;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.model.MissionType;
import com.cobblegames.clans.peer.CobblemonPort;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.network.ServerPlayerEntity;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * Implements peer.CobblemonPort. Only loaded (reflectively, by PeerLoader) when Cobblemon is present AND config missions.enabled on a node that counts
 * missions. Event names come from the PUBLIC Cobblemon 1.8.x API (CobblemonEvents.*), never from Matcha jars:
 * <ul>
 *   <li>POKEMON_CAPTURED (wild captures) to CAPTURADORES, shiny and legendary weights, and to EXPLORADORES once per distinct species/form a week</li>
 *   <li>BATTLE_VICTORY: vs NPC trainers to ENTRENADORES, vs wild (not a capture) to SALVAJES, vs another player to DUELISTAS</li>
 *   <li>HATCH_EGG_POST to CRIADORES, EVOLUTION_COMPLETE to EVOLUCIONADORES (original trainer must be the player)</li>
 * </ul>
 * Everything is reached by reflection (cached Method objects, no compile dependency, a missing event only disables that one hook) and every handler
 * does O(1) work, then calls the sink, which only bumps counters. Subscribing is done by the caller on the SERVER thread. Handlers swallow every
 * Throwable: a bug here must never reach Cobblemon's event bus.
 */
public final class CobblemonMissionHooks implements CobblemonPort {
    private static final String EVENTS = "com.cobblemon.mod.common.api.events.CobblemonEvents";
    private static final String OBSERVABLE = "com.cobblemon.mod.common.api.reactive.Observable";
    private static final String PRIORITY = "com.cobblemon.mod.common.api.Priority";

    /** Weights relative to pointsPerEvent (design 6.3 with a 2 PtC capture: shiny 40, legendary/mythical/UB 20). */
    static final int SHINY_WEIGHT = 20;
    static final int LEGENDARY_WEIGHT = 10;

    private static final Method MISSING;
    static {
        Method m = null;
        try { m = Object.class.getMethod("hashCode"); } catch (NoSuchMethodException ignored) { }
        MISSING = m;
    }
    private static final ConcurrentHashMap<String, Method> METHODS = new ConcurrentHashMap<>();
    private static final AtomicInteger ERRORS = new AtomicInteger();

    @Override
    public boolean available() {
        try {
            Class.forName(EVENTS, false, CobblemonMissionHooks.class.getClassLoader());
            return FabricLoader.getInstance().isModLoaded("cobblemon");
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public void registerMissionHooks(MissionEventSink sink) {
        Class<?> events;
        try {
            events = Class.forName(EVENTS);
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] Cobblemon sin CobblemonEvents, misiones sin hooks: {}", t.toString());
            return;
        }
        int ok = 0;
        if (subscribe(events, "POKEMON_CAPTURED", e -> safe(() -> onCaptured(sink, e)))) ok++;
        if (subscribe(events, "BATTLE_VICTORY", e -> safe(() -> onVictory(sink, e)))) ok++;
        if (subscribe(events, "HATCH_EGG_POST", e -> safe(() -> onHatch(sink, e)))) ok++;
        if (subscribe(events, "EVOLUTION_COMPLETE", e -> safe(() -> onEvolution(sink, e)))) ok++;
        ClansMod.LOGGER.info("[RiskersClans] hooks de misiones de Cobblemon: {}/4 registrados", ok);
    }

    // ------------------------------------------------------------------ handlers

    private static void onCaptured(MissionEventSink sink, Object e) {
        Object p = call(e, "getPlayer");
        if (!(p instanceof ServerPlayerEntity sp)) return;
        Object pk = call(e, "getPokemon");
        UUID pid = uuidOf(call(pk, "getUuid"));
        int weight = 1;
        if (Boolean.TRUE.equals(call(pk, "getShiny"))) weight = sink.shinyWeight();
        else if (isRare(pk)) weight = sink.legendaryWeight();
        sink.record(sp.getUuid(), MissionType.CAPTURADORES, weight, pid == null ? 0L : DedupKeys.of(pid));
        String form = speciesFormKey(pk);
        if (form != null) sink.record(sp.getUuid(), MissionType.EXPLORADORES, 1, DedupKeys.of(sp.getUuid(), form));
    }

    /**
     * EXPLORADORES since 0.1.6.2 = one credit per DISTINCT species/form a player captures in the week (clan_event_dedup is keyed by week).
     * The old source, POKEDEX_DATA_CHANGED_POST, never reached this hook on survival (0 credits in 19 clans, weeks 10-19 and 10-26) and could
     * never score for a player with a complete Pokédex anyway (owner 11-01). Key = "namespace:species#form".
     */
    static String speciesFormKey(Object pokemon) {
        Object species = call(pokemon, "getSpecies");
        Object id = call(species, "getResourceIdentifier");
        if (id == null) return null;
        Object form = call(call(pokemon, "getForm"), "getName");
        return id + "#" + (form == null ? "" : form.toString().toLowerCase(Locale.ROOT));
    }

    private static void onVictory(MissionEventSink sink, Object e) {
        Object winners = call(e, "getWinners");
        Object losers = call(e, "getLosers");
        if (!(winners instanceof Iterable<?> wi) || !(losers instanceof Iterable<?> li)) return;
        boolean wasCapture = Boolean.TRUE.equals(call(e, "getWasWildCapture"));
        UUID battleId = uuidOf(call(call(e, "getBattle"), "getBattleId"));
        boolean loserNpc = false, loserWild = false;
        List<UUID> loserPlayers = new ArrayList<>(2);
        for (Object a : li) {
            String type = actorType(a);
            if ("NPC".equals(type)) loserNpc = true;
            else if ("WILD".equals(type)) loserWild = true;
            else if ("PLAYER".equals(type)) loserPlayers.addAll(playerUuids(a));
        }
        for (Object a : wi) {
            if (!"PLAYER".equals(actorType(a))) continue;
            for (UUID w : playerUuids(a)) {
                long key = battleId == null ? 0L : DedupKeys.of(battleId, w);
                if (loserNpc) sink.record(w, MissionType.ENTRENADORES, 1, key);
                else if (loserWild && !wasCapture) sink.record(w, MissionType.SALVAJES, 1, key);
                for (UUID l : loserPlayers) {
                    long pk = battleId == null ? 0L : DedupKeys.of(battleId, w, l);
                    if (sink instanceof LongAdderMissionSink ls) ls.recordPvp(w, l, pk);
                    else sink.record(w, MissionType.DUELISTAS, 1, pk);
                }
            }
        }
    }

    private static void onHatch(MissionEventSink sink, Object e) {
        Object p = call(e, "getPlayer");
        if (!(p instanceof ServerPlayerEntity sp)) return;
        Object pk = call(e, "getPokemon");
        if (!trainerMatches(pk, sp.getUuid())) return;
        UUID pid = uuidOf(call(pk, "getUuid"));
        sink.record(sp.getUuid(), MissionType.CRIADORES, 1, pid == null ? 0L : DedupKeys.of(pid));
    }

    private static void onEvolution(MissionEventSink sink, Object e) {
        Object pk = call(e, "getPokemon");
        Object owner = call(pk, "getOwnerPlayer");
        UUID ownerId = owner instanceof ServerPlayerEntity sp ? sp.getUuid() : uuidOf(call(pk, "getOwnerUUID"));
        if (ownerId == null || !trainerMatches(pk, ownerId)) return;
        UUID pid = uuidOf(call(pk, "getUuid"));
        sink.record(ownerId, MissionType.EVOLUCIONADORES, 1, pid == null ? 0L : DedupKeys.of(pid));
    }


    // ------------------------------------------------------------------ helpers

    private static boolean isRare(Object pokemon) {
        Object species = call(pokemon, "getSpecies");
        Object labels = call(species, "getLabels");
        if (!(labels instanceof Collection<?> c)) return false;
        for (Object l : c) {
            String s = String.valueOf(l).toLowerCase(Locale.ROOT);
            if (s.equals("legendary") || s.equals("mythical") || s.equals("ultra_beast")) return true;
        }
        return false;
    }

    /** Original-trainer rule [?]: PLAYER type must name this player; NPC means received from an NPC; NONE/unknown is accepted. */
    static boolean trainerMatches(Object pokemon, UUID player) {
        Object type = call(pokemon, "getOriginalTrainerType");
        String t = type instanceof Enum<?> en ? en.name() : "";
        if (t.equals("NPC")) return false;
        if (!t.equals("PLAYER")) return true;
        Object ot = call(pokemon, "getOriginalTrainer");
        return ot != null && ot.toString().equalsIgnoreCase(player.toString());
    }

    private static String actorType(Object actor) {
        Object t = call(actor, "getType");
        return t instanceof Enum<?> en ? en.name() : "";
    }

    private static List<UUID> playerUuids(Object actor) {
        List<UUID> out = new ArrayList<>(2);
        Object it = call(actor, "getPlayerUUIDs");
        if (it instanceof Iterable<?> i) for (Object o : i) if (o instanceof UUID u) out.add(u);
        return out;
    }

    private static UUID uuidOf(Object o) { return o instanceof UUID u ? u : null; }

    /** Cached no-arg reflective getter; null on any failure. */
    static Object call(Object target, String name) {
        if (target == null) return null;
        Class<?> c = target.getClass();
        String key = c.getName() + "#" + name;
        Method m = METHODS.get(key);
        if (m == null) {
            try {
                m = c.getMethod(name);
            } catch (NoSuchMethodException | SecurityException ex) {
                m = MISSING;
            }
            METHODS.put(key, m);
        }
        if (m == MISSING) return null;
        try {
            return m.invoke(target);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean subscribe(Class<?> events, String field, Consumer<Object> handler) {
        try {
            Object observable = events.getField(field).get(null);
            Class<?> prio = Class.forName(PRIORITY);
            Object normal = prio.getField("NORMAL").get(null);
            Method sub = Class.forName(OBSERVABLE).getMethod("subscribe", prio, Consumer.class);
            sub.invoke(observable, normal, handler);
            return true;
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] no se pudo suscribir {}: {}", field, t.toString());
            return false;
        }
    }

    private static void safe(Runnable r) {
        try {
            r.run();
        } catch (Throwable t) {
            if (ERRORS.incrementAndGet() <= 5) ClansMod.LOGGER.warn("[RiskersClans] hook de mision: {}", t.toString());
        }
    }
}
