package com.cobblegames.clans.bank;

import java.util.List;
import java.util.Set;

/**
 * Reserved words and bad words used when a clan is created. The tag module (which owns badwords.json) may register an implementation in
 * the ServiceRegistry under this type; without one, creation applies the sanitizer with empty lists (format rules still hold).
 */
public interface NamePolicy {
    Set<String> reserved();
    List<String> badwords();

    static NamePolicy none() {
        return new NamePolicy() {
            @Override public Set<String> reserved() { return Set.of(); }
            @Override public List<String> badwords() { return List.of(); }
        };
    }
}
