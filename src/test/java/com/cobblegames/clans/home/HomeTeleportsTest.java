package com.cobblegames.clans.home;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class HomeTeleportsTest {
    static final class FakePort implements HomePort {
        long now = 1_000_000L;
        HomePort.Sample sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 20f, 0, true);
        boolean online = true;
        final Set<UUID> battle = new HashSet<>();
        final List<String> told = new ArrayList<>();
        final List<String> bars = new ArrayList<>();
        final List<Runnable> timers = new ArrayList<>();
        String teleportFail;
        int teleports;
        @Override public Sample sample(UUID p) { return online ? sample : null; }
        @Override public boolean inBattle(UUID p) { return battle.contains(p); }
        @Override public void tell(UUID p, String key, Object... kv) { told.add(key); }
        @Override public void actionBar(UUID p, String key, Object... kv) { bars.add(key); }
        @Override public String teleport(UUID p, ClanHome h) { teleports++; return teleportFail; }
        @Override public long nowMs() { return now; }
        @Override public void later(Runnable r, long delayMs) { timers.add(r); }
        /** Advances time and runs the one armed timer, if any. */
        void advance(long ms) {
            now += ms;
            if (timers.isEmpty()) return;
            List<Runnable> t = new ArrayList<>(timers);
            timers.clear();
            t.forEach(Runnable::run);
        }
        void run(int seconds) { for (int i = 0; i < seconds * 4; i++) advance(HomeTeleports.STEP_MS); }
    }

    final UUID p = new UUID(0, 1);
    final ClanHome home = new ClanHome("survival", "minecraft:overworld", 1, 70, 2, 90, 0, new UUID(5, 5), new UUID(6, 6));
    FakePort port;
    HomeTeleports tp;
    final HomeTeleports.Params prm = new HomeTeleports.Params(5, 0.5, 300, false);

    @BeforeEach
    void setUp() {
        port = new FakePort();
        tp = new HomeTeleports(port);
    }

    @Test
    void warmupCompletesAndStartsTheCooldown() {
        HomeTeleports.Started s = tp.start(p, home, prm, id -> null);
        assertEquals(HomeTeleports.Start.WARMING, s.kind());
        port.run(4);
        assertEquals(0, port.teleports);
        port.run(2);
        assertEquals(1, port.teleports);
        assertTrue(port.told.contains("home.arrived"));
        assertTrue(port.bars.contains("home.countdown"));
        assertEquals(0, tp.pendingCount());
        assertTrue(tp.cooldownLeft(p) > 290);
        assertEquals(HomeTeleports.Start.COOLDOWN, tp.start(p, home, prm, id -> null).kind());
        port.advance(301_000);
        assertEquals(0, tp.cooldownLeft(p));
    }

    @Test
    void nothingIsScheduledWhenNobodyWarmsUp() {
        port.advance(10_000);
        assertTrue(port.timers.isEmpty());
        tp.start(p, home, prm, id -> null);
        assertEquals(1, port.timers.size());
        tp.cancel(p, null);
        port.advance(250);
        assertTrue(port.timers.isEmpty(), "the timer must not re-arm with an empty set");
    }

    @Test
    void movingCancelsWithoutCooldown() {
        tp.start(p, home, prm, id -> null);
        port.run(1);
        port.sample = new HomePort.Sample(12, 64, 10, "minecraft:overworld", 20f, 0, true);
        port.run(1);
        assertEquals(List.of("home.cancel.move"), port.told);
        assertEquals(0, tp.pendingCount());
        assertEquals(0, tp.cooldownLeft(p));
        port.run(10);
        assertEquals(0, port.teleports);
    }

    @Test
    void smallDriftWithinToleranceDoesNotCancel() {
        tp.start(p, home, prm, id -> null);
        port.sample = new HomePort.Sample(10.3, 64, 10, "minecraft:overworld", 20f, 0, true);
        port.run(6);
        assertEquals(1, port.teleports);
    }

    @Test
    void damageCancels() {
        tp.start(p, home, prm, id -> null);
        port.run(1);
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 18f, 10, true);
        port.run(1);
        assertEquals(List.of("home.cancel.damage"), port.told);
    }

    @Test
    void anAbsorbedHitStillCancelsAndAnOldHitDoesNot() {
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 20f, 6, true);   // hit just before the command
        tp.start(p, home, prm, id -> null);
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 20f, 1, true);   // hurtTime counting down: fine
        port.run(1);
        assertTrue(port.told.isEmpty());
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 20f, 10, true);  // new hit, health unchanged (absorption)
        port.run(1);
        assertEquals(List.of("home.cancel.damage"), port.told);
    }

    @Test
    void healingDoesNotCancelButTheNextDropDoes() {
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 10f, 0, true);
        tp.start(p, home, prm, id -> null);
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 15f, 0, true);
        port.run(1);
        assertTrue(port.told.isEmpty());
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:overworld", 12f, 0, true);
        port.run(1);
        assertEquals(List.of("home.cancel.damage"), port.told);
    }

    @Test
    void enteringABattleCancelsAndStartingInOneIsRefused() {
        tp.start(p, home, prm, id -> null);
        port.battle.add(p);
        port.run(1);
        assertEquals(List.of("home.cancel.battle"), port.told);
        HomeTeleports.Started s = tp.start(p, home, prm, id -> null);
        assertEquals(HomeTeleports.Start.REFUSED, s.kind());
        assertEquals("home.err.battle", s.key());
    }

    @Test
    void dimensionChangeCancels() {
        tp.start(p, home, prm, id -> null);
        port.sample = new HomePort.Sample(10, 64, 10, "minecraft:the_nether", 20f, 0, true);
        port.run(1);
        assertEquals(List.of("home.cancel.move"), port.told);
    }

    @Test
    void disconnectDropsTheWarmup() {
        tp.start(p, home, prm, id -> null);
        port.online = false;
        port.run(1);
        assertEquals(0, tp.pendingCount());
        port.online = true;
        port.run(10);
        assertEquals(0, port.teleports);
    }

    @Test
    void finalCheckRefusalTellsWhyAndKeepsNoCooldown() {
        tp.start(p, home, prm, id -> "home.err.claim_changed");
        port.run(6);
        assertEquals(0, port.teleports);
        assertEquals(List.of("home.err.claim_changed"), port.told);
        assertEquals(0, tp.cooldownLeft(p));
    }

    @Test
    void failedTeleportKeepsNoCooldown() {
        port.teleportFail = "home.err.obstructed";
        tp.start(p, home, prm, id -> null);
        port.run(6);
        assertEquals(List.of("home.err.obstructed"), port.told);
        assertEquals(0, tp.cooldownLeft(p));
    }

    @Test
    void secondStartWhileWarmingIsPending() {
        tp.start(p, home, prm, id -> null);
        assertEquals(HomeTeleports.Start.PENDING, tp.start(p, home, prm, id -> null).kind());
    }

    @Test
    void zeroWarmupAndStaffBypassGoAtOnceWithoutCooldownForStaff() {
        HomeTeleports.Params zero = new HomeTeleports.Params(0, 0.5, 300, false);
        assertEquals(HomeTeleports.Start.INSTANT, tp.start(p, home, zero, id -> null).kind());
        assertEquals(1, port.teleports);
        assertTrue(tp.cooldownLeft(p) > 0);
        UUID staff = new UUID(0, 2);
        HomeTeleports.Params bypass = new HomeTeleports.Params(5, 0.5, 300, true);
        assertEquals(HomeTeleports.Start.INSTANT, tp.start(staff, home, bypass, id -> null).kind());
        assertEquals(0, tp.cooldownLeft(staff));
        assertEquals(HomeTeleports.Start.INSTANT, tp.start(staff, home, bypass, id -> null).kind());
    }

    @Test
    void manualCancelTellsAndFrees() {
        tp.start(p, home, prm, id -> null);
        assertTrue(tp.cancel(p, "home.cancel.manual"));
        assertEquals(List.of("home.cancel.manual"), port.told);
        assertFalse(tp.cancel(p, "home.cancel.manual"));
    }
}
