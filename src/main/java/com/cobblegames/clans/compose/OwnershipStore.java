package com.cobblegames.clans.compose;

import java.util.Map;
import java.util.UUID;

/** Node-local persistence of {@link NicknameComposerService.Owned}: blocking IO, only ever called from the composer thread. */
public interface OwnershipStore {
    Map<UUID, NicknameComposerService.Owned> load() throws Exception;

    /** Sets an unreadable record file aside (so a later save cannot overwrite it); returns where, or null. */
    default String quarantine() throws Exception { return null; }

    void save(Map<UUID, NicknameComposerService.Owned> owned) throws Exception;
}
