package com.cobblegames.clans.compose;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.function.BooleanSupplier;

/**
 * Soft link to RiskersCobblegamesGyms (1.8.2.1+), reflective and cached: {@code com.cobblegames.gyms.api.LeaderBadgeApi}
 * {@code ready()}, {@code leaderNickname(UUID, String)} and {@code recognizes(String)}. Gyms answers from an immutable snapshot of its live state
 * (also for offline players), so every call is a map lookup. API class missing and the Gyms mod NOT loaded = Gyms absent: {@code ready()} true, no leaders, nothing
 * recognised. API class missing but the Gyms mod loaded = an older jar (1.8.2) that still writes leader nicknames itself: {@code ready()} false
 * (sweep and scrub skip, so the two never fight over the nickname). Any other failure answers "not a leader" / "not recognised" for that call only.
 */
public final class GymsView implements LeaderSource {
    private static final String API = "com.cobblegames.gyms.api.LeaderBadgeApi";
    private volatile Method ready;
    private volatile Method leader;
    private volatile Method recognizes;
    private volatile boolean missing;
    private volatile Method inactive;   // optional: absent in the first 1.8.2.1 builds = never inactive
    private volatile boolean inactiveMissing;
    private final BooleanSupplier gymsModLoaded;

    public GymsView() {
        this(() -> {
            try {
                return net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("riskers_gyms");
            } catch (Throwable t) {
                return false;
            }
        });
    }

    GymsView(BooleanSupplier gymsModLoaded) { this.gymsModLoaded = gymsModLoaded; }

    private boolean resolve() {
        if (missing) return false;
        if (ready != null && leader != null && recognizes != null) return true;
        try {
            Class<?> c = Class.forName(API);
            ready = c.getMethod("ready");
            leader = c.getMethod("leaderNickname", UUID.class, String.class);
            recognizes = c.getMethod("recognizes", String.class);
            return true;
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            missing = true;
            return false;
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean ready() {
        if (!resolve()) return missing && !gymsModLoaded.getAsBoolean();   // older Gyms jar (mod loaded, no API) = not ready; absent = nothing to wait for; a transient failure = not ready, retry next sweep
        try {
            return Boolean.TRUE.equals(ready.invoke(null));
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public String leaderNickname(UUID player, String name) {
        if (!resolve()) return null;
        try {
            Object r = leader.invoke(null, player, name);
            return r instanceof String s && !s.isBlank() ? s : null;
        } catch (Throwable t) {
            return null;
        }
    }

    @Override
    public boolean recognizes(String plain) {
        if (plain == null || plain.isEmpty() || !resolve()) return false;
        try {
            return Boolean.TRUE.equals(recognizes.invoke(null, plain));
        } catch (Throwable t) {
            return false;
        }
    }

    @Override
    public boolean legacyJar() {
        return !resolve() && missing && gymsModLoaded.getAsBoolean();
    }

    @Override
    public boolean inactive() {
        if (inactiveMissing || !resolve()) return false;
        try {
            Method m = inactive;
            if (m == null) {
                m = Class.forName(API).getMethod("inactive");
                inactive = m;
            }
            return Boolean.TRUE.equals(m.invoke(null));
        } catch (ClassNotFoundException | NoSuchMethodException e) {
            inactiveMissing = true;
            return false;
        } catch (Throwable t) {
            return false;
        }
    }
}
