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

/** Runs the Courier console command (post to the server thread, capture output, complete the future off-thread). ONE recipient per call. */
public interface CourierPort {
    boolean available();
    CompletableFuture<CourierResult> sendPreset(String preset, String lpNode);
    static CourierPort unavailable() {
        return new CourierPort() {
            @Override public boolean available() { return false; }
            @Override public CompletableFuture<CourierResult> sendPreset(String p, String n) {
                return CompletableFuture.completedFuture(new CourierResult(CourierResult.Status.FAILED, "courier unavailable"));
            }
        };
    }
}
