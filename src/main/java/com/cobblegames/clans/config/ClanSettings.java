package com.cobblegames.clans.config;

import com.cobblegames.clans.model.SettingKeys;

import java.util.HashMap;
import java.util.Map;

/**
 * Immutable typed view over clan_settings (design 3.3: the single source of economy numbers). Rebuilt by the sync poller whenever a
 * SETTINGS event arrives and published through SettingsHolder. Missing keys fall back to SettingKeys.defaults().
 */
public final class ClanSettings {
    private final Map<String, String> raw;

    public ClanSettings(Map<String, String> fromDb) {
        Map<String, String> m = new HashMap<>(SettingKeys.defaults());
        m.putAll(fromDb);
        this.raw = Map.copyOf(m);
    }

    public static ClanSettings defaults() { return new ClanSettings(Map.of()); }

    public String str(String key) { return raw.getOrDefault(key, ""); }
    public long num(String key) { try { return Long.parseLong(str(key).trim()); } catch (NumberFormatException e) { return 0L; } }
    public boolean bool(String key) { return Boolean.parseBoolean(str(key).trim()); }

    public long[] csv(String key) {
        String s = str(key).trim();
        if (s.isEmpty()) return new long[0];
        String[] parts = s.split(",");
        long[] out = new long[parts.length];
        for (int i = 0; i < parts.length; i++) {
            try { out[i] = Long.parseLong(parts[i].trim()); } catch (NumberFormatException e) { out[i] = 0L; }
        }
        return out;
    }

    private static long at(long[] a, int i) { return a.length == 0 ? 0 : a[Math.max(0, Math.min(i, a.length - 1))]; }

    public long taxPerMember() { return num(SettingKeys.TAX_PER_MEMBER); }
    public long taxBase(int level) { return at(csv(SettingKeys.TAX_BASE), level - 1); }
    public long createCost() { return num(SettingKeys.CREATE_COST); }
    public int slots(int level) { return (int) at(csv(SettingKeys.LEVEL_SLOTS), level - 1); }
    /** Cost to reach {@code level} (2..5). */
    public long levelCost(int level) { return at(csv(SettingKeys.LEVEL_COSTS), level - 2); }
    /** Cumulative XP required for {@code level} (2..5). */
    public long levelXp(int level) { return at(csv(SettingKeys.LEVEL_XP), level - 2); }
    public int minDepositSharePct() { return (int) num(SettingKeys.MIN_DEP_SHARE_PCT); }
    public boolean frozenAll() { return bool(SettingKeys.FROZEN_ALL); }
    public boolean autoDisband() { return bool(SettingKeys.AUTO_DISBAND); }
    public Map<String, String> raw() { return raw; }
}
