package com.cobblegames.clans.tag;

import com.cobblegames.clans.model.TagSpec;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;

/**
 * Per-player tag editor draft on THIS node (memory only, never persisted, never shared). Ceremony GUI actions are commands
 * ({@code /clan tag color gold}, {@code /clan tag emoji flame} ...) that update the draft here; the {@code tag_preview} placeholder
 * renders it and {@code /clan tag aplicar} sends it to {@link TagService#setTag}. Registered in the ServiceRegistry under this class.
 * O(1) map operations only, safe to call from the server thread and from placeholder callbacks.
 */
public final class TagDrafts {
    private final Map<UUID, TagSpec> drafts = new ConcurrentHashMap<>();

    public TagSpec get(UUID player) { return drafts.get(player); }

    /** Applies the edit to the existing draft, or to {@code base} when the player has none yet. */
    public TagSpec update(UUID player, TagSpec base, UnaryOperator<TagSpec> edit) {
        return drafts.compute(player, (k, cur) -> TagPolicy.normalize(edit.apply(cur == null ? TagPolicy.normalize(base) : cur)));
    }

    public void clear(UUID player) { drafts.remove(player); }
}
