# sync - owner: module SYNC
Files: `SyncModule` (registers SyncService, LastSeenWriter, AuditLog), `DefaultSyncService`, `DefaultViewAssembler`, `JsonSnapshotFile`,
`DefaultLastSeenWriter`, `NodeHeartbeat` (clan_nodes + config_hash), `RedisNotifier` impl (v3, last), `admin/DefaultAuditLog`.
Algorithm is design 3.3: full load on boot / reconnect gap / last seq below min_seq; poll clan_events every sync.pollSeconds with a gapRereadSeconds
overlap; 5-minute version reconcile; SETTINGS events refresh `SettingsHolder`; snapshot file every 60 s; trim events to 24 h and publish min_seq (FULL nodes).
`refreshClans` gives read-your-write. Snapshots are built on the DB thread by copy-and-swap and never mutated afterwards.
DISPLAY nodes: same code, read-only user, only `UPDATE(last_seen)` on clan_players and INSERT/UPDATE on clan_nodes.
May call: `Database`, `Daos`, `SnapshotHolder`, `SettingsHolder`, `ConfigManager`, `DbClock`. No other service.

## Implemented (storage-sync module)
`SyncModule` wires everything on the DB thread. `DefaultSyncService` = full load / `EventPlanner` poll / 5-min reconcile / `refreshClans`
(read-your-write, then a Redis hint) / snapshot file / events trim on FULL nodes. `SnapshotBuilder` (pure) derives the immutable snapshot;
`DefaultViewAssembler`, `LiveScore` (provisional in-week score), `WeekIds` are pure. `JsonSnapshotFile` is hand-rolled JSON (format 1, always read back stale).
`DefaultLastSeenWriter` throttles to one `clan_players` write per sync.lastSeenMinIntervalMinutes and ships playtime as a delta.
`RespRedisNotifier` speaks RESP directly (no client library); `NoopRedisNotifier` when redis.enabled is false.
Conventions callers must know: ranking = GOLD, SILVER, BRONZE then live score; `ClanView.rankPos` is the position INSIDE the clan's division, 0 when FROZEN;
`ClanView.nextTax` is a projection (0 during holiday/founder season).
Tests: `EventPlanner`, `SnapshotBuilder`, assembler, snapshot file, RESP codec, and `DefaultSyncServiceH2Test` (real service + JdbcDatabase on H2).
