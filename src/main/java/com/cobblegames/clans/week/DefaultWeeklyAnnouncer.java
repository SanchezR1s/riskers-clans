package com.cobblegames.clans.week;

import com.cobblegames.clans.ClansMod;
import com.cobblegames.clans.command.Notifier;
import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.db.DbClock;
import com.cobblegames.clans.db.DbExecutor;
import com.cobblegames.clans.membership.MembershipMessages;
import com.cobblegames.clans.model.ClanRole;
import com.cobblegames.clans.model.ClanState;
import com.cobblegames.clans.model.ClanView;
import com.cobblegames.clans.model.PlayerClanView;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.sync.ClanSnapshot;
import com.cobblegames.clans.sync.SettingsHolder;
import com.cobblegames.clans.sync.SnapshotHolder;
import com.cobblegames.clans.util.Periodic;
import net.minecraft.text.MutableText;
import net.minecraft.text.Text;
import net.minecraft.text.TextColor;
import net.minecraft.util.Formatting;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * The weekly announcements (C7): WHICH events fire, when, to whom and in which colour is data ({@link AnnouncementsConfig}, announcements.json,
 * hot-reloadable); the defaults reproduce Wed 20:00 partial, Fri 20:00 goal reminder, Fri 20:02 / Sat 18:00 / Sun 18:00 tax warnings, Sun 20:00
 * final stretch, plus the happy hour start of every {@code happyHourWindows} window. Everything is computed from the immutable snapshot (no SQL),
 * checked from the DB executor every {@code checkSeconds} (a handful of comparisons; the period is re-read after every run) and delivered through
 * the Notifier (server thread, Components only, hours always "hora de Chile"). Each (week, event id) fires once per boot inside a
 * {@code windowSeconds} window after its time.
 */
public final class DefaultWeeklyAnnouncer implements WeeklyAnnouncer {
    private final DbExecutor executor;
    private final DbClock clock;
    private final WeekCalendar calendar;
    private final SnapshotHolder snapshot;
    private final SettingsHolder settings;
    private final ServiceRegistry services;
    private final BooleanSupplier missionsActive;
    private final Set<String> fired = new HashSet<>();   // DB-executor thread only
    private volatile AnnouncementsConfig cfg = AnnouncementsConfig.defaults();
    private boolean started;
    private Periodic task;

    public DefaultWeeklyAnnouncer(DbExecutor executor, DbClock clock, WeekCalendar calendar, SnapshotHolder snapshot, SettingsHolder settings,
                                  ServiceRegistry services, BooleanSupplier missionsActive) {
        this.executor = executor;
        this.clock = clock;
        this.calendar = calendar;
        this.snapshot = snapshot;
        this.settings = settings;
        this.services = services;
        this.missionsActive = missionsActive;
    }

    /** Swap step of a reload (any thread): one volatile write of an immutable object. */
    public void config(AnnouncementsConfig c) { this.cfg = c == null ? AnnouncementsConfig.defaults() : c; }

    @Override
    public void start() {
        if (started) return;
        started = true;
        task = executor.periodic(this::tick, cfg.checkSeconds() * 1000L, () -> cfg.checkSeconds() * 1000L, 5_000L, 300_000L);
    }

    /** Events whose window is open at {@code now} and that have not fired this week yet (marks them fired). */
    static List<AnnouncementsConfig.Event> due(AnnouncementsConfig c, WeekCalendar calendar, long now, int week, Set<String> fired) {
        List<AnnouncementsConfig.Event> out = new ArrayList<>();
        for (AnnouncementsConfig.Event ev : c.events().values()) {
            if (!ev.enabled()) continue;
            long at = calendar.at(week, ev.day(), ev.hour(), ev.minute());
            if (now < at || now >= at + c.windowSeconds()) continue;
            if (!fired.add(week + ":" + ev.id())) continue;
            out.add(ev);
        }
        return out;
    }

    private void tick() {
        try {
            AnnouncementsConfig c = cfg;   // one volatile read per run
            long now = clock.nowSeconds();
            int week = calendar.weekIdOf(now);
            fired.removeIf(k -> !k.startsWith(week + ":"));
            for (AnnouncementsConfig.Event ev : due(c, calendar, now, week, fired)) fire(c, ev, now);
            long[] hw = calendar.happyWindows(week);   // live happyHourWindows: one announcement per window start
            for (int i = 0; i + 1 < hw.length; i += 2) {
                if (now < hw[i] || now >= hw[i] + c.windowSeconds()) continue;
                if (!fired.add(week + ":HAPPY:" + hw[i])) continue;
                fireHappy(c, hw[i + 1]);
            }
        } catch (RuntimeException e) {
            ClansMod.LOGGER.warn("[RiskersClans] anuncio semanal: {}", e.toString());
        }
    }

    static boolean globalAudience(String a) { return "broadcast".equals(a) || "staff".equals(a); }

    private static Text styled(String line, String style) {
        MutableText t = Text.literal(line);
        if (style == null || style.isEmpty()) return t;
        if (style.startsWith("#")) {
            TextColor col = TextColor.parse(style).result().orElse(null);
            return col == null ? t : t.styled(s -> s.withColor(col));
        }
        Formatting f = Formatting.byName(style);
        return f == null ? t : t.formatted(f);
    }

    private static void send(Notifier n, String audience, ClanView c, ClanSnapshot snap, Text t) {
        switch (audience) {
            case "broadcast" -> n.broadcast(t);
            case "staff" -> n.toStaff(t);
            case "clan" -> n.toClan(c.id(), t);
            case "clan_leaders" -> {
                for (UUID u : c.memberUuids()) {
                    PlayerClanView pv = snap.players().get(u);
                    if (pv != null && (pv.role() == ClanRole.LEADER || pv.role() == ClanRole.OFFICER)) n.toPlayer(u, t);
                }
            }
            default -> { }
        }
    }

    private void fire(AnnouncementsConfig c, AnnouncementsConfig.Event ev, long now) {
        Optional<Notifier> on = services.find(Notifier.class);
        if (on.isEmpty()) return;
        Notifier n = on.get();
        ClanSnapshot snap = snapshot.get();
        long toReset = calendar.secondsUntilReset(now);
        String aud = ev.audience();
        boolean global = globalAudience(aud);
        String key = ev.messageKey();
        switch (ev.kind()) {
            case "partial" -> {
                List<String> lines = AnnounceText.partial(snap.ranking(), snap.clans(), c.topPerDivision());
                if (global) for (String line : lines) send(n, aud, null, snap, styled(line, ev.style()));
                else forLiveClans(snap, cl -> { for (String line : lines) send(n, aud, cl, snap, styled(line, ev.style())); });
            }
            case "goal" -> {
                String line = key.isEmpty() ? AnnounceText.goalReminder(toReset) : MembershipMessages.line(key, "tiempo", AnnounceText.duration(toReset));
                if (global) send(n, aud, null, snap, styled(line, ev.style()));
                else forLiveClans(snap, cl -> send(n, aud, cl, snap, styled(line, ev.style())));
            }
            case "tax" -> forLiveClans(snap, cl -> {
                if (cl.nextTax() > 0 && cl.bankTotal() < cl.nextTax()) {
                    String line = key.isEmpty() ? AnnounceText.taxWarning(cl.bankTotal(), cl.nextTax())
                            : MembershipMessages.line(key, "banco", AnnounceText.money(cl.bankTotal()), "impuesto", AnnounceText.money(cl.nextTax()), "clan", cl.name());
                    send(n, aud, cl, snap, styled(line, ev.style()));
                }
            });
            case "final" -> forLiveClans(snap, cl -> {
                String line = key.isEmpty() ? AnnounceText.finalStretch(cl.name(), cl.missions(), toReset)
                        : MembershipMessages.line(key, "clan", cl.name(), "tiempo", AnnounceText.duration(toReset));
                send(n, aud, cl, snap, styled(line, ev.style()));
            });
            default -> {   // "text": the message key as written, no per-clan data
                String line = MembershipMessages.line(key, "tiempo", AnnounceText.duration(toReset));
                if (global) send(n, aud, null, snap, styled(line, ev.style()));
                else forLiveClans(snap, cl -> send(n, aud, cl, snap, styled(line, ev.style())));
            }
        }
    }

    private void fireHappy(AnnouncementsConfig c, long until) {
        Optional<Notifier> on = services.find(Notifier.class);
        if (on.isEmpty()) return;
        ClanSettings s = settings.get();
        if (!c.happy().enabled() || !missionsActive.getAsBoolean() || !WeekTuning.bool(s, WeekTuning.HAPPY_HOUR_ENABLED, true)) return;
        int pct = (int) WeekTuning.num(s, WeekTuning.HAPPY_HOUR_PCT, 150);
        on.get().broadcast(styled(AnnounceText.happyHour(until, calendar, pct), c.happy().style()));
    }

    private static void forLiveClans(ClanSnapshot snap, java.util.function.Consumer<ClanView> action) {
        for (ClanView c : List.copyOf(snap.clans().values())) {
            if (c.state() == ClanState.ACTIVE || c.state() == ClanState.GRACE) action.accept(c);
        }
    }
}
