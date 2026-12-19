package com.cobblegames.clans.mission;

import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.model.MissionType;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * mission_pool.json (hot reloadable, two-phase through ReloadParticipant): base targets, PtC per event, caps per minute/hour/week and which types
 * are enabled at launch. The parsed State is immutable and swapped atomically; the hot path reads {@link #raw(MissionType)} (array index, no
 * allocation). Caps: perMinuteCap/perHourCap count EVENTS per player (0 = unlimited), perPersonWeekCap counts PtC per player per type per week
 * and is enforced authoritatively in SQL (0 = unlimited).
 */
public final class JsonMissionPool implements MissionPool {
    public static final String FILE = "mission_pool.json";

    /** On-disk model. */
    public static final class FileModel {
        public Map<String, Entry> missions = new LinkedHashMap<>();
        /** Optional (C6): generator knobs, applied from the next generation. Absent = the old constants. */
        public GeneratorEntry generator;
    }

    /** On-disk generator block; every field optional (null = default). */
    public static final class GeneratorEntry {
        public Integer specialities, bonusMissions, activeWindowDays, minActive, maxActive;
        public Double scaleDivisor, scaleExponent;
    }

    public static final class Entry {
        public long baseTarget;
        public int pointsPerEvent;
        public int perMinuteCap;
        public int perHourCap;
        public int perPersonWeekCap;
        public boolean launchEnabled;
        public boolean alwaysDoable;
        /** C6, all optional (null = default). */
        public String label, description;
        public Boolean speciality;
        public Integer shinyWeight, legendaryWeight, challengePtc, defensePtc, pairPerDay, pairPerWeek;

        public Entry() {}

        Entry(long baseTarget, int pointsPerEvent, int perMinuteCap, int perHourCap, int perPersonWeekCap, boolean launchEnabled, boolean alwaysDoable) {
            this.baseTarget = baseTarget;
            this.pointsPerEvent = pointsPerEvent;
            this.perMinuteCap = perMinuteCap;
            this.perHourCap = perHourCap;
            this.perPersonWeekCap = perPersonWeekCap;
            this.launchEnabled = launchEnabled;
            this.alwaysDoable = alwaysDoable;
        }
    }

    /** Immutable parsed state. */
    static final class State {
        final Def[] byOrdinal;
        final List<Def> enabled;
        final Generator generator;

        State(Def[] byOrdinal, List<Def> enabled, Generator generator) {
            this.byOrdinal = byOrdinal;
            this.enabled = enabled;
            this.generator = generator;
        }
    }

    private volatile State state = new State(new Def[MissionType.values().length], List.of(), Generator.DEFAULT);

    @Override public String name() { return "mission_pool"; }

    @Override
    public Runnable prepare(Path configDir) throws Exception {
        Path f = configDir.resolve(FILE);
        FileModel model;
        try (Reader r = Files.newBufferedReader(f, StandardCharsets.UTF_8)) {
            model = ConfigManager.GSON.fromJson(r, FileModel.class);
        } catch (IOException e) {
            throw new IOException(FILE + " no se pudo leer: " + e.getMessage(), e);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(FILE + " no es JSON valido: " + e.getMessage(), e);
        }
        State next = build(model);
        return () -> { this.state = next; publishTexts(next); };
    }

    private static void publishTexts(State st) {
        String[] labels = new String[MissionType.values().length], descs = new String[MissionType.values().length];
        for (Def d : st.byOrdinal) {
            if (d == null) continue;
            labels[d.type().ordinal()] = d.label();
            descs[d.type().ordinal()] = d.description();
        }
        MissionTexts.publish(labels, descs);
    }

    /** Makes this pool's labels and descriptions the ones static readers use (the reload swap does it; tests call it). */
    public JsonMissionPool publish() { publishTexts(state); return this; }

    @Override public Generator generator() { return state.generator; }

    /** Pure validation + conversion. Throws IllegalArgumentException with a Spanish message. */
    static State build(FileModel model) {
        if (model == null || model.missions == null || model.missions.isEmpty()) throw new IllegalArgumentException("mission_pool.json vacio");
        Def[] arr = new Def[MissionType.values().length];
        List<Def> enabled = new ArrayList<>();
        for (Map.Entry<String, Entry> e : model.missions.entrySet()) {
            MissionType t;
            try {
                t = MissionType.valueOf(e.getKey().trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("tipo de mision desconocido: " + e.getKey());
            }
            Entry v = e.getValue();
            if (v == null) throw new IllegalArgumentException("entrada vacia: " + e.getKey());
            if (v.baseTarget < 0 || v.pointsPerEvent < 0 || v.perMinuteCap < 0 || v.perHourCap < 0 || v.perPersonWeekCap < 0) {
                throw new IllegalArgumentException(e.getKey() + ": valores negativos");
            }
            if (v.launchEnabled && v.baseTarget <= 0) throw new IllegalArgumentException(e.getKey() + ": baseTarget debe ser > 0");
            if (v.launchEnabled && t != MissionType.GRAN_META && v.pointsPerEvent <= 0) throw new IllegalArgumentException(e.getKey() + ": pointsPerEvent debe ser > 0");
            Def d = new Def(t, v.baseTarget, v.pointsPerEvent, v.perMinuteCap, v.perHourCap, v.perPersonWeekCap, v.launchEnabled, v.alwaysDoable,
                    text(e.getKey(), "label", v.label, 40), text(e.getKey(), "description", v.description, 160), v.speciality,
                    range(e.getKey(), "shinyWeight", v.shinyWeight, 20, 1, 1000), range(e.getKey(), "legendaryWeight", v.legendaryWeight, 10, 1, 1000),
                    range(e.getKey(), "challengePtc", v.challengePtc, 25, 0, 100_000), range(e.getKey(), "defensePtc", v.defensePtc, 10, 0, 100_000),
                    range(e.getKey(), "pairPerDay", v.pairPerDay, 2, 0, 100), range(e.getKey(), "pairPerWeek", v.pairPerWeek, 3, 0, 700));
            if (d.pairPerWeek() > 0 && d.pairPerDay() > d.pairPerWeek()) {
                throw new IllegalArgumentException(e.getKey() + ": pairPerDay (" + d.pairPerDay() + ") no puede superar pairPerWeek (" + d.pairPerWeek() + ")");
            }
            arr[t.ordinal()] = d;
        }
        Def gm = arr[MissionType.GRAN_META.ordinal()];
        if (gm == null || !gm.launchEnabled()) throw new IllegalArgumentException("GRAN_META debe existir y estar activa");
        for (MissionType t : MissionType.values()) {
            Def d = arr[t.ordinal()];
            if (d != null && d.launchEnabled()) enabled.add(d);
        }
        return new State(arr, List.copyOf(enabled), generator(model.generator));
    }

    private static Generator generator(GeneratorEntry g) {
        Generator d = Generator.DEFAULT;
        if (g == null) return d;
        int sp = range("generator", "specialities", g.specialities, d.specialities(), 1, 5);
        int bonus = range("generator", "bonusMissions", g.bonusMissions, d.bonusMissions(), 0, 3);
        int win = range("generator", "activeWindowDays", g.activeWindowDays, d.activeWindowDays(), 1, 90);
        int min = range("generator", "minActive", g.minActive, d.minActive(), 1, 1000);
        int max = range("generator", "maxActive", g.maxActive, d.maxActive(), 1, 1000);
        if (min > max) throw new IllegalArgumentException("generator: minActive (" + min + ") no puede superar maxActive (" + max + ")");
        double div = g.scaleDivisor == null ? d.scaleDivisor() : g.scaleDivisor;
        double exp = g.scaleExponent == null ? d.scaleExponent() : g.scaleExponent;
        if (!(div >= 1 && div <= 1000)) throw new IllegalArgumentException("generator.scaleDivisor fuera de 1..1000");
        if (!(exp >= 0 && exp <= 2)) throw new IllegalArgumentException("generator.scaleExponent fuera de 0..2");
        return new Generator(sp, bonus, win, min, max, div, exp);
    }

    private static int range(String who, String field, Integer v, int def, int lo, int hi) {
        if (v == null) return def;
        if (v < lo || v > hi) throw new IllegalArgumentException(who + ": " + field + " fuera de " + lo + ".." + hi);
        return v;
    }

    private static String text(String who, String field, String v, int max) {
        if (v == null) return "";
        String t = v.trim();
        if (t.length() > max || t.indexOf((char) 0xA7) >= 0 || t.chars().anyMatch(Character::isISOControl)) {
            throw new IllegalArgumentException(who + ": " + field + " maximo " + max + " caracteres, sin signo de seccion ni control");
        }
        return t;
    }

    /** Builds a pool from an in-memory model (tests, tools). Throws IllegalArgumentException when invalid. */
    public static JsonMissionPool of(FileModel model) {
        JsonMissionPool p = new JsonMissionPool();
        p.state = build(model);
        return p;
    }

    /** Hot path: null when absent. */
    Def raw(MissionType t) { return state.byOrdinal[t.ordinal()]; }

    @Override public Optional<Def> def(MissionType t) { return Optional.ofNullable(raw(t)); }

    @Override public List<Def> enabled() { return state.enabled; }

    /** Default file written on first boot. Numbers are calibration starting points (design 6.3), editable and hot reloadable. */
    public static FileModel defaults() {
        FileModel m = new FileModel();
        //                                                     base  ppe /min /h  /week launch  doable
        put(m, MissionType.GRAN_META,       new Entry(3000,  0,  0,  0,    0, true,  false));
        put(m, MissionType.CAPTURADORES,    new Entry(1000,  2, 12, 240, 800, true,  true));
        m.missions.get("CAPTURADORES").shinyWeight = 20;
        m.missions.get("CAPTURADORES").legendaryWeight = 10;
        put(m, MissionType.ENTRENADORES,    new Entry( 600,  3,  0,  60, 600, true,  true));
        put(m, MissionType.SALVAJES,        new Entry( 300,  1,  0, 120, 150, true,  false));
        put(m, MissionType.CRIADORES,       new Entry( 300,  6,  4,  30, 400, true,  false));
        put(m, MissionType.EVOLUCIONADORES, new Entry( 250,  4,  0,  20, 300, true,  false));
        put(m, MissionType.EXPLORADORES,    new Entry( 250,  5,  0,  20, 200, true,  false));
        put(m, MissionType.DUELISTAS,       new Entry( 200,  5,  0,   0,  25, true,  false));
        m.missions.get("DUELISTAS").pairPerDay = 2;
        m.missions.get("DUELISTAS").pairPerWeek = 3;
        put(m, MissionType.LIDERES,         new Entry( 250, 25,  0,   0, 100, true,  false));
        m.missions.get("LIDERES").challengePtc = 25;
        m.missions.get("LIDERES").defensePtc = 10;
        GeneratorEntry g = new GeneratorEntry();
        g.specialities = 3; g.bonusMissions = 1; g.activeWindowDays = 14; g.minActive = 5; g.maxActive = 20; g.scaleDivisor = 10.0; g.scaleExponent = 0.8;
        m.generator = g;
        put(m, MissionType.MAZMORRAS,       new Entry( 400, 20,  0,   0, 400, true,  false));
        put(m, MissionType.INCURSIONES,     new Entry( 450, 15,  0,   0, 300, false, false));
        put(m, MissionType.RECOLECTORES,    new Entry( 300,  1,  0, 120, 100, false, false));
        return m;
    }

    private static void put(FileModel m, MissionType t, Entry e) { m.missions.put(t.name(), e); }
}
