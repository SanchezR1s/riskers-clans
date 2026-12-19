package com.cobblegames.clans.config;

import java.nio.file.Path;

/**
 * A module that owns a hot-reloadable file (badwords.json, tag_catalog.json, mission_pool.json, messages_es.json).
 * Two-phase so a bad file never half-applies: prepare() parses and validates into NEW immutable state and returns the swap;
 * ConfigManager calls every swap only if every prepare() succeeded. prepare() runs on the DB thread (disk IO off the server thread).
 */
public interface ReloadParticipant {
    String name();
    Runnable prepare(Path configDir) throws Exception;
}
