package com.cobblegames.clans.node;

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

/** Typed registry. Modules fetch OTHER modules through interfaces only (see the dependency table in CLANS_IMPL_PLAN). */
public final class ServiceRegistry {
    private final Map<Class<?>, Object> map = new ConcurrentHashMap<>();
    public <T> void put(Class<T> type, T impl) { map.put(type, impl); }
    public <T> Optional<T> find(Class<T> type) { return Optional.ofNullable(type.cast(map.get(type))); }
    public <T> T require(Class<T> type) {
        T v = type.cast(map.get(type));
        if (v == null) throw new IllegalStateException("service not available: " + type.getSimpleName());
        return v;
    }
}
