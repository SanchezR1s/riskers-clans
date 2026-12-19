package com.cobblegames.clans.config;

/**
 * One clan_settings key: type, range, default and a Spanish description. Pure data; the registry is {@link SettingSpecs}.
 * {@code csvLen} is the exact number of csv entries (-1 = any).
 */
public record SettingSpec(String key, Type type, long min, long max, int csvLen, String def, String desc) {
    public enum Type { LONG, BOOL, CSV, JSON, STRING }

    public static SettingSpec num(String key, long min, long max, String def, String desc) {
        return new SettingSpec(key, Type.LONG, min, max, -1, def, desc);
    }
    public static SettingSpec bool(String key, String def, String desc) {
        return new SettingSpec(key, Type.BOOL, 0, 1, -1, def, desc);
    }
    public static SettingSpec csv(String key, int len, long min, long max, String def, String desc) {
        return new SettingSpec(key, Type.CSV, min, max, len, def, desc);
    }
    public static SettingSpec json(String key, String def, String desc) {
        return new SettingSpec(key, Type.JSON, 0, 0, -1, def, desc);
    }
    public static SettingSpec str(String key, String def, String desc) {
        return new SettingSpec(key, Type.STRING, 0, 0, -1, def, desc);
    }

    /** Spanish error for an invalid value, or null when valid. */
    public String check(String raw) {
        String v = raw == null ? "" : raw.trim();
        switch (type) {
            case LONG -> {
                long n;
                try { n = Long.parseLong(v); } catch (NumberFormatException e) { return key + " debe ser un numero entero"; }
                if (n < min || n > max) return key + " debe estar entre " + min + " y " + max;
            }
            case BOOL -> {
                if (!v.equalsIgnoreCase("true") && !v.equalsIgnoreCase("false")) return key + " debe ser true o false";
            }
            case CSV -> {
                if (v.isEmpty()) return key + " no puede estar vacio";
                String[] parts = v.split(",", -1);
                if (csvLen > 0 && parts.length != csvLen) return key + " necesita exactamente " + csvLen + " valores separados por coma";
                for (String p : parts) {
                    long n;
                    try { n = Long.parseLong(p.trim()); } catch (NumberFormatException e) { return key + ": \"" + p.trim() + "\" no es un numero"; }
                    if (n < min || n > max) return key + ": cada valor debe estar entre " + min + " y " + max;
                }
            }
            case JSON -> {
                try {
                    if (!com.google.gson.JsonParser.parseString(v).isJsonObject()) return key + " debe ser un objeto JSON";
                } catch (RuntimeException e) { return key + " no es JSON valido"; }
            }
            case STRING -> { if (v.length() > 255) return key + " es demasiado largo (255 max)"; }
        }
        return null;
    }

    public String rangeText() {
        return switch (type) {
            case LONG -> min + ".." + max;
            case BOOL -> "true|false";
            case CSV -> (csvLen > 0 ? csvLen + " valores " : "") + min + ".." + max + " c/u";
            case JSON -> "JSON";
            case STRING -> "texto";
        };
    }
}
