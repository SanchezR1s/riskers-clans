package com.cobblegames.clans.config;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * F2: a JSON file layered over a bundled default. The bundled (jar) object is the base; the disk file overrides it key by key, so a newer jar
 * adds new keys without touching the owner's edits. Keys starting with '_' are metadata ({@code _version}, {@code _styles}, ...): they are kept in
 * the merged object but never counted as content ({@link #isMeta}). Disk IO: call only on the DB executor.
 */
public final class LayeredJson {
    private LayeredJson() {}

    public static boolean isMeta(String key) { return key.startsWith("_"); }

    /** Parses a JSON object; throws IOException (Spanish message) when it is not valid JSON or not an object. */
    public static JsonObject parseObject(Reader r, String what) throws IOException {
        try {
            JsonElement e = JsonParser.parseReader(r);
            if (e == null || !e.isJsonObject()) throw new IOException(what + ": la raiz debe ser un objeto JSON");
            return e.getAsJsonObject();
        } catch (JsonParseException ex) {
            throw new IOException(what + ": JSON invalido (" + ex.getMessage() + ")", ex);
        }
    }

    public static JsonObject readResource(Class<?> anchor, String resource) throws IOException {
        try (InputStream in = anchor.getResourceAsStream(resource)) {
            if (in == null) return new JsonObject();
            return parseObject(new InputStreamReader(in, StandardCharsets.UTF_8), resource);
        }
    }

    public static JsonObject readFile(Path file) throws IOException {
        try (Reader r = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            return parseObject(r, file.getFileName().toString());
        }
    }

    /**
     * Deep overlay: objects are merged key by key recursively (a partial nested object keeps the base's other keys); any other value
     * (string, number, array, null) in {@code overlay} wins as a whole. Returns a new object.
     */
    public static JsonObject merge(JsonObject base, JsonObject overlay) {
        JsonObject out = new JsonObject();
        for (Map.Entry<String, JsonElement> e : base.entrySet()) out.add(e.getKey(), e.getValue());
        for (Map.Entry<String, JsonElement> e : overlay.entrySet()) {
            JsonElement b = out.get(e.getKey());
            JsonElement o = e.getValue();
            if (b != null && b.isJsonObject() && o.isJsonObject() && !isMeta(e.getKey())) out.add(e.getKey(), merge(b.getAsJsonObject(), o.getAsJsonObject()));
            else out.add(e.getKey(), o);
        }
        return out;
    }

    /** Bundled base overlaid with the disk file when it exists (missing file = base only). */
    public static JsonObject load(JsonObject base, Path diskFile) throws IOException {
        if (!Files.exists(diskFile)) return base;
        return merge(base, readFile(diskFile));
    }

    /** Content keys (not '_') present in {@code bundled} but missing in {@code disk}, as dotted paths (nested objects are compared too). */
    public static List<String> missingOnDisk(JsonObject bundled, JsonObject disk) {
        List<String> out = new ArrayList<>();
        missing("", bundled, disk, out);
        return out;
    }

    private static void missing(String prefix, JsonObject bundled, JsonObject disk, List<String> out) {
        for (Map.Entry<String, JsonElement> e : bundled.entrySet()) {
            String k = e.getKey();
            if (isMeta(k)) continue;
            JsonElement d = disk.get(k);
            if (d == null) out.add(prefix + k);
            else if (e.getValue().isJsonObject() && d.isJsonObject()) missing(prefix + k + ".", e.getValue().getAsJsonObject(), d.getAsJsonObject(), out);
        }
    }

    /** Dotted paths present in {@code disk} but unknown to {@code schema} (typos). Objects are only descended when the schema object is not empty. */
    public static List<String> unknownKeys(JsonObject schema, JsonObject disk) {
        List<String> out = new ArrayList<>();
        unknown("", schema, disk, out);
        return out;
    }

    private static void unknown(String prefix, JsonObject schema, JsonObject disk, List<String> out) {
        for (Map.Entry<String, JsonElement> e : disk.entrySet()) {
            String k = e.getKey();
            if (isMeta(k)) continue;
            JsonElement s = schema.get(k);
            if (s == null) out.add(prefix + k);
            else if (s.isJsonObject() && e.getValue().isJsonObject() && s.getAsJsonObject().size() > 0) unknown(prefix + k + ".", s.getAsJsonObject(), e.getValue().getAsJsonObject(), out);
        }
    }
}
