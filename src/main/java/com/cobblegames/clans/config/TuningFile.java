package com.cobblegames.clans.config;

import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** C10: reload participant for tuning.json (overlay on {@link Tuning#defaultsJson()}). prepare() runs on the DB thread. */
public final class TuningFile implements ReloadParticipant {
    public static final String FILE = "tuning.json";
    public static final String DEFAULTS_FILE = "tuning.defaults.json";

    @Override public String name() { return "tuning"; }

    /** Reads + validates; creates the overlay and the reference file when missing. Throws IllegalStateException (Spanish) when invalid. */
    public static Tuning read(Path dir, List<String> warnings) throws Exception {
        Files.createDirectories(dir);
        Path f = dir.resolve(FILE);
        if (!Files.exists(f)) ConfigManager.writeAtomic(f, ConfigManager.GSON.toJson(Tuning.overlayTemplate()));
        String ref = ConfigManager.GSON.toJson(Tuning.defaultsJson());
        Path refFile = dir.resolve(DEFAULTS_FILE);
        if (!Files.exists(refFile) || !ref.equals(Files.readString(refFile, StandardCharsets.UTF_8))) ConfigManager.writeAtomic(refFile, ref);
        JsonObject merged = LayeredJson.merge(Tuning.defaultsJson(), LayeredJson.readFile(f));
        try { return Tuning.parse(merged, warnings); }
        catch (IllegalArgumentException e) { throw new IllegalStateException(e.getMessage()); }
    }

    @Override
    public Runnable prepare(Path dir) throws Exception {
        List<String> unknown = new ArrayList<>();
        Tuning t = read(dir, unknown);
        if (!unknown.isEmpty()) ConfigManager.note("AVISO tuning: claves que este jar no conoce (error de escritura?): " + String.join(", ", unknown.subList(0, Math.min(8, unknown.size()))));
        ConfigManager.note("OK tuning: " + Tuning.keys().size() + " valores");
        return () -> Tuning.install(t);
    }
}
