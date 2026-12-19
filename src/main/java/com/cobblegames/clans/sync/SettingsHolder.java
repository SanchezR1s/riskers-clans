package com.cobblegames.clans.sync;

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

/** Lock-free holder of the current ClanSettings. Written by the sync poller (DB thread), read anywhere. */
public final class SettingsHolder {
    private final AtomicReference<ClanSettings> ref = new AtomicReference<>(ClanSettings.defaults());
    private final java.util.List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    public ClanSettings get() { return ref.get(); }
    /** Runs after every publish, on the publishing (DB) thread: keep it to queueing work. Each listener is isolated. */
    public void onPublish(Runnable r) { listeners.add(r); }
    public void publish(ClanSettings s) {
        ref.set(s);
        com.cobblegames.clans.membership.MembershipRules.apply(s); // live membership rules (C3): volatile swap, no IO
        com.cobblegames.clans.config.LiveRules.apply(s); // C3 rest + C11 live rules: volatile swap, no IO
        for (Runnable r : listeners) { try { r.run(); } catch (RuntimeException ignored) { /* a listener never breaks the poller */ } }
    }
}
