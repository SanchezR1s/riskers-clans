package com.cobblegames.clans.mission;

import com.cobblegames.clans.node.ModuleContext;
import com.cobblegames.clans.node.ServiceRegistry;
import com.cobblegames.clans.week.WeekCalendar;

import java.time.ZoneId;
import java.util.Optional;

/**
 * Get-or-create of the two services that BOTH the mission module and the week module need (the pool file and the calendar). The mission module runs
 * first on nodes that count missions; a FULL node with missions.enabled=false still runs the weekly close, so the week module calls the same
 * helpers and gets the same instances. Init time only (DB thread).
 */
public final class MissionServices {
    private MissionServices() {}

    public static JsonMissionPool pool(ModuleContext ctx, ServiceRegistry services) throws Exception {
        Optional<MissionPool> existing = services.find(MissionPool.class);
        if (existing.isPresent() && existing.get() instanceof JsonMissionPool j) return j;
        JsonMissionPool pool = new JsonMissionPool();
        ctx.config().writeDefaultIfMissing(JsonMissionPool.FILE, JsonMissionPool.defaults());
        pool.prepare(ctx.config().dir()).run();
        ctx.config().register(pool);
        services.put(MissionPool.class, pool);
        return pool;
    }

    public static WeekCalendar calendar(ModuleContext ctx, ServiceRegistry services) {
        Optional<WeekCalendar> existing = services.find(WeekCalendar.class);
        if (existing.isPresent()) return existing.get();
        WeekCalendar cal = new WeekCalendar(ZoneId.of(ctx.cfg().timezone));
        services.put(WeekCalendar.class, cal);
        return cal;
    }
}
