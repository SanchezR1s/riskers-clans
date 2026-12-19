package com.cobblegames.clans.store;

import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;
import com.cobblegames.clans.model.*;
import com.cobblegames.clans.db.*;
import com.cobblegames.clans.config.*;
import com.cobblegames.clans.store.*;
import com.cobblegames.clans.sync.*;
import com.cobblegames.clans.node.*;
import com.cobblegames.clans.peer.*;
import com.cobblegames.clans.util.*;
import java.util.concurrent.atomic.*;
import com.cobblegames.clans.mission.*;
import com.cobblegames.clans.tag.*;
import com.cobblegames.clans.membership.*;
import com.cobblegames.clans.tax.*;
import com.cobblegames.clans.bank.*;
import com.cobblegames.clans.week.*;
import com.cobblegames.clans.prize.*;
import com.cobblegames.clans.display.*;
import com.cobblegames.clans.command.*;
import com.cobblegames.clans.admin.*;

public interface SettingsDao {
    List<SettingRow> all(Tx tx) throws java.sql.SQLException;
    List<SettingRow> changedSince(Tx tx, long version) throws java.sql.SQLException;
    /** Writes the value, bumps version, appends a clan_events SETTINGS row (clan_id 0). */
    void set(Tx tx, String key, String value) throws java.sql.SQLException;

    /**
     * F4: inserts every default whose key has no row yet; existing rows are never touched. Returns the keys it inserted.
     * Each insert goes through {@link #set} so the version counter and the SETTINGS event stay consistent.
     */
    default java.util.List<String> seedMissing(Tx tx, java.util.Map<String, String> defaults) throws java.sql.SQLException {
        java.util.Set<String> have = new java.util.HashSet<>();
        for (SettingRow r : all(tx)) have.add(r.key());
        java.util.List<String> added = new java.util.ArrayList<>();
        for (java.util.Map.Entry<String, String> e : defaults.entrySet()) {
            if (have.contains(e.getKey())) continue;
            set(tx, e.getKey(), e.getValue());
            added.add(e.getKey());
        }
        return added;
    }
}
