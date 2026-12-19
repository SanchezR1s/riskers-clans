# store - owner: module STORE
Implement every DAO interface in `store/jdbc` (`JdbcClanDao`, `JdbcMemberDao`, `JdbcPlayerDao`, `JdbcSocialDao`, `JdbcReservationDao`, `JdbcEventDao`,
`JdbcLedgerDao`, `JdbcPrizeDao`, `JdbcWeekDao`, `JdbcJobDao`, `JdbcSettingsDao`, `JdbcAuditDao`, `JdbcNodeDao`) and `JdbcDaos.create()`.
Plain PreparedStatement, no ORM, no threads, no caching. Every method takes a `Tx`; none opens a connection or commits.
Any change to a clan row bumps `version` and appends a `clan_events` row in the same transaction (`ClanDao.touch`).
Insert methods return false on duplicate key (SQLState 23000), they do not throw. Unique-key guards (ledger idem_key, prize UNIQUE) are the money-safety net.
Tests: H2 in MariaDB mode or a local MariaDB; run V001 through `MigrationRunner` and assert every table and unique key exists.
May call: `db`, `model`. Nothing else.

## Implemented (storage-sync module)
All 13 DAOs live in `store/jdbc` (+ package-private `Sql`, `Meta`, `Events`). Decisions worth knowing:
- `insertWithId` and `updateIfVersion` append their own CLAN event; `touch` appends the kind it is given. MemberDao writes do NOT bump the version: services call `touch(.., MEMBERS)`.
- `clan_meta.min_seq` = HIGHEST seq ever trimmed (node reloads when `last < min_seq`). `clan_meta.clan_id_seq` and `settings_version` are row-locked counters.
- Reads hide expired invites/requests/cooldowns; bans treat `until_ts = 0` as permanent.
- `JdbcMemberDao` joins `clan_players`, so `MemberRow.lastSeen/playtime/name` are the freshest known values.
- `addProgress`: per (player, type, week) cap, locks the player to the first clan of the week (UNIQUE(week_id, uuid)), adds to the type slot and GRAN_META.
- Jobs: states PENDING/RUNNING/DONE; DONE is never re-acquired.
- Tests: `JdbcDaosH2Test` runs the real V001 schema on H2 (MariaDB mode); lock contention is NOT covered (rig).
