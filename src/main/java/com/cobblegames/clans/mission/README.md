# mission - DONE (module MISSION)

Hot path -> DB path. Survival and Survival 2 only (`cfg.missionsActive()`).

| File | Role |
|---|---|
| `CobblemonMissionHooks` | `CobblemonPort` impl, 100 % reflective (no compile dependency): subscribes `CobblemonEvents.POKEMON_CAPTURED`, `BATTLE_VICTORY`, `HATCH_EGG_POST`, `EVOLUTION_COMPLETE`, `POKEDEX_DATA_CHANGED_POST` through `Observable.subscribe(Priority, Consumer)`. Names verified against the public 1.8.0 API jar. A missing event only disables that one hook. PeerLoader must instantiate it reflectively. |
| `LongAdderMissionSink` | `MissionEventSink`. Server thread, O(1): immutable snapshot lookups, array read of the pool, local token bucket, `LongAdder.add`. No IO, no locks, no tick. Extras: `recordPvp` (other clan, 2/day 3/week per pair), `recordGym`, `readOnly(supplier)`. |
| `MissionCounters` | bounded `ConcurrentHashMap<(player,week,type), LongAdder>` + bounded queue for dedup-keyed events + "pending" numbers for menus. |
| `TokenBuckets` | per node approximate minute/hour windows and PvP pair counters (memory only; SQL is authoritative). |
| `DefaultMissionFlusher` | DB thread, every 5 s: drains, `markBatch` (node, boot_id, batch_seq) in the same tx, `dedup`, `addProgress` (per-person cap in SQL), lazy mission seeding, one `PROGRESS` event per clan per 30 s (dirty clans are never left without it), late deltas of a sealed week dropped + audited. A failed batch is retried with the SAME sequence. |
| `JsonMissionPool` | `mission_pool.json` (hot reload, two-phase). |
| `MissionApi` | static facade for other mods (Gyms): `gymChallenge(challenger, leader)`, `contribute(...)`. |
| `MissionSeeding`, `MissionServices`, `TimeWindow`, `DedupKeys` | helpers. |

Amount semantics: `record(..., amount, ...)` = event weight (points = amount x `pointsPerEvent`; shiny capture passes 20, legendary 10);
`recordExternal` = PtC directly (no happy hour, no local bucket, SQL caps still apply).
Happy hour (Sat 18-20, Sun 12-14 Chile): +50 % via settings `happyHourEnabled` / `happyHourPct`.
Raids (INCURSIONES) have no Cobblemon event: only `clanadmin contribuir` / `MissionApi.contribute`.
