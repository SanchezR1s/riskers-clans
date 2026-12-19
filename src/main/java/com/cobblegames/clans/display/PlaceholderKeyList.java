package com.cobblegames.clans.display;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** The placeholder ids to register: the first token of every String constant in {@link PlaceholderKeys} (family keys are written "member_name N"). */
final class PlaceholderKeyList {
    private PlaceholderKeyList() {}

    static List<String> all() {
        Set<String> out = new LinkedHashSet<>();
        for (Field f : PlaceholderKeys.class.getFields()) {
            if (!Modifier.isStatic(f.getModifiers()) || f.getType() != String.class || f.getName().equals("NAMESPACE")) continue;
            try {
                String v = (String) f.get(null);
                if (v != null && !v.isBlank()) out.add(v.trim().split("\s+")[0]);
            } catch (IllegalAccessException ignored) {
                // public static fields only
            }
        }
        return new ArrayList<>(out);
    }
}
