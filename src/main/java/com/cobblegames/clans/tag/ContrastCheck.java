package com.cobblegames.clans.tag;

/**
 * Colour policy (design 5.1): relative luminance must sit in a band that stays readable on dark chat/tab backgrounds and on bright
 * snow behind translucent chat, and the colour must keep a minimum RGB distance to the frozen grey 888888 so a clan can never imitate
 * the frozen look. Pure and static. Catalogue colours are curated by staff and are not run through this; custom hex/gradient stops are.
 */
public final class ContrastCheck {
    private ContrastCheck() {}
    public static final int FROZEN_GREY = 0x888888;
    /** WCAG relative luminance bounds: 0.10 is about 2.9:1 against near black, 0.90 is about 1.1:1 against white. */
    public static final double MIN_LUMINANCE = 0.10;
    public static final double MAX_LUMINANCE = 0.90;
    /** Euclidean RGB distance to the frozen grey below which a colour is rejected. */
    public static final double MIN_GREY_DISTANCE = 48.0;

    public static double luminance(int rgb) {
        return 0.2126 * lin((rgb >> 16) & 0xFF) + 0.7152 * lin((rgb >> 8) & 0xFF) + 0.0722 * lin(rgb & 0xFF);
    }

    private static double lin(int c8) {
        double c = c8 / 255.0;
        return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    public static boolean acceptable(int rgb) {
        return reasonKey(rgb).isEmpty();
    }

    public static boolean acceptableAll(int... stops) {
        for (int s : stops) if (!acceptable(s)) return false;
        return true;
    }

    /** Empty when acceptable, otherwise the machine detail ("contrast_dark:#112233") that indexes error.invalid_tag.* in messages_es.json. */
    public static String reasonKey(int rgb) { return reasonKey(rgb, TagLook.live()); }

    /** Same with the thresholds and frozen grey of a catalogue look (C4 render.contrast / render.frozenColor). */
    public static String reasonKey(int rgb, TagLook look) {
        int c = rgb & 0xFFFFFF;
        double l = luminance(c);
        if (l < look.minLuminance()) return "contrast_dark:" + TagColors.hex(c);
        if (l > look.maxLuminance()) return "contrast_light:" + TagColors.hex(c);
        if (TagColors.distance(c, look.frozenRgb()) < look.minGreyDistance()) return "contrast_frozen:" + TagColors.hex(c);
        return "";
    }

    /** Empty when acceptable, otherwise the Spanish explanation for the player (rendered from the catalogue). */
    public static String reasonEs(int rgb) {
        String k = reasonKey(rgb);
        if (k.isEmpty()) return "";
        int i = k.indexOf(':');
        return com.cobblegames.clans.membership.MembershipMessages.line("error.invalid_tag." + k.substring(0, i), "valor", k.substring(i + 1));
    }
}
