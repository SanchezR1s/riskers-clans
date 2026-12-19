package com.cobblegames.clans.compose;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.Tuning;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.LongSupplier;

/**
 * Single writer of the Carbon nickname of every online player (route C): {@code [clan tag] [gym badge] name}. Runs on its own daemon thread;
 * the server thread only calls {@link #onJoin}/{@link #onQuit} (O(1) map puts). Reads the immutable clan snapshot and settings, never the
 * database, and PULLS the gym-leader part from Gyms at decision time ({@link LeaderSource}), so the answer is current even for a player who
 * was demoted, replaced or whose gym was deleted while offline. Triggers: join, snapshot publish, {@link #refresh} (Gyms hint) and a periodic
 * sweep. Nothing runs per tick.
 * <p>
 * {@code composerEnabled} only decides whether the clan tag is part of the nickname; the Gyms part is always composed, so there is exactly one
 * writer whether the tag is on or off.
 * <p>
 * <b>Ownership.</b> Per player the composer persists the last {@code composer.historyDepth} strings it wrote ({@link Owned#written()}, newest
 * first), recorded BEFORE the Carbon call (write-ahead), so a crash can never orphan our string. A nickname is overwritten or cleared only when
 * it is empty, equals one of those strings, or carries a known gym glyph (the sink's compare-and-set); anything else (accented, staff,
 * other-mod nicknames) is never touched.
 */
public final class NicknameComposerService {
    /** What we wrote for one player: newest first, capped at {@code composer.historyDepth}. */
    public record Owned(List<String> written) {
        public Owned { written = List.copyOf(written); }
    }

    private final SnapshotHolder snapshot;
    private final SettingsHolder settings;
    private final NicknameSink sink;
    private final LeaderSource gyms;
    private final OwnershipStore store;
    private final ScheduledExecutorService ex;
    private final Map<UUID, String> online = new ConcurrentHashMap<>();
    /** last desired nickname handed to Carbon ("" = none): one compare-and-set per change */
    private final Map<UUID, String> applied = new ConcurrentHashMap<>();
    /** the persisted ownership record */
    private final Map<UUID, Owned> owned = new ConcurrentHashMap<>();
    /** players with a Carbon call in flight: one operation per player at a time */
    private final Set<UUID> inflight = ConcurrentHashMap.newKeySet();
    /** players the sweep skipped because of an in-flight call: another sweep is queued when it completes */
    private final Set<UUID> deferred = ConcurrentHashMap.newKeySet();
    private final AtomicBoolean dirty = new AtomicBoolean();
    private final Object saveLock = new Object();
    private final AtomicBoolean sweepQueued = new AtomicBoolean();
    private volatile boolean loaded;
    private volatile com.cobblegames.clans.util.Periodic sweepTask;
    /** all live-read from tuning.json; tests can swap them */
    private volatile LongSupplier sweepPeriodMs = () -> Tuning.current().ms(Tuning.COMPOSER_SWEEP);
    private volatile LongSupplier historyDepth = () -> Tuning.current().get(Tuning.COMPOSER_HISTORY_DEPTH);
    private volatile LongSupplier scrubTimeoutMs = () -> Tuning.current().ms(Tuning.COMPOSER_SCRUB_LOAD_TIMEOUT);
    private volatile LongSupplier scrubMaxMs = () -> Tuning.current().get(Tuning.COMPOSER_SCRUB_MAX_MINUTES) * 60_000L;
    private volatile LongSupplier clock = System::currentTimeMillis;
    /** owner 10-26: the clan tag goes into the nickname only for paid ranks (RankTagGate); the Gyms part is unaffected */
    private volatile java.util.function.Predicate<UUID> tagAllowed = u -> true;

    public void tagGate(java.util.function.Predicate<UUID> allowed) { this.tagAllowed = allowed == null ? u -> true : allowed; }

    void sweepPeriod(LongSupplier s) { this.sweepPeriodMs = s; }
    void historyDepth(LongSupplier s) { this.historyDepth = s; }
    void scrubTimeout(LongSupplier s) { this.scrubTimeoutMs = s; }
    void scrubMax(LongSupplier s) { this.scrubMaxMs = s; }
    void clock(LongSupplier c) { this.clock = c; }

    public NicknameComposerService(SnapshotHolder snapshot, SettingsHolder settings, NicknameSink sink, LeaderSource gyms, OwnershipStore store) {
        this(snapshot, settings, sink, gyms, store, Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "RiskersClans-Composer");
            t.setDaemon(true);
            return t;
        }));
    }

    NicknameComposerService(SnapshotHolder snapshot, SettingsHolder settings, NicknameSink sink, LeaderSource gyms, OwnershipStore store,
                            ScheduledExecutorService ex) {
        this.snapshot = snapshot;
        this.settings = settings;
        this.sink = sink;
        this.gyms = gyms;
        this.store = store;
        this.ex = ex;
    }

    public void start() {
        ex.execute(this::loadOwned);   // first task of the single composer thread: every sweep runs after the record is in memory
        sweepTask = new com.cobblegames.clans.util.Periodic(ex, this::sweepSafe, () -> sweepPeriodMs.getAsLong(), 5_000L, 3_600_000L)
                .start(sweepPeriodMs.getAsLong());
        ClansMod.LOGGER.info("[RiskersClans] Compositor de apodos de Carbon listo (composerEnabled={}, owns={})",
                settings.get().bool(SettingKeys.COMPOSER_ENABLED), owns());
    }

    /**
     * Reads the ownership record (composer thread, or a test). A record that cannot be read is logged, set aside and treated as empty: the
     * composer then recognises only gym glyphs, which is the safe direction.
     */
    void loadOwned() {
        try {
            owned.putAll(store.load());
        } catch (Throwable t) {
            String aside = null;
            try {
                aside = store.quarantine();
            } catch (Throwable ignored) { /* reported below */ }
            ClansMod.LOGGER.warn("[RiskersClans] compositor de apodos: no se pudo leer el registro de apodos propios ({}); archivo apartado en {}", t.toString(), aside);
        }
        loaded = true;
    }

    public void stop() {
        com.cobblegames.clans.util.Periodic st = sweepTask;
        if (st != null) st.stop();
        try {
            ex.execute(this::saveIfDirty);   // flush queued record changes on the composer thread, then let the queue drain
        } catch (RuntimeException ignored) { /* already shut down */ }
        ex.shutdown();
        online.clear();
        applied.clear();
    }

    /** Single-writer flag read by Gyms: Carbon is present (independent of {@code composerEnabled}). */
    public boolean owns() { return sink.available(); }

    /** The clan tag is part of the nickname (kill switch on) and Carbon present. Rollback scrub is refused while true. */
    public boolean enabled() { return settings.get().bool(SettingKeys.COMPOSER_ENABLED) && sink.available(); }

    public void onJoin(UUID u, String name) {
        if (u == null || name == null) return;
        online.put(u, name);
        applied.remove(u);   // exactly one compare-and-set per join: also cleans a stale Gyms nickname on a player with no record
        queueSweep();
    }

    public void onQuit(UUID u) {
        if (u == null) return;
        online.remove(u);
        applied.remove(u);
    }

    /** Gyms hint (a leader changed): recompute; the online set is small and each compare is a map lookup. */
    public void refresh(UUID u) { queueSweep(); }

    /** Snapshot published (tag change, join/leave clan, freeze, disband). */
    public void refreshAll() { queueSweep(); }

    private void queueSweep() {
        if (sweepQueued.compareAndSet(false, true)) {
            try {
                ex.execute(() -> {
                    sweepQueued.set(false);
                    sweepSafe();
                });
            } catch (RuntimeException e) {
                sweepQueued.set(false);   // executor already shut down
            }
        }
    }

    void sweepSafe() {
        try {
            sweep();
        } catch (Throwable t) {
            ClansMod.LOGGER.warn("[RiskersClans] compositor de apodos: {}", t.toString());
        }
        saveIfDirty();
    }

    /** @return false only when a save was needed and failed (the record on disk is then behind the in-memory one). */
    private boolean saveIfDirty() {
        if (!loaded) return true;
        synchronized (saveLock) {   // composer thread and scrub thread both save: never two writers on the file at once
            if (!dirty.compareAndSet(true, false)) return true;
            try {
                store.save(new java.util.LinkedHashMap<>(owned));
                return true;
            } catch (Throwable t) {
                dirty.set(true);   // retried by the next sweep
                ClansMod.LOGGER.warn("[RiskersClans] compositor de apodos: no se pudo guardar el registro de apodos propios: {}", t.toString());
                return false;
            }
        }
    }

    private record Work(UUID player, String desired) {}

    /** One pass over the online players. Package-private for tests. */
    void sweep() {
        if (!loaded || !sink.available()) return;
        if (!gyms.ready() && !gyms.legacyJar()) return;   // Gyms present but its snapshot is not built yet: skip this round, the next one retries
                                                           // (an older Gyms jar = legacy mode: only nicknames without a badge glyph are touched, see doWrite)
        boolean tagOn = settings.get().bool(SettingKeys.COMPOSER_ENABLED);
        ClanSnapshot snap = snapshot.get();
        int max = (int) Math.max(0, settings.get().num(SettingKeys.COMPOSER_MAX_LENGTH));
        int depth = (int) Math.max(1, historyDepth.getAsLong());
        List<Work> work = new ArrayList<>();
        Set<UUID> claimed = new java.util.HashSet<>();
        boolean gymsDown = gyms.inactive();   // Gyms failed to start: «no leaders» is a placeholder, not data
        for (Map.Entry<UUID, String> e : online.entrySet()) {
            UUID u = e.getKey();
            if (inflight.contains(u)) { deferred.add(u); continue; }
            if (gymsDown && owned.containsKey(u)) continue;   // we wrote his nickname before and it may carry a leader badge: keep it until Gyms is back   // its completion queues another sweep
            String desired = desired(snap, tagOn, u, e.getValue(), max);
            String key = desired == null ? "" : desired;
            if (key.equals(applied.get(u))) continue;
            if (!inflight.add(u)) { deferred.add(u); continue; }   // claim the player now (the scrub claims the same way): one writer at a time
            claimed.add(u);
            applied.put(u, key);
            if (desired != null) {   // write-ahead: the string is in the record before Carbon can hold it
                owned.compute(u, (k, o) -> new Owned(push(o == null ? List.of() : o.written(), desired, depth)));
                dirty.set(true);
            }
            work.add(new Work(u, desired));
        }
        if (!saveIfDirty()) {   // one save per sweep, BEFORE any Carbon call; record not durable = no write (a crash could orphan our string)
            for (Work w : work) applied.remove(w.player());   // retried by the next sweep
            for (UUID c : claimed) { inflight.remove(c); if (deferred.remove(c)) queueSweep(); }
            return;
        }
        for (Work w : work) doWrite(w.player(), w.desired());
    }

    /**
     * What counts as a Gym badge for one player: the known (current/retired) glyphs, plus, for a CURRENT leader only, the exact shape Gyms 1.8.2
     * wrote, {@code <private-use glyph run> <his name>}. A badge replaced while 1.8.2 was live was never recorded anywhere, and 1.8.2 healed it
     * on join; this keeps that healing without ever claiming a staff nickname of a non-leader.
     */
    private java.util.function.Predicate<String> recognizer(UUID u) {
        String name = online.get(u);
        boolean leader = gyms.leaderNickname(u, name) != null;
        return plain -> gyms.recognizes(plain) || (leader && legacyLeaderShape(plain, name));
    }

    static boolean legacyLeaderShape(String plain, String name) {
        if (plain == null || name == null || name.isBlank()) return false;
        int sp = plain.indexOf(' ');
        if (sp <= 0) return false;
        String rest = plain.substring(sp + 1);
        int ri = 0;   // the live leader template puts a glyph before the name too («glyph name-colored»): skip leading private-use code points
        while (ri < rest.length() && Character.getType(rest.codePointAt(ri)) == Character.PRIVATE_USE) ri += Character.charCount(rest.codePointAt(ri));
        if (!rest.substring(ri).trim().equalsIgnoreCase(name)) return false;
        for (int i = 0; i < sp; ) {
            int cp = plain.codePointAt(i);
            if (Character.getType(cp) != Character.PRIVATE_USE) return false;
            i += Character.charCount(cp);
        }
        return true;
    }

    /** Older Gyms jar (1.8.2): it owns every nickname with a badge glyph, we own only the glyph-free ones we wrote. */
    private boolean legacyMode() { return !gyms.ready() && gyms.legacyJar(); }

    static List<String> withoutGlyphs(List<String> written) {
        List<String> out = new ArrayList<>(written.size());
        for (String w : written) if (w != null && !hasBadgeGlyph(w)) out.add(w);
        return out;
    }

    /** A private-use glyph that is NOT one of the clan-tag emojis (live configured range or the default one): i.e. a Gyms badge. */
    static boolean hasBadgeGlyph(String s) {
        var look = com.cobblegames.clans.tag.TagLook.live();
        var def = com.cobblegames.clans.tag.TagLook.DEFAULT;
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.getType(cp) == Character.PRIVATE_USE
                    && !(cp >= look.glyphMin() && cp <= look.glyphMax()) && !(cp >= def.glyphMin() && cp <= def.glyphMax())) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    static boolean hasPrivateUse(String s) {
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            if (Character.getType(cp) == Character.PRIVATE_USE) return true;
            i += Character.charCount(cp);
        }
        return false;
    }

    static List<String> push(List<String> written, String s, int depth) {
        List<String> out = new ArrayList<>(written.size() + 1);
        out.add(s);
        for (String w : written) if (!w.equals(s) && out.size() < depth) out.add(w);
        return out;
    }

    /** The caller already holds the in-flight claim for {@code u}; it is released when the write completes. */
    private void doWrite(UUID u, String desired) {
        Owned o = owned.get(u);
        List<String> written = o == null ? List.of() : o.written();
        CompletableFuture<NicknameSink.Outcome> f;
        try {
            f = legacyMode() ? sink.write(u, desired, withoutGlyphs(written), plain -> false) : sink.write(u, desired, written, recognizer(u));
        } catch (Throwable t) {
            f = CompletableFuture.completedFuture(NicknameSink.Outcome.FAILED);
        }
        f.whenComplete((out, err) -> {
            try {
                complete(u, desired, err == null ? out : NicknameSink.Outcome.FAILED);
            } finally {
                inflight.remove(u);
                if (deferred.remove(u)) queueSweep();
            }
        });
    }

    private void complete(UUID u, String desired, NicknameSink.Outcome o) {
        if (o == null) o = NicknameSink.Outcome.FAILED;
        switch (o) {
            case WROTE -> {
                if (!online.containsKey(u)) {   // the player left mid-write: Carbon will not save this user by itself
                    try { sink.persist(u); } catch (Throwable ignored) { /* best effort */ }
                }
            }
            case UNCHANGED, CLEARED -> {
                if (desired == null && owned.remove(u) != null) dirty.set(true);
            }
            case NOT_OWNED -> {   // someone else's nickname: left as is, our stale record forgotten, no retry (applied stays set)
                if (owned.remove(u) != null) dirty.set(true);
            }
            case FAILED -> applied.remove(u);   // retried on the next sweep
        }
        if (dirty.get()) queueSweep();   // persist the record change
    }

    public enum ScrubStatus { OK, STILL_ENABLED, NO_CARBON, BUSY, GYMS_NOT_READY }

    /**
     * total = records looked at, cleared = nicknames removed (or already clean), leaders = writes whose desired value was a Gyms leader nickname,
     * foreign = nickname no longer ours (left alone, record dropped), failed = Carbon errors/timeouts (record kept: run it again),
     * timedOut = stopped by the overall deadline.
     */
    public record ScrubReport(ScrubStatus status, int total, int cleared, int leaders, int foreign, int failed, boolean timedOut) {
        static ScrubReport of(ScrubStatus s) { return new ScrubReport(s, 0, 0, 0, 0, 0, false); }
    }

    private final AtomicBoolean scrubbing = new AtomicBoolean();

    /**
     * Rollback scrub: for every player in the ownership record, writes the LIVE Gyms form (or nothing) on a private daemon thread (never the
     * server thread). Refused while the clan tag is enabled (the sweep would rewrite them).
     */
    public CompletableFuture<ScrubReport> scrub() {
        if (!sink.available()) return CompletableFuture.completedFuture(ScrubReport.of(ScrubStatus.NO_CARBON));
        if (enabled()) return CompletableFuture.completedFuture(ScrubReport.of(ScrubStatus.STILL_ENABLED));
        if ((!gyms.ready() && !gyms.legacyJar()) || gyms.inactive()) return CompletableFuture.completedFuture(ScrubReport.of(ScrubStatus.GYMS_NOT_READY));
        if (!scrubbing.compareAndSet(false, true)) return CompletableFuture.completedFuture(ScrubReport.of(ScrubStatus.BUSY));
        CompletableFuture<ScrubReport> out = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try {
                out.complete(runScrub());
            } catch (Throwable e) {
                out.completeExceptionally(e);
            } finally {
                scrubbing.set(false);
            }
        }, "RiskersClans-ComposerScrub");
        t.setDaemon(true);
        t.start();
        return out;
    }

    /** Synchronous body; package-private for tests. */
    ScrubReport runScrub() {
        long deadline = clock.getAsLong() + scrubMaxMs.getAsLong();
        long timeout = Math.max(1L, scrubTimeoutMs.getAsLong());
        List<UUID> ids = new ArrayList<>(owned.keySet());
        int cleared = 0, leaders = 0, foreign = 0, failed = 0, done = 0;
        boolean timedOut = false;
        for (UUID u : ids) {
            if (clock.getAsLong() > deadline) { timedOut = true; failed += ids.size() - done; break; }
            done++;
            Owned own = owned.get(u);
            if (own == null) continue;
            if (!inflight.add(u)) { failed++; continue; }   // a sweep is working on this player: run the scrub again
            try {
                boolean legacy = legacyMode();   // older Gyms jar: leaders are its business, we only clear our glyph-free tags
                String desired = legacy ? null : gyms.leaderNickname(u, online.get(u));   // live pull: also right for an offline player
                NicknameSink.Outcome o;
                try {
                    o = (legacy ? sink.write(u, null, withoutGlyphs(own.written()), plain -> false)
                                : sink.write(u, desired, own.written(), recognizer(u))).get(timeout, TimeUnit.MILLISECONDS);
                } catch (TimeoutException | InterruptedException | java.util.concurrent.ExecutionException ex2) {
                    o = NicknameSink.Outcome.FAILED;
                }
                switch (o) {
                    case WROTE, UNCHANGED, CLEARED -> {
                        if (desired != null) leaders++; else cleared++;
                        owned.remove(u, own);
                        dirty.set(true);
                    }
                    case NOT_OWNED -> { foreign++; owned.remove(u, own); dirty.set(true); }
                    default -> failed++;
                }
                applied.remove(u);
            } finally {
                inflight.remove(u);
                if (deferred.remove(u)) queueSweep();
            }
        }
        saveIfDirty();
        ClansMod.LOGGER.info("[RiskersClans] limpieza de apodos: {} registros, {} limpiados, {} devueltos a lider, {} ya no eran nuestros, {} fallos{}",
                ids.size(), cleared, leaders, foreign, failed, timedOut ? ", cortada por el limite de tiempo" : "");
        return new ScrubReport(ScrubStatus.OK, ids.size(), cleared, leaders, foreign, failed, timedOut);
    }

    /** Ownership record snapshot (tests, diagnostics). */
    Map<UUID, Owned> ownedView() { return Map.copyOf(owned); }

    /** tag (only when the kill switch is on and the player has a paid rank) + Gyms leader nickname (always) + name; null = no nickname of ours. */
    String desired(ClanSnapshot snap, boolean tagOn, UUID u, String name, int max) {
        PlayerClanView v = tagOn && tagAllowed.test(u) ? snap.players().get(u) : null;
        String leader = gyms.leaderNickname(u, name);
        var in = new ClanNameComposer.Input(name, v == null ? null : v.tag(), leader, max);
        return ClanNameComposer.compose(in).miniMessage();
    }
}
