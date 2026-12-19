package com.cobblegames.clans.menus;

import com.cobblegames.clans.config.ClanSettings;
import com.cobblegames.clans.model.SettingKeys;

import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Pure template renderer (no IO, no Minecraft classes). Tokens:
 * <ul>
 *   <li>{@code {{t:key}}} text value. Keys starting with {@code chat.} are plain text inside a tellraw JSON (escaped for tellraw, then for the conf);
 *       any other key is MiniMessage text inside a conf string (escaped for the conf).</li>
 *   <li>{@code {{s:key}}} / {@code {{s:key.N}}} / {@code {{s:key|miles}}}: a clan_settings number read live. Allowed INSIDE text values (the owner's too);
 *       expanded after the text is substituted, so the result is always digits.</li>
 * </ul>
 * Owner text can never add an action: it is only ever placed inside a string literal, quotes/backslashes/control characters are escaped, and a text
 * value cannot contain a {@code {{t:}}} token itself (no recursion). Escaping equals Python's {@code json.dumps(ensure_ascii=True)} so the default
 * output is byte-identical to the generator's conf.
 */
public final class MenuRenderer {
    private MenuRenderer() {}

    public static final Pattern TOKEN = Pattern.compile("\\{\\{([ts]):([^{}]+)\\}\\}");
    public static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.~\\-]{1,96}");
    private static final Pattern SETTING_SPEC = Pattern.compile("([A-Za-z_][A-Za-z0-9_]*)(?:\\.(\\d{1,2}))?(?:\\|(miles))?");

    public static final class RenderException extends Exception {
        public RenderException(String m) { super(m); }
    }

    /** Settings a token may read: numeric or csv-numeric defaults only. */
    public static boolean settingAllowed(String key) {
        String d = SettingKeys.defaults().get(key);
        return d != null && d.matches("-?\\d+(,-?\\d+)*");
    }

    /** Checks one {@code {{s:..}}} spec; returns a Spanish problem or null. */
    public static String checkSettingSpec(String spec) {
        Matcher m = SETTING_SPEC.matcher(spec);
        if (!m.matches()) return "{{s:" + spec + "}} no es valido (clave, clave.N o clave|miles)";
        if (!settingAllowed(m.group(1))) return "{{s:" + spec + "}}: '" + m.group(1) + "' no es un numero de clan_settings";
        return null;
    }

    public static String render(String template, Map<String, String> texts, ClanSettings settings) throws RenderException {
        return render(template, texts, settings, false);
    }

    /** {@code live}: a key K that has a K.live variant renders the variant (real-time XP wording, chosen at render time). */
    public static String render(String template, Map<String, String> texts, ClanSettings settings, boolean live) throws RenderException {
        Matcher m = TOKEN.matcher(template);
        StringBuilder out = new StringBuilder(template.length() + 256);
        while (m.find()) {
            String kind = m.group(1), key = m.group(2);
            String repl;
            if (kind.equals("s")) {
                repl = settingValue(key, settings);
            } else {
                String v = live ? texts.get(key + ".live") : null;
                if (v == null) v = texts.get(key);
                if (v == null) throw new RenderException("falta la clave de texto '" + key + "'");
                v = expandSettings(v, settings);
                repl = key.startsWith("chat.") ? confEsc(tellrawEsc(v)) : confEsc(v);
            }
            m.appendReplacement(out, Matcher.quoteReplacement(repl));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Replaces every {{s:..}} in a text value. */
    public static String expandSettings(String text, ClanSettings settings) {
        if (text.indexOf("{{s:") < 0) return text;
        Matcher m = TOKEN.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            String repl = m.group(1).equals("s") ? settingValue(m.group(2), settings) : m.group(0);
            m.appendReplacement(out, Matcher.quoteReplacement(repl));
        }
        m.appendTail(out);
        return out.toString();
    }

    /** Setting keys used by the {{s:..}} tokens of {@code text} (ignores invalid ones). */
    public static Set<String> settingKeys(String text) {
        Set<String> keys = new LinkedHashSet<>();
        Matcher m = TOKEN.matcher(text);
        while (m.find()) {
            if (!m.group(1).equals("s")) continue;
            Matcher sp = SETTING_SPEC.matcher(m.group(2));
            if (sp.matches()) keys.add(sp.group(1));
        }
        return keys;
    }

    static String settingValue(String spec, ClanSettings s) {
        Matcher m = SETTING_SPEC.matcher(spec);
        if (!m.matches() || !settingAllowed(m.group(1))) return "0";
        long n;
        if (m.group(2) != null) {
            long[] a = s.csv(m.group(1));
            n = a.length == 0 ? 0 : a[Math.min(Integer.parseInt(m.group(2)), a.length - 1)];
        } else {
            n = s.num(m.group(1));
        }
        if (m.group(3) == null) return Long.toString(n);
        String digits = Long.toString(Math.abs(n));
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (digits.length() - i) % 3 == 0) b.append('.');
            b.append(digits.charAt(i));
        }
        return (n < 0 ? "-" : "") + b;
    }

    /** Body of a JSON string with ASCII-only output (Python ensure_ascii=True): lower-case \\uXXXX for everything above 0x7E except DEL. */
    public static String confEsc(String s) {
        return esc(s, true);
    }

    /** Body of a JSON string keeping non-ASCII as is (Python ensure_ascii=False): the tellraw payload level. */
    public static String tellrawEsc(String s) {
        return esc(s, false);
    }

    private static String esc(String s, boolean ascii) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"' -> b.append("\\\"");
                case '\\' -> b.append("\\\\");
                case '\n' -> b.append("\\n");
                case '\r' -> b.append("\\r");
                case '\t' -> b.append("\\t");
                case '\b' -> b.append("\\b");
                case '\f' -> b.append("\\f");
                default -> {
                    if (c < 0x20 || (ascii && c > 0x7E)) b.append(String.format("\\u%04x", (int) c));
                    else b.append(c);
                }
            }
        }
        return b.toString();
    }
}
