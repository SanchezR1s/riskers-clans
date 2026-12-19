package com.cobblegames.clans.compose;

import com.cobblegames.clans.compose.NicknameComposerService.Owned;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;

/** The composer is the single writer; Gyms is a pull source. Fake Carbon implements the same compare-and-set rule as {@link CarbonNicknames}. */
class NicknameComposerServiceTest {
    private static final String TAG = "<#ff5555>[PRB]</#ff5555>";
    private static final String G1 = "";   // current badge
    private static final String G_OLD = "";   // retired badge
    private static final String NAME = "Bravo";

    private final UUID u = UUID.randomUUID();
    private final SnapshotHolder snap = new SnapshotHolder();
    private final SettingsHolder settings = new SettingsHolder();
    /** what Carbon currently stores (absent = no nickname) */
    private final Map<UUID, String> carbonNick = new HashMap<>();
    private final List<String> log = new ArrayList<>();
    private final List<UUID> persistCalls = new ArrayList<>();
    private boolean carbon = true;
    private boolean failNext;
    private CompletableFuture<NicknameSink.Outcome> hold;   // when set, write() returns this and applies at completion via heldApply
    private Runnable heldApply;
    private final Map<UUID, Owned> persisted = new LinkedHashMap<>();
    private final List<Map<UUID, Owned>> saves = new ArrayList<>();
    private NicknameComposerService svc;
    private ScheduledExecutorService dead;

    /** fake Gyms: leader template with %N% for the name + stored name */
    private final Map<UUID, String[]> leaders = new HashMap<>();
    private boolean gymsReady = true;
    private boolean gymsInactive;
    private boolean gymsLegacy;
    private final LeaderSource gyms = new LeaderSource() {
        @Override public boolean ready() { return gymsReady; }
        @Override public boolean inactive() { return gymsInactive; }
        @Override public boolean legacyJar() { return gymsLegacy; }
        @Override public String leaderNickname(UUID p, String name) {
            String[] e = leaders.get(p);
            return e == null ? null : e[0].replace("%N%", name != null ? name : e[1]);
        }
        @Override public boolean recognizes(String plain) { return plain != null && (plain.contains(G1) || plain.contains(G_OLD)); }
    };

    private final OwnershipStore store = new OwnershipStore() {
        @Override public Map<UUID, Owned> load() { return new LinkedHashMap<>(persisted); }
        @Override public void save(Map<UUID, Owned> o) { persisted.clear(); persisted.putAll(o); saves.add(new LinkedHashMap<>(o)); }
    };

    private final NicknameSink sink = new NicknameSink() {
        @Override public boolean available() { return carbon; }
        @Override public CompletableFuture<Outcome> write(UUID p, String d, java.util.Collection<String> written, Predicate<String> rec) {
            log.add("write:" + d);
            if (failNext) { failNext = false; return CompletableFuture.completedFuture(Outcome.FAILED); }
            if (hold != null) {
                var f = hold;
                hold = null;
                heldApply = () -> apply(p, d, written, rec);
                return f.thenApply(o -> o == Outcome.WROTE ? applyHeld() : o);
            }
            return CompletableFuture.completedFuture(apply(p, d, written, rec));
        }
        private Outcome applyHeld() { heldApply.run(); return Outcome.WROTE; }
        @Override public void persist(UUID p) { persistCalls.add(p); }
    };

    private NicknameSink.Outcome apply(UUID p, String d, java.util.Collection<String> written, Predicate<String> rec) {
        String cur = carbonNick.get(p);
        if (cur == null) {
            if (d == null) return NicknameSink.Outcome.UNCHANGED;
            carbonNick.put(p, d);
            return NicknameSink.Outcome.WROTE;
        }
        if (d != null && d.equals(cur)) return NicknameSink.Outcome.UNCHANGED;
        boolean ours = rec.test(ClanNameComposer.plain(cur)) || written.contains(cur);
        if (!ours) { log.add("foreign"); return NicknameSink.Outcome.NOT_OWNED; }
        if (d == null) { carbonNick.remove(p); return NicknameSink.Outcome.CLEARED; }
        carbonNick.put(p, d);
        return NicknameSink.Outcome.WROTE;
    }

    @BeforeEach
    void setUp() {
        dead = Executors.newSingleThreadScheduledExecutor();
        dead.shutdownNow();   // queued sweeps are rejected; the tests call sweep() themselves
        newService();
        setting(SettingKeys.COMPOSER_ENABLED, "true");
    }

    private void newService() {
        svc = new NicknameComposerService(snap, settings, sink, gyms, store, dead);
        svc.loadOwned();
    }

    private void restart() {
        newService();
    }

    private void setting(String k, String v) {
        Map<String, String> m = new HashMap<>(settings.get().raw());
        m.put(k, v);
        settings.publish(new ClanSettings(m));
    }

    private void inClan() {
        TagRender t = new TagRender(TAG, "", "", "");
        PlayerClanView v = new PlayerClanView(u, 1L, ClanRole.MEMBER, t, 1L);
        snap.publish(new ClanSnapshot(Map.of(u, v), Map.of(), Map.of(), List.of(), 1L, 0L, false));
    }

    private void leader(String glyph) { leaders.put(u, new String[]{"<white>" + glyph + "</white> %N%", NAME}); }

    private static String leaderForm(String glyph, String name) { return "<white>" + glyph + "</white> " + name; }

    private static String tagForm(String body) { return TAG + " " + body; }

    private void join() { svc.onJoin(u, NAME); svc.sweepSafe(); }

    // ---------------------------------------------------------------- staleness: Gyms is pulled at decision time

    @Test
    void offlineDemotionNeverWritesTheStaleLeaderNicknameBack() {   // 12
        inClan();
        leader(G1);
        join();
        assertEquals(tagForm(leaderForm(G1, NAME)), carbonNick.get(u));
        svc.onQuit(u);
        leaders.remove(u);   // demoted while offline
        restart();
        log.clear();
        join();
        assertEquals(tagForm(NAME), carbonNick.get(u));
        assertFalse(log.stream().anyMatch(l -> l.contains(G1)), "no stale leader form is ever written");
    }

    @Test
    void offlinePromotionIsWrittenOnTheNextJoin() {   // 13
        leader(G1);
        join();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
    }

    @Test
    void deletedGymWithRetiredGlyphIsCleared() {   // 14
        carbonNick.put(u, leaderForm(G_OLD, NAME));   // written by Gyms, no record of ours
        join();
        assertNull(carbonNick.get(u));
        assertTrue(svc.ownedView().isEmpty());
    }

    @Test
    void badgeChangedOfflineIsOverwrittenOnTheNextJoin() {   // 15
        carbonNick.put(u, leaderForm(G_OLD, NAME));
        leader(G1);
        join();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
    }

    private static final String G_UNKNOWN = "";   // replaced under 1.8.2: in no retired file

    @Test
    void badgeReplacedUnder182IsHealedForACurrentLeaderOnly() {   // fix 3
        carbonNick.put(u, leaderForm(G_UNKNOWN, NAME));
        leader(G1);
        join();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
    }

    @Test
    void badgeReplacedUnder182IsHealedWithTheLiveTemplateGlyphBeforeTheName() {
        carbonNick.put(u, "<white>" + G_UNKNOWN + "</white> " + NAME);
        leader(G1);
        join();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
    }

    @Test
    void unknownGlyphNicknameOfANonLeaderIsNeverClaimed() {   // fix 3 guard
        carbonNick.put(u, leaderForm(G_UNKNOWN, NAME));
        join();
        assertEquals(leaderForm(G_UNKNOWN, NAME), carbonNick.get(u));
    }

    @Test
    void unknownGlyphWithAnotherTextIsNotClaimedEvenForALeader() {   // fix 3 guard
        carbonNick.put(u, G_UNKNOWN + " FuegoMaster");
        leader(G1);
        join();
        assertEquals(G_UNKNOWN + " FuegoMaster", carbonNick.get(u));
    }

    @Test
    void inactiveGymsKeepsTheLeaderNicknameWeWroteAndRefusesTheScrub() throws Exception {   // fix 4
        inClan();
        leader(G1);
        join();
        String before = carbonNick.get(u);
        assertEquals(tagForm(leaderForm(G1, NAME)), before);
        svc.onQuit(u);
        leaders.clear();   // placeholder snapshot: nobody leads
        gymsInactive = true;
        restart();
        persisted.putAll(Map.of(u, new Owned(List.of(before))));
        newService();
        log.clear();
        join();
        assertEquals(before, carbonNick.get(u));
        assertTrue(log.isEmpty(), "no Carbon call for a player we already wrote while Gyms is down");
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        assertEquals(NicknameComposerService.ScrubStatus.GYMS_NOT_READY, svc.scrub().get().status());
        assertEquals(before, carbonNick.get(u));
    }

    // ---------------------------------------------------------------- composerEnabled only toggles the clan tag

    @Test
    void tagOffGivesThePureGymsNicknameImmediately() {   // 16
        inClan();
        leader(G1);
        join();
        assertEquals(tagForm(leaderForm(G1, NAME)), carbonNick.get(u));
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.sweepSafe();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u), "tag removed in one sweep, no delay");
    }

    @Test
    void tagOffNonLeaderIsClearedOnTheNextSweepWithNoGrace() {   // 17
        inClan();
        join();
        assertEquals(tagForm(NAME), carbonNick.get(u));
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.sweepSafe();
        assertNull(carbonNick.get(u));
        assertTrue(svc.ownedView().isEmpty());
    }

    @Test
    void toggleOnThenOffConvergesAndTheRecordHoldsBothStrings() {   // 18
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        leader(G1);
        inClan();
        join();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
        setting(SettingKeys.COMPOSER_ENABLED, "true");
        svc.sweepSafe();
        assertEquals(tagForm(leaderForm(G1, NAME)), carbonNick.get(u));
        assertEquals(List.of(tagForm(leaderForm(G1, NAME)), leaderForm(G1, NAME)), svc.ownedView().get(u).written());
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.sweepSafe();
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u));
        assertEquals(List.of(leaderForm(G1, NAME), tagForm(leaderForm(G1, NAME))), svc.ownedView().get(u).written());
    }

    @Test
    void clanLeftOrDisbandedWhileOfflineIsClearedOnJoin() {   // 19
        inClan();
        join();
        svc.onQuit(u);
        snap.publish(ClanSnapshot.EMPTY);
        restart();
        join();
        assertNull(carbonNick.get(u));
    }

    // ---------------------------------------------------------------- restart / races / crash

    @Test
    void writtenStringsSurviveARestartAndStayReplaceable() {   // 20
        inClan();
        join();
        assertEquals(List.of(tagForm(NAME)), persisted.get(u).written());
        svc.onQuit(u);
        snap.publish(ClanSnapshot.EMPTY);
        restart();   // fresh memory: the only memory of the old tag is the persisted record
        join();
        assertNull(carbonNick.get(u), "an old tag with no glyph is replaceable thanks to the record");
    }

    @Test
    void aWriteRacingAQuitPersistsCarbonAndKeepsTheStringInTheRecord() {   // 21
        inClan();
        hold = new CompletableFuture<>();
        var f = hold;
        svc.onJoin(u, NAME);
        svc.sweepSafe();
        svc.onQuit(u);
        f.complete(NicknameSink.Outcome.WROTE);
        assertEquals(List.of(u), persistCalls);
        restart();
        assertEquals(List.of(tagForm(NAME)), svc.ownedView().get(u).written());
    }

    @Test
    void theRecordIsSavedBeforeCarbonIsCalled() {   // 22
        inClan();
        hold = new CompletableFuture<>();
        svc.onJoin(u, NAME);
        svc.sweepSafe();   // Carbon call still pending = "crash" here
        assertEquals(List.of(tagForm(NAME)), persisted.get(u).written(), "write-ahead");
        carbonNick.clear();   // Carbon never got it: empty
        snap.publish(ClanSnapshot.EMPTY);
        restart();
        join();
        assertNull(carbonNick.get(u));
        assertTrue(svc.ownedView().isEmpty());
    }

    // ---------------------------------------------------------------- availability

    @Test
    void carbonAbsentMeansNoCallsAndNoOwnership() {   // 23
        carbon = false;
        inClan();
        join();
        assertTrue(log.isEmpty());
        assertFalse(svc.owns());
    }

    @Test
    void gymsAbsentComposesTagOnlyAndRecognizesNothing() {   // 24
        GymsView v = new GymsView(() -> false);
        assertTrue(v.ready());
        assertNull(v.leaderNickname(u, NAME));
        assertFalse(v.recognizes(G1));
        var s = new NicknameComposerService(snap, settings, sink, v, store, dead);
        s.loadOwned();
        inClan();
        s.onJoin(u, NAME);
        s.sweepSafe();
        assertEquals(tagForm(NAME), carbonNick.get(u));
    }

    @Test
    void olderGymsJarWithoutTheApiIsNotReady() {   // 24b: 1.8.2 still writes leader nicknames itself
        GymsView v = new GymsView(() -> true);
        assertFalse(v.ready());
        assertNull(v.leaderNickname(u, NAME));
        assertFalse(v.recognizes(G1));
    }

    @Test
    void failedRecordSaveSkipsCarbonWritesAndRetries() {   // 24c
        boolean[] fail = {true};
        OwnershipStore flaky = new OwnershipStore() {
            @Override public Map<UUID, Owned> load() { return new LinkedHashMap<>(persisted); }
            @Override public void save(Map<UUID, Owned> o) {
                if (fail[0]) throw new RuntimeException("disk full");
                persisted.clear(); persisted.putAll(o);
            }
        };
        var s = new NicknameComposerService(snap, settings, sink, gyms, flaky, dead);
        s.loadOwned();
        inClan();
        s.onJoin(u, NAME);
        s.sweep();
        assertTrue(log.isEmpty(), "no Carbon write while the record is not durable");
        assertNull(carbonNick.get(u));
        fail[0] = false;
        s.sweep();
        assertEquals(tagForm(NAME), carbonNick.get(u));
        assertTrue(persisted.get(u).written().contains(tagForm(NAME)));
    }

    @Test
    void gymsPresentButNotReadySkipsTheRoundAndRetries() {   // 25
        inClan();
        gymsReady = false;
        join();
        assertTrue(log.isEmpty());
        gymsReady = true;
        svc.sweepSafe();
        assertEquals(tagForm(NAME), carbonNick.get(u));
    }

    @Test
    void olderGymsJarStillClearsOurGlyphFreeTagAndNeverTouchesALeaderGlyphNickname() {   // rollback to Gyms 1.8.2
        gymsReady = false;
        gymsLegacy = true;
        UUID leaderU = UUID.randomUUID();
        persisted.put(u, new Owned(List.of(tagForm(NAME))));
        persisted.put(leaderU, new Owned(List.of(tagForm(leaderForm(G1, "Lid")))));
        carbonNick.put(u, tagForm(NAME));
        carbonNick.put(leaderU, tagForm(leaderForm(G1, "Lid")));
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.onJoin(u, NAME);
        svc.onJoin(leaderU, "Lid");
        svc.sweepSafe();
        assertNull(carbonNick.get(u), "kicked/tag-off player loses the tag although Gyms is not ready");
        assertEquals(tagForm(leaderForm(G1, "Lid")), carbonNick.get(leaderU), "1.8.2 owns glyph nicknames");
    }

    @Test
    void olderGymsJarScrubClearsGlyphFreeTagsOnly() {
        gymsReady = false;
        gymsLegacy = true;
        UUID leaderU = UUID.randomUUID();
        persisted.put(u, new Owned(List.of(tagForm(NAME))));
        persisted.put(leaderU, new Owned(List.of(tagForm(leaderForm(G1, "Lid")))));
        carbonNick.put(u, tagForm(NAME));
        carbonNick.put(leaderU, tagForm(leaderForm(G1, "Lid")));
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        var rep = svc.scrub().join();
        assertEquals(NicknameComposerService.ScrubStatus.OK, rep.status());
        assertNull(carbonNick.get(u));
        assertEquals(tagForm(leaderForm(G1, "Lid")), carbonNick.get(leaderU));
        assertEquals(1, rep.cleared());
        assertEquals(1, rep.foreign());
    }

    @Test
    void olderGymsJarStillGivesNewMembersTheirTag() {
        gymsReady = false;
        gymsLegacy = true;
        inClan();
        join();
        assertEquals(tagForm(NAME), carbonNick.get(u));
    }

    @Test
    void olderGymsJarStillRecognisesOurEmojiTagAndClearsIt() {   // clan emoji = private-use glyph, but NOT a gym badge
        gymsReady = false;
        gymsLegacy = true;
        String emojiTag = "<white></white> " + TAG;
        persisted.put(u, new Owned(List.of(emojiTag + " " + NAME)));
        carbonNick.put(u, emojiTag + " " + NAME);
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.onJoin(u, NAME);
        svc.sweepSafe();
        assertNull(carbonNick.get(u), "an emoji clan tag we wrote must stay clearable in legacy mode");
        assertFalse(NicknameComposerService.hasBadgeGlyph("\uE600 [PRB] x"), "clan emoji range is not a badge");
        assertTrue(NicknameComposerService.hasBadgeGlyph("\uE000 x"), "a glyph outside the clan range is a gym badge");
    }

    @Test
    void gymsViewReportsTheLegacyJar() {
        assertTrue(new GymsView(() -> true).legacyJar());
        assertFalse(new GymsView(() -> false).legacyJar());
    }

    // ---------------------------------------------------------------- never touch what is not ours

    @Test
    void foreignNicknamesAreNeverTouchedWithOrWithoutARecord() {   // 26 + 28
        for (String foreign : List.of("Café Bravo", "[Staff] Bravo", "CoolNick")) {
            carbonNick.put(u, foreign);
            persisted.clear();
            if (foreign.startsWith("[Staff]")) persisted.put(u, new Owned(List.of("<red>other</red>")));
            restart();
            inClan();
            leader(G1);   // a leader with a foreign nickname: still untouched
            join();
            assertEquals(foreign, carbonNick.get(u), foreign);
            assertTrue(svc.ownedView().isEmpty(), "record dropped: " + foreign);
            svc.onQuit(u);
        }
    }

    @Test
    void aNicknameThatMerelyEqualsTheComposedTextIsLeftAlone() {   // 27
        inClan();
        carbonNick.put(u, tagForm(NAME));   // same text, no glyph, no earlier record entry of ours before this join
        join();
        assertEquals(tagForm(NAME), carbonNick.get(u));
        assertFalse(log.stream().anyMatch(l -> l.equals("foreign")));
    }

    @Test
    void failedWritesAreRetriedOnTheNextSweep() {   // 29
        inClan();
        failNext = true;
        join();
        assertNull(carbonNick.get(u));
        svc.sweepSafe();
        assertEquals(tagForm(NAME), carbonNick.get(u));
    }

    @Test
    void identicalResultsAreNotRewritten() {
        inClan();
        join();
        svc.sweepSafe();
        svc.sweepSafe();
        assertEquals(1, log.size());
    }

    @Test
    void onePassPerPlayerInFlightAndAnotherSweepAfterCompletion() {   // 32
        inClan();
        hold = new CompletableFuture<>();
        var f = hold;
        svc.onJoin(u, NAME);
        svc.sweepSafe();
        leader(G1);
        svc.sweepSafe();   // in flight: skipped
        assertEquals(1, log.size());
        f.complete(NicknameSink.Outcome.WROTE);
        svc.sweepSafe();   // what the completion-queued sweep does
        assertEquals(tagForm(leaderForm(G1, NAME)), carbonNick.get(u));
    }

    // ---------------------------------------------------------------- scrub

    private void withRecord(String nick) {
        persisted.put(u, new Owned(List.of(nick)));
        carbonNick.put(u, nick);
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
    }

    @Test
    void scrubGivesAnOfflineLeaderTheLiveGymsFormAndClearsADemotedOne() {   // 30
        UUID other = UUID.randomUUID();
        leaders.put(u, new String[]{"<white>" + G1 + "</white> %N%", NAME});
        persisted.put(u, new Owned(List.of(tagForm(leaderForm(G1, NAME)))));
        persisted.put(other, new Owned(List.of(tagForm("Other"))));
        carbonNick.put(u, tagForm(leaderForm(G1, NAME)));
        carbonNick.put(other, tagForm("Other"));
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        var rep = svc.scrub().join();
        assertEquals(NicknameComposerService.ScrubStatus.OK, rep.status());
        assertEquals(leaderForm(G1, NAME), carbonNick.get(u), "offline leader: live form with the stored name");
        assertNull(carbonNick.get(other));
        assertEquals(2, rep.total());
        assertEquals(1, rep.leaders());
        assertEquals(1, rep.cleared());
        assertTrue(svc.ownedView().isEmpty());
    }

    @Test
    void scrubCountsForeignAsUntouchedAndKeepsFailures() {   // 30
        persisted.put(u, new Owned(List.of("<red>old</red>")));
        carbonNick.put(u, "Custom");
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        var rep = svc.scrub().join();
        assertEquals(1, rep.foreign());
        assertEquals("Custom", carbonNick.get(u), "foreign is never touched");
        assertTrue(svc.ownedView().isEmpty());

        persisted.put(u, new Owned(List.of(tagForm(NAME))));
        carbonNick.put(u, tagForm(NAME));
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        failNext = true;
        rep = svc.scrub().join();
        assertEquals(1, rep.failed());
        assertEquals(1, svc.ownedView().size(), "a failure keeps the record so the command can be repeated");
    }

    @Test
    void scrubReportsTheTimeout() {   // 30
        persisted.put(u, new Owned(List.of(tagForm(NAME))));
        carbonNick.put(u, tagForm(NAME));
        restart();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        long[] t = {0};
        svc.clock(() -> t[0] += 10_000_000L);
        svc.scrubMax(() -> 1L);
        var rep = svc.runScrub();
        assertTrue(rep.timedOut());
        assertEquals(1, rep.failed());
        assertEquals(1, svc.ownedView().size());
    }

    @Test
    void scrubIsRefusedWhileTheTagIsEnabled() {   // 31
        withRecord(tagForm(NAME));
        setting(SettingKeys.COMPOSER_ENABLED, "true");
        assertEquals(NicknameComposerService.ScrubStatus.STILL_ENABLED, svc.scrub().join().status());
    }

    @Test
    void scrubWaitsForGymsToBeReady() {
        withRecord(tagForm(NAME));
        gymsReady = false;
        assertEquals(NicknameComposerService.ScrubStatus.GYMS_NOT_READY, svc.scrub().join().status());
    }

    // ---------------------------------------------------------------- misc

    @Test
    void historyDepthCapsTheWrittenList() {   // 33
        assertEquals(List.of("c", "b"), NicknameComposerService.push(List.of("b", "a"), "c", 2));
        assertEquals(List.of("a", "b"), NicknameComposerService.push(List.of("b", "a"), "a", 3));
        svc.historyDepth(() -> 2);
        inClan();
        join();
        leader(G1);
        svc.sweepSafe();
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        svc.sweepSafe();
        assertEquals(2, svc.ownedView().get(u).written().size());
    }

    @Test
    void ownsIsIndependentOfTheTagSwitch() {   // 34
        setting(SettingKeys.COMPOSER_ENABLED, "false");
        assertTrue(svc.owns());
        assertFalse(svc.enabled());
        carbon = false;
        assertFalse(svc.owns());
    }

    @Test
    void sinkAndStoreRunOnTheComposerThreadNotTheCaller() throws Exception {   // 35
        AtomicReference<String> thread = new AtomicReference<>();
        AtomicBoolean saved = new AtomicBoolean();
        NicknameSink s = new NicknameSink() {
            @Override public boolean available() { return true; }
            @Override public CompletableFuture<Outcome> write(UUID p, String d, java.util.Collection<String> w, Predicate<String> r) {
                thread.set(Thread.currentThread().getName());
                return CompletableFuture.completedFuture(Outcome.WROTE);
            }
        };
        OwnershipStore st = new OwnershipStore() {
            @Override public Map<UUID, Owned> load() { return Map.of(); }
            @Override public void save(Map<UUID, Owned> o) { saved.set(Thread.currentThread().getName().equals("RiskersClans-Composer")); }
        };
        inClan();
        var real = new NicknameComposerService(snap, settings, s, gyms, st);
        real.loadOwned();
        real.onJoin(u, NAME);
        for (int i = 0; i < 100 && thread.get() == null; i++) Thread.sleep(20);
        assertEquals("RiskersClans-Composer", thread.get());
        for (int i = 0; i < 100 && !saved.get(); i++) Thread.sleep(20);
        assertTrue(saved.get());
        real.stop();
    }
}
