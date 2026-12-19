package com.cobblegames.clans.chat;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.Division;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.Recruiting;
import com.cobblegames.clans.model.TagRender;
import com.cobblegames.clans.sync.ClanSnapshot;
import net.minecraft.text.Text;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class ClanChatServiceTest {
    static final class FakePlatform implements ChatPlatform {
        final Set<UUID> online = new HashSet<>();
        final Set<UUID> format = new HashSet<>();
        final Set<UUID> spy = new HashSet<>();
        final Map<UUID, List<String>> got = new HashMap<>();
        final List<Runnable> queued = new ArrayList<>();
        boolean deferPosts;
        long now = 1_000_000L;
        @Override public void post(Runnable r) { if (deferPosts) queued.add(r); else r.run(); }
        @Override public boolean online(UUID p) { return online.contains(p); }
        @Override public java.util.Collection<UUID> onlinePlayers() { return new ArrayList<>(online); }
        @Override public void send(UUID p, Text t) { if (online.contains(p)) got.computeIfAbsent(p, k -> new ArrayList<>()).add(t.getString()); }
        @Override public boolean canFormat(UUID p) { return format.contains(p); }
        @Override public boolean canSpy(UUID p) { return spy.contains(p); }
        @Override public long nowMs() { return now; }
        List<String> of(UUID p) { return got.getOrDefault(p, List.of()); }
        void drain() { List<Runnable> l = new ArrayList<>(queued); queued.clear(); l.forEach(Runnable::run); }
    }

    static final class FakeBus implements ChatBus {
        boolean enabled = true, connected = true, failPublish;
        final List<ClanChatMessage> published = new ArrayList<>();
        final Map<UUID, Boolean> saved = new HashMap<>();
        final Map<UUID, Long> remembered = new HashMap<>();
        @Override public boolean enabled() { return enabled; }
        @Override public boolean connected() { return connected; }
        @Override public void start(com.cobblegames.clans.config.ClansConfig c, Consumer<ClanChatMessage> cb) { }
        @Override public void publish(ClanChatMessage m, Runnable onFail) { published.add(m); if (failPublish || !connected) onFail.run(); }
        @Override public void saveToggle(UUID p, long clanId, boolean on, long ttl) { saved.put(p, on); if (on) remembered.put(p, clanId); else remembered.remove(p); }
        @Override public void loadToggle(UUID p, Consumer<Long> cb) { cb.accept(remembered.get(p)); }
        @Override public void close() { }
    }

    static final UUID A = UUID.nameUUIDFromBytes("a".getBytes()), B = UUID.nameUUIDFromBytes("b".getBytes()),
            C = UUID.nameUUIDFromBytes("c".getBytes()), STAFF = UUID.nameUUIDFromBytes("s".getBytes());

    FakePlatform pf;
    FakeBus bus;
    AtomicReference<ClanSnapshot> snap;
    AtomicReference<ClanSettings> settings;
    Set<UUID> muted;
    ClanChatService svc;

    static ClanSnapshot snapshot(Map<Long, List<UUID>> clans) {
        Map<Long, ClanView> cv = new HashMap<>();
        Map<UUID, PlayerClanView> pv = new HashMap<>();
        TagRender tag = new TagRender("<red>[T]", "&c[T]", "&c[T]", "[T]");
        clans.forEach((id, members) -> {
            cv.put(id, new ClanView(id, "Clan" + id, tag, ClanState.ACTIVE, 1, 0, 10, members.size(), 0, 0, members.get(0), "L", Recruiting.OPEN,
                    "", 0, Division.BRONZE, 0, 0, List.of(), members, 1));
            for (UUID m : members) pv.put(m, new PlayerClanView(m, id, ClanRole.MEMBER, tag, 1));
        });
        return new ClanSnapshot(pv, cv, Map.of(), List.of(), 1, 1, false);
    }

    @BeforeEach
    void setUp() {
        pf = new FakePlatform();
        bus = new FakeBus();
        snap = new AtomicReference<>(snapshot(Map.of(1L, List.of(A, B), 2L, List.of(C))));
        settings = new AtomicReference<>(ClanSettings.defaults());
        muted = new HashSet<>();
        pf.online.addAll(List.of(A, B, C, STAFF));
        svc = new ClanChatService("survival", snap::get, settings::get, bus, pf, muted::contains, new ChatLog() { });
    }

    void set(String k, String v) {
        Map<String, String> m = new HashMap<>(settings.get().raw());
        m.put(k, v);
        settings.set(new ClanSettings(m));
    }

    @Test
    void messageReachesOnlyOnlineClanMembersAndIsPublished() {
        assertTrue(svc.send(A, "Ash", "hola equipo").ok());
        assertEquals(1, pf.of(A).size());
        assertEquals(1, pf.of(B).size());
        assertTrue(pf.of(B).get(0).contains("Ash") && pf.of(B).get(0).contains("hola equipo") && pf.of(B).get(0).contains("[T]"), pf.of(B).get(0));
        assertTrue(pf.of(C).isEmpty(), "another clan must not see it");
        assertEquals(1, bus.published.size());
        assertEquals(1L, bus.published.get(0).clanId());
    }

    @Test
    void ownEchoAndDuplicateRemoteAreShownOnce() {
        svc.send(A, "Ash", "uno");
        svc.onRemote(bus.published.get(0));                       // our own message coming back from Redis
        assertEquals(1, pf.of(B).size());
        ClanChatMessage remote = new ClanChatMessage("r-1", "survival2", 1L, "Clan1", "&c[T]", "[T]", C, "Misty", "desde otro nodo", false, 5L);
        svc.onRemote(remote);
        svc.onRemote(remote);
        assertEquals(2, pf.of(B).size(), "remote delivered once");
        assertTrue(pf.of(B).get(1).contains("desde otro nodo"));
    }

    @Test
    void remoteMessageIsDeliveredOnTheServerThreadOnly() {
        pf.deferPosts = true;
        svc.onRemote(new ClanChatMessage("r-2", "lobby", 1L, "Clan1", "", "", C, "Misty", "hola", false, 5L));
        assertTrue(pf.of(B).isEmpty(), "nothing before the server thread runs it");
        pf.drain();
        assertEquals(1, pf.of(B).size());
    }

    @Test
    void remoteTextIsCleanedAgain() {
        svc.onRemote(new ClanChatMessage("r-3", "x", 1L, "Clan1", "", "", C, "Evil", "&4rojo §k", false, 5L));
        String line = pf.of(B).get(0);
        assertFalse(line.contains("§") || line.contains("") || line.contains("&4"), line);
    }

    @Test
    void cooldownAndLengthAndEmpty() {
        assertTrue(svc.send(A, "Ash", "uno").ok());
        ClanChatService.Sent r = svc.send(A, "Ash", "dos");
        assertEquals(ClanChatService.Result.COOLDOWN, r.result());
        assertTrue(r.arg() > 0 && r.arg() <= 1500);
        pf.now += 1500;
        assertTrue(svc.send(A, "Ash", "dos").ok());
        set("chatMaxLength", "10");
        pf.now += 5000;
        assertEquals(ClanChatService.Result.TOO_LONG, svc.send(A, "Ash", "x".repeat(11)).result());
        assertEquals(ClanChatService.Result.EMPTY, svc.send(A, "Ash", "   ").result());
        set("chatCooldownMs", "0");
        assertTrue(svc.send(A, "Ash", "a").ok());
        assertTrue(svc.send(A, "Ash", "b").ok());
    }

    @Test
    void failedAttemptsDoNotBurnTheCooldown() {
        assertEquals(ClanChatService.Result.EMPTY, svc.send(A, "Ash", "").result());
        assertTrue(svc.send(A, "Ash", "ok").ok());
    }

    @Test
    void mutedPlayerCannotSendNorUseToggleMode() {
        muted.add(A);
        assertEquals(ClanChatService.Result.MUTED, svc.send(A, "Ash", "hola").result());
        assertTrue(pf.of(B).isEmpty());
        assertEquals(ClanChatService.ToggleResult.ON, svc.toggle(A, true));
        assertTrue(svc.interceptPublic(A, "Ash", "hola"), "muted + toggled: the message is still kept out of public chat");
        assertTrue(pf.of(A).get(0).contains("silenciado"));
        assertTrue(pf.of(B).isEmpty());
        assertTrue(bus.published.isEmpty());
    }

    @Test
    void noClanAndDisabled() {
        UUID loner = UUID.randomUUID();
        pf.online.add(loner);
        assertEquals(ClanChatService.Result.NO_CLAN, svc.send(loner, "Solo", "hola").result());
        assertEquals(ClanChatService.ToggleResult.NO_CLAN, svc.toggle(loner, null));
        set("chatEnabled", "false");
        assertEquals(ClanChatService.Result.DISABLED, svc.send(A, "Ash", "hola").result());
        assertEquals(ClanChatService.ToggleResult.DISABLED, svc.toggle(A, null));
    }

    @Test
    void formatCodesNeedThePermission() {
        pf.format.add(B);
        svc.send(A, "Ash", "&chola &lfuerte");
        assertTrue(pf.of(A).get(0).endsWith("hola fuerte"), pf.of(A).get(0));
        assertFalse(bus.published.get(0).fmt());
        pf.now += 10_000;
        svc.send(B, "Brock", "&chola");
        assertTrue(bus.published.get(1).fmt());
        assertEquals("&chola", bus.published.get(1).text(), "kept on the wire for the receivers to colour");
        assertTrue(pf.of(A).get(1).endsWith("hola"), pf.of(A).get(1));
    }

    @Test
    void toggleLifecycleInterceptsThenLeavingTheClanReturnsToPublic() {
        assertFalse(svc.interceptPublic(A, "Ash", "publico"), "not toggled: public chat untouched");
        assertEquals(ClanChatService.ToggleResult.ON, svc.toggle(A, null));
        assertEquals(Boolean.TRUE, bus.saved.get(A));
        assertTrue(svc.interceptPublic(A, "Ash", "privado"));
        assertTrue(pf.of(B).get(0).contains("privado"));
        // kicked / clan disbanded: the snapshot no longer lists A
        snap.set(snapshot(Map.of(1L, List.of(B), 2L, List.of(C))));
        assertTrue(svc.interceptPublic(A, "Ash", "ya sin clan"), "swallowed: it was typed as a private message, never leaks to public");
        assertTrue(pf.of(A).stream().anyMatch(l -> l.contains("NO se envió")));
        assertFalse(svc.interceptPublic(A, "Ash", "ahora si publico"), "next message is public");
        assertFalse(svc.toggled(A));
        assertEquals(Boolean.FALSE, bus.saved.get(A), "redis key cleared");
        assertTrue(pf.of(A).stream().anyMatch(l -> l.contains("Ya no estás en un clan")));
        snap.set(snapshot(Map.of(2L, List.of(C))));                 // whole clan disbanded
        assertEquals(ClanChatService.ToggleResult.NO_CLAN, svc.toggle(B, true));
    }

    @Test
    void toggleOffAndSwitchOffInterception() {
        svc.toggle(A, true);
        assertEquals(ClanChatService.ToggleResult.OFF, svc.toggle(A, null));
        assertFalse(svc.interceptPublic(A, "Ash", "x"));
        svc.toggle(A, true);
        set("chatToggleIntercept", "false");
        assertTrue(svc.interceptPublic(A, "Ash", "x"), "admin switched it off live: that private message is swallowed once with a notice");
        assertFalse(svc.toggled(A));
        assertEquals(Boolean.FALSE, bus.saved.get(A));
        assertTrue(pf.of(A).stream().anyMatch(l -> l.contains("NO se envió")));
        assertFalse(svc.interceptPublic(A, "Ash", "y"));
    }

    @Test
    void toggleSurvivesANodeHopThroughRedis() {
        svc.toggle(A, true);
        svc.onQuit(A);
        assertFalse(svc.toggled(A), "node-local state dropped on quit");
        assertEquals(1L, bus.remembered.get(A), "redis still remembers (value = clan id)");
        pf.deferPosts = true;
        svc.onJoin(A);                                              // other node: same bus, loaded asynchronously
        assertFalse(svc.toggled(A));
        pf.drain();
        assertTrue(svc.toggled(A));
        assertTrue(pf.of(A).stream().anyMatch(l -> l.contains("modo chat de clan")));
    }

    @Test
    void joinForgetsTheModeOfAPlayerWhoLeftTheClanAway() {
        bus.remembered.put(C, 2L);
        snap.set(snapshot(Map.of(1L, List.of(A, B), 3L, List.of(C))));   // C is in another clan now
        svc.onJoin(C);
        assertFalse(svc.toggled(C));
        assertFalse(bus.remembered.containsKey(C));
    }

    @Test
    void joinWithNoSnapshotEntryLeavesTheKeyAlone() {
        bus.remembered.put(C, 2L);
        snap.set(snapshot(Map.of(1L, List.of(A, B))));              // sync lag or really gone: not restored, key left to expire
        svc.onJoin(C);
        assertFalse(svc.toggled(C));
        assertTrue(bus.remembered.containsKey(C));
    }

    @Test
    void explicitToggleBeforeTheAsyncRestoreWins() {
        svc.toggle(A, true);
        svc.onQuit(A);
        pf.deferPosts = true;
        svc.onJoin(A);                                              // restore pending
        assertEquals(ClanChatService.ToggleResult.OFF, svc.toggle(A, false));   // /cc off right after joining
        pf.drain();
        assertFalse(svc.toggled(A), "the late restore must not flip it back on");
    }

    @Test
    void restoreIsIgnoredForADifferentClanId() {
        bus.remembered.put(A, 2L);                                  // A is in clan 1
        svc.onJoin(A);
        assertFalse(svc.toggled(A));
    }

    @Test
    void senderStillGetsTheirOwnMessageWhenTheClanRowIsMissing() {
        Map<Long, ClanView> cv = new HashMap<>(snap.get().clans());
        cv.remove(1L);
        ClanSnapshot s0 = snap.get();
        snap.set(new ClanSnapshot(s0.players(), cv, Map.of(), List.of(), 1, 1, false));
        assertTrue(svc.send(A, "Ash", "hola").ok());
        assertEquals(1, pf.of(A).size());
    }

    @Test
    void publishIsAttemptedEvenWhenTheSubscriberFlagIsDown() {
        bus.connected = false;
        svc.send(A, "Ash", "uno");
        assertEquals(1, bus.published.size(), "the publisher has its own connection: always try");
    }

    @Test
    void redisDownDeliversLocallyAndWarnsTheSenderRateLimited() {
        bus.connected = false;
        assertTrue(svc.send(A, "Ash", "uno").ok());
        assertEquals(1, pf.of(B).size(), "local delivery still works");
        assertEquals(2, pf.of(A).size(), "own copy + warning");
        assertTrue(pf.of(A).get(1).contains("otros servidores"));
        pf.now += 2000;
        svc.send(A, "Ash", "dos");
        assertEquals(3, pf.of(A).size(), "warning rate-limited: only the message copy was added");
        pf.now += 200_000;
        svc.send(A, "Ash", "tres");
        assertEquals(5, pf.of(A).size(), "warned again after chatRedisWarnSec");
    }

    @Test
    void publishFailureAlsoWarns() {
        bus.failPublish = true;
        svc.send(A, "Ash", "uno");
        assertTrue(pf.of(A).stream().anyMatch(l -> l.contains("otros servidores")));
    }

    @Test
    void redisNotConfiguredIsSilent() {
        bus.enabled = false;
        bus.connected = false;
        svc.send(A, "Ash", "uno");
        assertEquals(1, pf.of(A).size());
    }

    @Test
    void spiesSeeEveryClanWithTheClanNamePrefixedAndOnlyWithPermissionAndSwitchOn() {
        set("chatSpyAuto", "false");                                // 0.1.8.1 behaviour: opt-in per session
        pf.spy.add(STAFF);
        svc.send(A, "Ash", "secreto");
        assertTrue(pf.of(STAFF).isEmpty(), "default off");
        assertTrue(svc.spy(STAFF, true));
        pf.now += 5000;
        svc.send(A, "Ash", "visible");
        assertEquals(1, pf.of(STAFF).size());
        assertTrue(pf.of(STAFF).get(0).contains("Clan1") && pf.of(STAFF).get(0).contains("visible"), pf.of(STAFF).get(0));
        assertEquals(1, pf.of(A).stream().filter(l -> l.contains("visible")).count(), "members get the normal format once");
        // a remote message from another clan too
        svc.onRemote(new ClanChatMessage("r-9", "lobby", 2L, "Clan2", "", "", C, "Misty", "otro clan", false, 1L));
        assertEquals(2, pf.of(STAFF).size());
        assertTrue(pf.of(STAFF).get(1).contains("Clan2"));
        pf.spy.remove(STAFF);                                       // permission revoked: stops at once
        pf.now += 5000;
        svc.send(A, "Ash", "ya no");
        assertEquals(2, pf.of(STAFF).size());
        pf.spy.add(STAFF);
        svc.onQuit(STAFF);
        pf.now += 5000;
        svc.send(A, "Ash", "tras salir");
        assertEquals(2, pf.of(STAFF).size(), "spy mode is per session");
    }

    @Test
    void autoSpyShowsEveryClanToStaffWithPermissionWithoutAnyCommand() {
        pf.online.add(STAFF);
        assertTrue(svc.spying(STAFF), "default on");
        svc.send(A, "Ash", "antes del permiso");
        assertTrue(pf.of(STAFF).isEmpty(), "no permission yet (LuckPerms not resolved): nothing, no error");
        pf.spy.add(STAFF);                                          // permission resolves after join: evaluated at delivery time
        pf.now += 5000;
        svc.send(A, "Ash", "visible");
        assertEquals(1, pf.of(STAFF).size());
        assertTrue(pf.of(STAFF).get(0).contains("Clan1") && pf.of(STAFF).get(0).contains("visible"));
        assertEquals(1, pf.of(A).stream().filter(l -> l.contains("visible")).count(), "members keep the normal format, once");
        assertFalse(pf.of(A).stream().anyMatch(l -> l.contains("Espía")), "members never get the spy copy");
        svc.onRemote(new ClanChatMessage("r-1", "lobby", 2L, "Clan2", "", "", C, "Misty", "remoto", false, 1L));
        assertEquals(2, pf.of(STAFF).size(), "remote clans too");
        pf.online.add(B);                                           // a player without permission never gets it
        pf.now += 5000;
        svc.send(A, "Ash", "x");
        assertFalse(pf.of(C).stream().anyMatch(l -> l.contains("Espía")));
    }

    @Test
    void autoSpyMemberOfTheClanGetsTheNormalFormatNotTheSpyCopy() {
        pf.online.add(A);
        pf.spy.add(A);                                              // a staff member inside the clan
        svc.send(A, "Ash", "hola");
        assertEquals(1, pf.of(A).size());
        assertFalse(pf.of(A).get(0).contains("Espía"));
    }

    @Test
    void autoSpyOptOutIsPerSessionAndCanComeBack() {
        pf.online.add(STAFF);
        pf.spy.add(STAFF);
        assertFalse(svc.spy(STAFF, null), "flip: auto-on becomes off");
        svc.send(A, "Ash", "uno");
        assertTrue(pf.of(STAFF).isEmpty());
        assertTrue(svc.spy(STAFF, true));
        pf.now += 5000;
        svc.send(A, "Ash", "dos");
        assertEquals(1, pf.of(STAFF).size());
        svc.spy(STAFF, false);
        svc.onQuit(STAFF);
        pf.now += 5000;
        svc.send(A, "Ash", "tres");
        assertEquals(2, pf.of(STAFF).size(), "opt-out is dropped on quit: auto-spy is back");
    }

    @Test
    void settingOffRestoresTheOptInBehaviourLive() {
        pf.online.add(STAFF);
        pf.spy.add(STAFF);
        set("chatSpyAuto", "false");
        svc.send(A, "Ash", "uno");
        assertTrue(pf.of(STAFF).isEmpty(), "needs /clanadmin espiar again");
        assertFalse(svc.spying(STAFF));
        assertTrue(svc.spy(STAFF, true));
        pf.now += 5000;
        svc.send(A, "Ash", "dos");
        assertEquals(1, pf.of(STAFF).size());
        set("chatSpyAuto", "true");                                 // back on: the legacy opt-in set is irrelevant
        pf.now += 5000;
        svc.send(A, "Ash", "tres");
        assertEquals(2, pf.of(STAFF).size());
    }

    @Test
    void toggleLineIsConsumedAndDeliveredExactlyOnceIncludingSpy() {
        pf.online.add(STAFF);
        pf.spy.add(STAFF);
        svc.toggle(A, true);
        assertTrue(svc.interceptPublic(A, "Ash", "privado"));
        assertEquals(1, pf.of(A).stream().filter(l -> l.contains("privado")).count());
        assertEquals(1, pf.of(STAFF).size());
        assertEquals(1, bus.published.size());
    }

    @Test
    void wireRoundTripAndMalformedPayloads() {
        ClanChatMessage m = new ClanChatMessage("id1", "n", 7L, "Nombre", "&c[T]", "[T]", A, "Ash", "hola \"q\" \\", true, 99L);
        assertEquals(m, ClanChatMessage.parse(m.toJson()));
        assertNull(ClanChatMessage.parse("{"));
        assertNull(ClanChatMessage.parse("{\"v\":2}"));
        assertNull(ClanChatMessage.parse(null));
        assertNull(ClanChatMessage.parse("x".repeat(ClanChatMessage.MAX_WIRE + 1)));
        assertNull(ClanChatMessage.parse("{\"v\":1,\"i\":\"a\",\"c\":1,\"u\":\"no-uuid\",\"m\":\"x\",\"f\":false,\"t\":1}"));
    }
}
