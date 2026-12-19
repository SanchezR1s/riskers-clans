package com.cobblegames.clans.peer;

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

/** Cobblemon 1.8.x event hooks, isolated in a class that is only loaded when the mod is present and the node counts missions. */
public interface CobblemonPort {
    boolean available();
    /** Registers the listeners. Each listener resolves the player, does O(1) work and calls sink.record(...) on the server thread. */
    void registerMissionHooks(com.cobblegames.clans.mission.MissionEventSink sink);
    static CobblemonPort unavailable() {
        return new CobblemonPort() {
            @Override public boolean available() { return false; }
            @Override public void registerMissionHooks(com.cobblegames.clans.mission.MissionEventSink s) { }
        };
    }
}
