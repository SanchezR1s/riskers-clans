package com.cobblegames.clans.home;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

/**
 * Warm-up, cooldown and the final teleport of /clan base. SERVER THREAD ONLY, no I/O. There is no per-tick hook: while at least one player is
 * warming up the engine re-arms ONE timer every {@link #STEP_MS} (the timer thread only posts to the server thread); with nobody warming up
 * nothing runs at all.
 * <p>A warm-up is cancelled when the player moves farther than the tolerance, changes dimension, takes damage (health drops or a new hit
 * lands), enters a Cobblemon battle, dies or disconnects. A cancelled or refused teleport does not start the cooldown.
 */
public final class HomeTeleports {
    public static final long STEP_MS = 250L;

    public enum Start { WARMING, INSTANT, PENDING, COOLDOWN, REFUSED }

    /** {@code arg}: cooldown seconds left for COOLDOWN, the warm-up length for WARMING; {@code key}: the refusal key for REFUSED. */
    public record Started(Start kind, long arg, String key) {}

    /** Per-use numbers, read from the live settings when the player runs the command. */
    public record Params(int warmupSeconds, double tolerance, int cooldownSeconds, boolean bypass) {}

    private static final class Pending {
        final ClanHome home;
        final Params params;
        final Function<UUID, String> finalCheck;
        final double x, y, z;
        final String dimension;
        final long endMs;
        float lastHealth;
        int lastHurt;
        long lastShownSec = -1;

        Pending(ClanHome home, Params params, Function<UUID, String> finalCheck, HomePort.Sample s, long endMs) {
            this.home = home;
            this.params = params;
            this.finalCheck = finalCheck;
            this.x = s.x();
            this.y = s.y();
            this.z = s.z();
            this.dimension = s.dimension();
            this.endMs = endMs;
            this.lastHealth = s.health();
            this.lastHurt = s.hurtTime();
        }
    }

    private final HomePort port;
    private final Map<UUID, Pending> pending = new HashMap<>();
    private final Map<UUID, Long> cooldownUntil = new HashMap<>();
    private boolean armed;

    public HomeTeleports(HomePort port) { this.port = port; }

    public int pendingCount() { return pending.size(); }

    /** Seconds left of the player cooldown (0 = free). */
    public long cooldownLeft(UUID player) {
        Long until = cooldownUntil.get(player);
        if (until == null) return 0;
        long left = until - port.nowMs();
        if (left <= 0) {
            cooldownUntil.remove(player);
            return 0;
        }
        return (left + 999) / 1000;
    }

    public boolean isWarming(UUID player) { return pending.containsKey(player); }

    /** Drops the player warm-up and cooldown (logout). */
    public void forget(UUID player) {
        pending.remove(player);
        cooldownUntil.remove(player);
    }

    /** @param finalCheck runs right before the teleport (battle, blocked dimension, claim): a catalogue key = refuse, null = go */
    public Started start(UUID player, ClanHome home, Params prm, Function<UUID, String> finalCheck) {
        if (pending.containsKey(player)) return new Started(Start.PENDING, 0, "");
        if (cooldownUntil.size() > 512) { long t = port.nowMs(); cooldownUntil.values().removeIf(u -> u <= t); }
        if (!prm.bypass()) {
            long cd = cooldownLeft(player);
            if (cd > 0) return new Started(Start.COOLDOWN, cd, "");
        }
        HomePort.Sample s = port.sample(player);
        if (s == null) return new Started(Start.REFUSED, 0, "home.err.offline");
        if (port.inBattle(player)) return new Started(Start.REFUSED, 0, "home.err.battle");
        if (prm.bypass() || prm.warmupSeconds() <= 0) {
            String why = finalCheck.apply(player);
            if (why != null) return new Started(Start.REFUSED, 0, why);
            return go(player, home, prm) ? new Started(Start.INSTANT, 0, "") : new Started(Start.REFUSED, 0, "");
        }
        pending.put(player, new Pending(home, prm, finalCheck, s, port.nowMs() + prm.warmupSeconds() * 1000L));
        arm();
        return new Started(Start.WARMING, prm.warmupSeconds(), "");
    }

    /** The player asked to stop (/clan base cancelar). */
    public boolean cancel(UUID player, String reasonKey) {
        Pending p = pending.remove(player);
        if (p == null) return false;
        if (reasonKey != null) port.tell(player, reasonKey);
        return true;
    }

    private void arm() {
        if (armed) return;
        armed = true;
        port.later(this::step, STEP_MS);
    }

    /** One pass over the warm-ups (server thread). Re-arms itself while any remain. */
    void step() {
        armed = false;
        long now = port.nowMs();
        Iterator<Map.Entry<UUID, Pending>> it = pending.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, Pending> e = it.next();
            UUID id = e.getKey();
            Pending p = e.getValue();
            HomePort.Sample s = port.sample(id);
            if (s == null || !s.alive()) {
                it.remove();
                continue;
            }
            String cancel = null;
            if (!s.dimension().equals(p.dimension)) cancel = "home.cancel.move";
            else {
                double dx = s.x() - p.x, dy = s.y() - p.y, dz = s.z() - p.z;
                double tol = p.params.tolerance();
                if (dx * dx + dy * dy + dz * dz > tol * tol) cancel = "home.cancel.move";
            }
            if (cancel == null && (s.health() < p.lastHealth - 0.001f || s.hurtTime() > p.lastHurt)) cancel = "home.cancel.damage";
            if (cancel == null && port.inBattle(id)) cancel = "home.cancel.battle";
            p.lastHealth = Math.max(p.lastHealth, s.health());      // healing raises the bar, only a drop counts
            p.lastHurt = s.hurtTime();
            if (cancel != null) {
                it.remove();
                port.tell(id, cancel);
                continue;
            }
            if (now >= p.endMs) {
                it.remove();
                String why = p.finalCheck.apply(id);
                if (why != null) port.tell(id, why);
                else go(id, p.home, p.params);
                continue;
            }
            long left = (p.endMs - now + 999) / 1000;
            if (left != p.lastShownSec) {
                p.lastShownSec = left;
                port.actionBar(id, "home.countdown", "s", left);
            }
        }
        if (!pending.isEmpty()) arm();
    }

    private boolean go(UUID player, ClanHome home, Params prm) {
        String fail = port.teleport(player, home);
        if (fail != null) {
            port.tell(player, fail);
            return false;
        }
        if (!prm.bypass() && prm.cooldownSeconds() > 0) cooldownUntil.put(player, port.nowMs() + prm.cooldownSeconds() * 1000L);
        port.tell(player, "home.arrived");
        return true;
    }
}
