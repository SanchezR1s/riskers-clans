package com.cobblegames.clans.menus;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.config.ConfigManager;
import com.cobblegames.clans.config.LayeredJson;
import com.cobblegames.clans.config.ReloadParticipant;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * The text of the clan menus as data (participant {@code menus_text}). The jar ships {@code menus/menus_text.defaults.json}; the owner edits
 * {@code config/RiskersClans/lang/menus_text_es.json}, which holds ONLY his edits and overlays the jar key by key (same rules as messages_es.json:
 * a newer jar still improves every key he never touched). {@code lang/menus_text_es.defaults.json} is rewritten from the jar on every reload.
 * A bad file is rejected with the reasons and the previous texts stay. The swap is one volatile reference; the conf rendering happens afterwards
 * (see {@link MenuConfRenderer}).
 */
public final class MenusText {
    private MenusText() {}

    public static final String FILE = "lang/menus_text_es.json";
    public static final String DEFAULTS_FILE = "lang/menus_text_es.defaults.json";
    static final int MAX_LEN = 600;

    /** Immutable merged texts (jar defaults + owner edits). */
    public record Loaded(Map<String, String> texts, int custom) {}

    private static volatile Loaded current = new Loaded(MenuTemplates.defaults(), 0);

    public static Loaded current() { return current; }
    /** Swap (DB thread) and test hook. */
    public static void set(Loaded l) { current = l == null ? new Loaded(MenuTemplates.defaults(), 0) : l; }

    /** Tags that would put an action, a lookup or a font switch into an item tooltip. */
    static final Pattern FORBIDDEN_TAG = Pattern.compile(
            "(?i)<\\s*/?\\s*(click|hover|insert|insertion|key|keybind|lang|lang_or|tr|tr_or|translate|translate_or|translatable|nbt|data|score|selector|sel|font)\\s*[:>/]");

    public static JsonObject overlayTemplate() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "Solo pon aqui los textos que quieras cambiar (copia la clave y el texto de menus_text_es.defaults.json). Lo que falta usa el texto del jar, que mejora con cada version. "
                + "MiniMessage: solo colores y formato (<red>, <bold>...), no se admiten click/hover/font. Las claves 'chat.' son texto plano del chat. "
                + "{{s:createCost}} pone un numero de clan_settings en vivo ({{s:createCost|miles}} = 50.000; {{s:levelCosts.0}} = primer valor de una lista). Despues: /clanadmin recargar.");
        return o;
    }

    public static JsonObject referenceFile() {
        JsonObject o = new JsonObject();
        o.addProperty("_version", 1);
        o.addProperty("_help", "REFERENCIA generada del jar (se reescribe en cada recarga, no la edites). Copia a menus_text_es.json solo las claves que quieras cambiar.");
        MenuTemplates.defaults().forEach(o::addProperty);
        return o;
    }

    /** Validates an owner overlay against the jar defaults. Returns the merged texts; throws IllegalStateException with every reason (max 6 shown). */
    public static Loaded validate(JsonObject disk) {
        Map<String, String> base = MenuTemplates.defaults();
        Map<String, String> merged = new LinkedHashMap<>(base);
        List<String> errors = new ArrayList<>();
        int custom = 0;
        for (Map.Entry<String, JsonElement> e : disk.entrySet()) {
            String k = e.getKey();
            if (LayeredJson.isMeta(k)) continue;
            if (!e.getValue().isJsonPrimitive() || !e.getValue().getAsJsonPrimitive().isString()) { errors.add(k + ": debe ser texto"); continue; }
            if (!base.containsKey(k)) continue; // unknown key: reported as AVISO by the participant, never applied
            String v = e.getValue().getAsString();
            String problem = checkValue(k, v);
            if (problem != null) { errors.add(k + ": " + problem); continue; }
            merged.put(k, v);
            if (!v.equals(base.get(k))) custom++;
        }
        if (!errors.isEmpty()) {
            throw new IllegalStateException(String.join("; ", errors.subList(0, Math.min(6, errors.size())))
                    + (errors.size() > 6 ? " (+" + (errors.size() - 6) + " mas)" : ""));
        }
        return new Loaded(Collections.unmodifiableMap(merged), custom);
    }

    /** Null when the text is acceptable, else the Spanish reason. */
    static String checkValue(String key, String v) {
        if (v.length() > MAX_LEN) return "demasiado largo (" + MAX_LEN + " max)";
        for (int i = 0; i < v.length(); i++) {
            char c = v.charAt(i);
            if (c == '§') return "contiene el signo de seccion";
            if (c < 0x20) return "contiene un caracter de control";
            if (c >= 0xE000 && c <= 0xF8FF) return "contiene un glifo privado (arte del pack): no se admite en el texto";
        }
        if (v.contains("{{t:")) return "no puede contener {{t:..}}";
        java.util.regex.Matcher m = MenuRenderer.TOKEN.matcher(v);
        while (m.find()) {
            String p = MenuRenderer.checkSettingSpec(m.group(2));
            if (p != null) return p;
        }
        String rest = MenuRenderer.TOKEN.matcher(v).replaceAll("");
        if (rest.contains("{{") || rest.contains("}}")) return "llaves {{ }} desbalanceadas";
        if (!key.startsWith("chat.") && FORBIDDEN_TAG.matcher(v).find()) return "etiqueta no permitida (click, hover, insert, key, lang, nbt, score, selector, font)";
        return null;
    }

    /** Participant. prepare() runs on the DB thread. */
    public static final class File implements ReloadParticipant {
        private final Supplier<ClanSettings> settings;
        public File(Supplier<ClanSettings> settings) { this.settings = settings; }

        @Override public String name() { return "menus_text"; }

        @Override
        public Runnable prepare(Path configDir) throws Exception {
            Path f = configDir.resolve(FILE);
            Files.createDirectories(f.getParent());
            if (!Files.exists(f)) ConfigManager.writeAtomic(f, ConfigManager.GSON.toJson(overlayTemplate()));
            String ref = ConfigManager.GSON.toJson(referenceFile());
            Path refFile = configDir.resolve(DEFAULTS_FILE);
            try {
                if (!Files.exists(refFile) || !ref.equals(Files.readString(refFile, StandardCharsets.UTF_8))) ConfigManager.writeAtomic(refFile, ref);
            } catch (java.io.IOException io) {
                ConfigManager.note("AVISO menus_text: no se pudo escribir " + DEFAULTS_FILE + " (" + io.getMessage() + ")");
            }
            JsonObject disk = LayeredJson.readFile(f);
            Loaded next = validate(disk);
            // dry run: every template must render with these texts, or the reload is rejected (the old texts stay)
            ClanSettings s = settings == null ? ClanSettings.defaults() : settings.get();
            for (Map.Entry<String, String> t : MenuTemplates.templates().entrySet()) {
                try { MenuRenderer.render(t.getValue(), next.texts(), s); }
                catch (MenuRenderer.RenderException e) { throw new IllegalStateException(t.getKey() + ": " + e.getMessage()); }
                try { MenuRenderer.render(t.getValue(), next.texts(), s, true); }
                catch (MenuRenderer.RenderException e) { throw new IllegalStateException(t.getKey() + " (variante .live): " + e.getMessage()); }
            }
            var unknown = new TreeSet<String>();
            for (String k : disk.keySet()) if (!LayeredJson.isMeta(k) && !MenuTemplates.defaults().containsKey(k)) unknown.add(k);
            ConfigManager.note("OK menus_text: " + next.texts().size() + " claves, " + next.custom() + " personalizadas, " + MenuTemplates.templates().size() + " menus");
            if (!unknown.isEmpty()) {
                ConfigManager.note("AVISO menus_text: claves que el jar no usa (error de escritura?): "
                        + String.join(", ", new ArrayList<>(unknown).subList(0, Math.min(8, unknown.size()))));
            }
            return () -> set(next);
        }
    }
}
