package com.cobblegames.clans.tag;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/** Pure colour helpers shared by the renderer, the policy and the contrast check. No IO, no state. */
public final class TagColors {
    private TagColors() {}

    /** One to three comma separated #RRGGBB values (custom solid, 2-stop gradient, 3-stop gradient). */
    public static final Pattern CUSTOM = Pattern.compile("^#[0-9A-Fa-f]{6}(,#[0-9A-Fa-f]{6}){0,2}$");
    public static final Pattern HEX = Pattern.compile("^#[0-9A-Fa-f]{6}$");

    /** The 16 vanilla team colours: name to {legacy code char, rgb}. Used for the optional clan name colour (design 5.5). */
    public static final Map<String, int[]> NAME_COLORS = new LinkedHashMap<>();
    static {
        String[] names = {"black", "dark_blue", "dark_green", "dark_aqua", "dark_red", "dark_purple", "gold", "gray",
                "dark_gray", "blue", "green", "aqua", "red", "light_purple", "yellow", "white"};
        String codes = "0123456789abcdef";
        int[] rgb = {0x000000, 0x0000AA, 0x00AA00, 0x00AAAA, 0xAA0000, 0xAA00AA, 0xFFAA00, 0xAAAAAA,
                0x555555, 0x5555FF, 0x55FF55, 0x55FFFF, 0xFF5555, 0xFF55FF, 0xFFFF55, 0xFFFFFF};
        for (int i = 0; i < names.length; i++) NAME_COLORS.put(names[i], new int[]{codes.charAt(i), rgb[i]});
    }

    public static int parseHex(String s) {
        return Integer.parseInt(s.trim().substring(1), 16) & 0xFFFFFF;
    }

    /** Lowercase #rrggbb. */
    public static String hex(int rgb) {
        return String.format(Locale.ROOT, "#%06x", rgb & 0xFFFFFF);
    }

    /** Six uppercase hex digits without '#': the TAB legacy form is ampersand + '#' + these. */
    public static String hex6(int rgb) {
        return String.format(Locale.ROOT, "%06X", rgb & 0xFFFFFF);
    }

    /** "#aaaaaa,#bbbbbb" to stops. Throws IllegalArgumentException on malformed input. */
    public static int[] parseStops(String csv) {
        if (csv == null || !CUSTOM.matcher(csv.trim()).matches()) throw new IllegalArgumentException("color invalido: " + csv);
        String[] parts = csv.trim().split(",");
        int[] out = new int[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = parseHex(parts[i]);
        return out;
    }

    public static String join(int[] stops) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < stops.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(hex(stops[i]));
        }
        return sb.toString();
    }

    public static int lerp(int a, int b, double t) {
        int r = (int) Math.round(((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * t);
        int g = (int) Math.round(((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * t);
        int bl = (int) Math.round((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * t);
        return (clamp(r) << 16) | (clamp(g) << 8) | clamp(bl);
    }

    private static int clamp(int v) { return Math.max(0, Math.min(255, v)); }

    /** Piecewise linear sample over the stops, t in 0..1. */
    public static int sample(int[] stops, double t) {
        if (stops.length == 0) return 0xFFFFFF;
        if (stops.length == 1) return stops[0] & 0xFFFFFF;
        double tt = Math.max(0.0, Math.min(1.0, t)) * (stops.length - 1);
        int i = (int) Math.floor(tt);
        if (i >= stops.length - 1) return stops[stops.length - 1] & 0xFFFFFF;
        return lerp(stops[i], stops[i + 1], tt - i);
    }

    public static int lighten(int rgb, double amount) { return lerp(rgb, 0xFFFFFF, amount); }

    /** Seven hue points; expanded per character by {@link #sample}. */
    public static int[] rainbowStops() {
        return new int[]{0xFF5555, 0xFFAA00, 0xFFFF55, 0x55FF55, 0x55FFFF, 0x5555FF, 0xFF55FF};
    }

    /** Euclidean RGB distance. */
    public static double distance(int a, int b) {
        int dr = ((a >> 16) & 0xFF) - ((b >> 16) & 0xFF);
        int dg = ((a >> 8) & 0xFF) - ((b >> 8) & 0xFF);
        int db = (a & 0xFF) - (b & 0xFF);
        return Math.sqrt((double) dr * dr + (double) dg * dg + (double) db * db);
    }

    /** Index of the candidate closest to target; -1 when empty. */
    public static int nearestIndex(int target, List<Integer> candidates) {
        int best = -1;
        double bestD = Double.MAX_VALUE;
        for (int i = 0; i < candidates.size(); i++) {
            double d = distance(target, candidates.get(i));
            if (d < bestD) { bestD = d; best = i; }
        }
        return best;
    }

    public static List<Integer> asList(int[] a) {
        List<Integer> l = new ArrayList<>(a.length);
        for (int v : a) l.add(v);
        return l;
    }
}
