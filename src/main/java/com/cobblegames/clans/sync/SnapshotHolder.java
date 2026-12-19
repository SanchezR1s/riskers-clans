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

/** The one volatile reference. get() is safe from ANY thread including pb4 placeholder callbacks. */
public final class SnapshotHolder {
    private final AtomicReference<ClanSnapshot> ref = new AtomicReference<>(ClanSnapshot.EMPTY);
    public ClanSnapshot get() { return ref.get(); }
    private final java.util.List<Runnable> listeners = new java.util.concurrent.CopyOnWriteArrayList<>();
    public void publish(ClanSnapshot s) {
        ref.set(Objects.requireNonNull(s));
        for (Runnable l : listeners) {
            try { l.run(); } catch (RuntimeException e) { /* a listener never breaks the publisher */ }
        }
    }
    /** Called on the publishing (DB) thread after every publish; listeners must only queue work. */
    public void addListener(Runnable l) { listeners.add(Objects.requireNonNull(l)); }
}
