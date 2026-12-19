package com.cobblegames.clans.chat;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.model.SettingKeys;
import com.cobblegames.clans.sync.ClanSnapshot;
import net.minecraft.text.Text;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Cross-server clan chat. Everything here runs on the server thread, in memory, with no I/O: the Redis threads and the log thread are reached
 * through {@link ChatBus} / {@link ChatLog} (queue only); a remote message comes back through {@link ChatPlatform#post}.
 * <p>State: {@code toggled} = players in clan-chat mode on THIS node (carried across nodes by the Redis toggle key, loaded at join);
 * {@code spies} / {@code spyOptOut} = staff spy switch (per session; default ON for everyone with the permission, setting chatSpyAuto); cooldown / warning clocks; a bounded set of recent
 * message ids so a node never shows a message twice (its own echo included).
 */
public final class ClanChatService {
    public enum Result { SENT, DISABLED, NO_CLAN, MUTED, COOLDOWN, EMPTY, TOO_LONG }

    /** {@code arg}: remaining cooldown in ms for COOLDOWN, the maximum length for TOO_LONG. */
    public record Sent(Result result, long arg) {
        public boolean ok() { return result == Result.SENT; }
    }

    public enum ToggleResult { ON, OFF, NO_CLAN, DISABLED }

    private static final int SEEN_MAX = 1024;

    private final String nodeId;
    private final Supplier<ClanSnapshot> snapshot;
    private final Supplier<ClanSettings> settings;
    private final ChatBus bus;
    private final ChatPlatform platform;
    private final ChatMute mute;
    private final ChatLog log;

    private final Set<UUID> toggled = ConcurrentHashMap.newKeySet();
    /** Staff who switched /clanadmin espiar ON while {@code chatSpyAuto} is off (the 0.1.8.1 opt-in behaviour). */
    private final Set<UUID> spies = ConcurrentHashMap.newKeySet();
    /** Staff who switched /clanadmin espiar OFF for this session while {@code chatSpyAuto} is on. */
    private final Set<UUID> spyOptOut = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Long> lastSent = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastWarn = new ConcurrentHashMap<>();
    /** Players who set the mode themselves since joining: the async restore from Redis must not override that. */
    private final Set<UUID> touched = ConcurrentHashMap.newKeySet();
    private final Map<String, Boolean> seen = java.util.Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, false) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Boolean> e) { return size() > SEEN_MAX; }
    });

    public ClanChatService(String nodeId, Supplier<ClanSnapshot> snapshot, Supplier<ClanSettings> settings, ChatBus bus, ChatPlatform platform,
                           ChatMute mute, ChatLog log) {
        this.nodeId = nodeId;
        this.snapshot = snapshot;
        this.settings = settings;
        this.bus = bus;
        this.platform = platform;
        this.mute = mute;
        this.log = log;
    }

    // ------------------------------------------------------------------------------------------------ sending

    /** Server thread. Sends {@code raw} to the sender's clan on every node. */
    public Sent send(UUID sender, String senderName, String raw) {
        ClanSettings s = settings.get();
        if (!s.bool(SettingKeys.CHAT_ENABLED)) return new Sent(Result.DISABLED, 0);
        ClanSnapshot snap = snapshot.get();
        PlayerClanView mine = snap.players().get(sender);
        ClanView clan = mine == null ? null : snap.clans().get(mine.clanId());
        if (mine == null) return new Sent(Result.NO_CLAN, 0);
        if (mute.muted(sender)) return new Sent(Result.MUTED, 0);
        int max = (int) s.num(SettingKeys.CHAT_MAX_LENGTH);
        boolean fmt = platform.canFormat(sender);
        ChatText.Clean clean = ChatText.sanitize(raw, fmt, max);
        if (!clean.ok()) return new Sent(clean.problem() == ChatText.Problem.EMPTY ? Result.EMPTY : Result.TOO_LONG, max);
        long now = platform.nowMs();
        long cd = s.num(SettingKeys.CHAT_COOLDOWN_MS);
        Long last = lastSent.get(sender);
        if (last != null && now - last < cd) return new Sent(Result.COOLDOWN, cd - (now - last));
        lastSent.put(sender, now);

        String tagTab = clan == null ? mine.tag().tab() : clan.tag().tab();
        String tagPlain = clan == null ? mine.tag().plain() : clan.tag().plain();
        ClanChatMessage m = new ClanChatMessage(UUID.randomUUID().toString(), nodeId, mine.clanId(), clan == null ? "" : clan.name(),
                tagTab == null ? "" : tagTab, tagPlain == null ? "" : tagPlain, sender, senderName, clean.text(), fmt, now);
        seen.put(m.id(), Boolean.TRUE);
        deliver(m, s);
        if (s.bool(SettingKeys.CHAT_LOG_ENABLED)) log.append(now, nodeId, m.clanId(), m.tagPlain(), sender, senderName, clean.text());
        if (bus.enabled()) {
            // always try: the subscriber flag only says the SUBSCRIBE socket is up, the publisher has its own connection; a failure comes back
            // through onFail (Redis thread -> server thread) and warns the sender
            bus.publish(m, () -> platform.post(() -> warnRedis(sender)));
        }
        return new Sent(Result.SENT, 0);
    }

    /** Any thread (Redis subscriber). Dedupes by id, then delivers on the server thread. */
    public void onRemote(ClanChatMessage m) {
        if (seen.put(m.id(), Boolean.TRUE) != null) return;
        platform.post(() -> {
            ClanSettings s = settings.get();
            if (!s.bool(SettingKeys.CHAT_ENABLED)) return;
            // the payload came from another node (maybe another version): clean it again, without a length verdict
            ChatText.Clean c = ChatText.sanitize(m.text(), m.fmt(), 512);
            if (c.text().isEmpty()) return;
            deliver(new ClanChatMessage(m.id(), m.node(), m.clanId(), m.clanName(), m.tag(), m.tagPlain(), m.sender(), m.senderName(), c.text(),
                    m.fmt(), m.ts()), s);
        });
    }

    /** Server thread: local members of the clan, then the staff spies who are not members. */
    void deliver(ClanChatMessage m, ClanSettings s) {
        ClanView clan = snapshot.get().clans().get(m.clanId());
        List<UUID> members = clan == null ? List.of() : clan.memberUuids();
        Text tag = MembershipMessages.legacy(m.tag());
        String clanName = m.clanName().isEmpty() && clan != null ? clan.name() : m.clanName();
        Text normal = format("chat.format", tag, clanName, m);
        for (UUID u : members) platform.send(u, normal);
        // the snapshot lists the sender but not the clan row (sync gap): never leave the sender with no feedback
        if (clan == null && nodeId.equals(m.node())) platform.send(m.sender(), normal);
        boolean auto = s.bool(SettingKeys.CHAT_SPY_AUTO);
        // auto: every online player, permission evaluated NOW (LuckPerms can resolve after join); legacy: only the opted-in ones
        Collection<UUID> candidates = auto ? platform.onlinePlayers() : spies;
        if (candidates.isEmpty()) return;
        Text spy = null;
        for (UUID u : candidates) {
            if (auto ? spyOptOut.contains(u) : false) continue;
            if (members.contains(u) || !platform.online(u) || !platform.canSpy(u)) continue;
            if (spy == null) spy = format("chat.format.spy", tag, clanName, m);
            platform.send(u, spy);
        }
    }

    static Text format(String key, Text tag, String clanName, ClanChatMessage m) {
        return ChatText.render(MembershipMessages.template(key), Map.of("tag", tag),
                Map.of("clan", clanName, "jugador", m.senderName(), "mensaje", m.text(), "nodo", m.node()), "mensaje", m.fmt());
    }

    private void warnRedis(UUID sender) {
        long now = platform.nowMs();
        long gap = settings.get().num(SettingKeys.CHAT_REDIS_WARN_SEC) * 1000L;
        Long prev = lastWarn.get(sender);
        if (prev != null && now - prev < gap) return;
        lastWarn.put(sender, now);
        platform.send(sender, MembershipMessages.text("chat.redis_down"));
    }

    // ------------------------------------------------------------------------------------------------ toggle mode

    public boolean toggled(UUID player) { return toggled.contains(player); }

    /** @param desired null = flip. */
    public ToggleResult toggle(UUID player, Boolean desired) {
        ClanSettings s = settings.get();
        if (!s.bool(SettingKeys.CHAT_ENABLED)) return ToggleResult.DISABLED;
        PlayerClanView mine = snapshot.get().players().get(player);
        touched.add(player);
        if (mine == null) {
            if (toggled.remove(player)) bus.saveToggle(player, 0L, false, 0);
            return ToggleResult.NO_CLAN;
        }
        boolean now = desired == null ? !toggled.contains(player) : desired;
        if (now) toggled.add(player);
        else toggled.remove(player);
        bus.saveToggle(player, mine.clanId(), now, Math.max(1L, s.num(SettingKeys.CHAT_TOGGLE_TTL_HOURS)) * 3600L);
        return now ? ToggleResult.ON : ToggleResult.OFF;
    }

    /**
     * The public-chat hook. Server thread, no I/O. @return true = the chat message was consumed (cancel it from public chat).
     * A toggled player who lost the clan (left, kicked, clan disbanded: the snapshot no longer lists them), or whose mode was switched off by an
     * admin (chatEnabled / chatToggleIntercept false), is switched off here, told so, and THAT message is swallowed: they typed it believing it
     * was private, so it must never leak to public chat. They resend it.
     */
    public boolean interceptPublic(UUID sender, String senderName, String raw) {
        if (!toggled.contains(sender)) return false;
        ClanSettings s = settings.get();
        if (!s.bool(SettingKeys.CHAT_ENABLED) || !s.bool(SettingKeys.CHAT_TOGGLE_INTERCEPT)) {
            toggled.remove(sender);
            bus.saveToggle(sender, 0L, false, 0);
            platform.send(sender, MembershipMessages.text("chat.auto_off_disabled"));
            return true;
        }
        if (!inClan(sender)) {
            toggled.remove(sender);
            bus.saveToggle(sender, 0L, false, 0);
            platform.send(sender, MembershipMessages.text("chat.auto_off"));
            return true;
        }
        Sent r = send(sender, senderName, raw);
        if (!r.ok()) platform.send(sender, reply(r));
        return true;
    }

    private boolean inClan(UUID p) { return snapshot.get().players().containsKey(p); }

    /**
     * Join (server thread): restore the mode another node left on. The Redis read is async; the result is applied on the server thread. The
     * stored value is the clan id the mode was set for: it is restored only for that same clan, and only if the player did not touch the mode
     * since joining. A player the snapshot does not list yet (sync lag) is left alone: the key expires by itself.
     */
    public void onJoin(UUID player) {
        touched.remove(player);
        if (!bus.enabled()) return;
        bus.loadToggle(player, clanId -> {
            if (clanId == null || clanId <= 0) return;
            platform.post(() -> {
                if (!platform.online(player) || touched.contains(player)) return;
                PlayerClanView mine = snapshot.get().players().get(player);
                if (mine == null) return;
                if (mine.clanId() == clanId) {
                    if (settings.get().bool(SettingKeys.CHAT_ENABLED) && toggled.add(player)) platform.send(player, MembershipMessages.text("chat.restored"));
                } else {
                    bus.saveToggle(player, 0L, false, 0);   // in another clan now: forget the old mode
                }
            });
        });
    }

    /** Disconnect (server thread): drop the node-local state. The Redis key stays so the next node restores the mode. */
    public void onQuit(UUID player) {
        toggled.remove(player);
        spies.remove(player);
        spyOptOut.remove(player);
        lastSent.remove(player);
        lastWarn.remove(player);
        touched.remove(player);
    }

    // ------------------------------------------------------------------------------------------------ staff spy

    /** True when staff see every clan chat by default ({@code chatSpyAuto}); /clanadmin espiar is then a per-session opt-out. */
    public boolean spyAuto() { return settings.get().bool(SettingKeys.CHAT_SPY_AUTO); }

    /** @param desired null = flip. @return the new state (true = this staff member is shown the clan chats). */
    public boolean spy(UUID staff, Boolean desired) {
        boolean now = desired == null ? !spying(staff) : desired;
        if (spyAuto()) {
            if (now) spyOptOut.remove(staff);
            else spyOptOut.add(staff);
        } else {
            if (now) spies.add(staff);
            else spies.remove(staff);
        }
        return now;
    }

    /** The session switch only (the permission is checked at delivery). */
    public boolean spying(UUID staff) { return spyAuto() ? !spyOptOut.contains(staff) : spies.contains(staff); }

    public Collection<UUID> spiesView() { return Set.copyOf(spies); }

    // ------------------------------------------------------------------------------------------------ replies

    public static Text reply(Sent r) {
        return switch (r.result()) {
            case DISABLED -> MembershipMessages.text("chat.err.disabled");
            case NO_CLAN -> MembershipMessages.text("chat.err.no_clan");
            case MUTED -> MembershipMessages.text("chat.err.muted");
            case COOLDOWN -> MembershipMessages.text("chat.err.cooldown", "s", Math.max(1L, (r.arg() + 999) / 1000));
            case EMPTY -> MembershipMessages.text("chat.err.empty");
            case TOO_LONG -> MembershipMessages.text("chat.err.too_long", "max", r.arg());
            case SENT -> Text.empty();
        };
    }

    public static Text reply(ToggleResult r) {
        return switch (r) {
            case ON -> MembershipMessages.text("chat.on");
            case OFF -> MembershipMessages.text("chat.off");
            case NO_CLAN -> MembershipMessages.text("chat.err.no_clan");
            case DISABLED -> MembershipMessages.text("chat.err.disabled");
        };
    }

    static void debug(String m) { ClansMod.LOGGER.debug("[RiskersClans] chat: {}", m); }
}
