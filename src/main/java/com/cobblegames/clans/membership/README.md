# membership - owner: module MEMBERSHIP
Files: `MembershipModule`, `DefaultClanService`, `DefaultDisbandService`, `DefaultMembershipMaintenance` (schedule every 10 min on workers).
One transaction per call; re-read the actor role INSIDE it; lock the clan row for joins; enforce slots, cooldowns (LEAVE 3d, REINVITE_AFTER_KICK 7d),
bans, 3 officers, 7-day leader_xfer_until, single clan per uuid (PK). After commit call `SyncService.refreshClans`. Notices for offline targets go to `clan_notices`.
Leader change calls `TierResolver.resolveInTx(..., newLeader=true)`. Disband is soft (30-day name/tag reservation, 90-day rows).
May call: `Daos`, `SyncService`, `TierResolver`, `AuditLog`, `TagSanitizer` (motto), `Notifier` (lazy). Never `BankService`.

## Implementation notes (membership-commands agent, 2026-10-24)
Files: `MembershipModule`, `DefaultClanService` (also implements the read-side `MembershipQueries`), `DefaultDisbandService`, `DefaultMembershipMaintenance`,
pure `MembershipRules` + `ClanDirectory`, `MembershipMessages` (+ `src/main/resources/lang/membership_es.json`), package-private `Outcome` and `ClanRowEdit`.
Commands live in `command/MembershipCommands` and `command/MembershipAdminCommands` (builders only: ClanCommands / ClanAdminCommands attach them).

- Write pattern: lock the clan row FIRST (`lockById`), then re-read the actor, validate, write, `touch`/event, audit; after the commit `SyncService.refreshClans`
  completes before the future does; notifications run last and only if a `Notifier` is registered. Display / readOnly nodes answer `NODE_READ_ONLY`.
- Error `detail` strings are `sub` or `sub:arg` (arg = seconds for cooldowns); `MembershipMessages.error` maps `error.<code>.<sub>` then `error.<code>`.
- Pending disband = `clans.dissolve_requested_at`; the second-officer confirmation (bank above `dissolveBankThreshold`) is an audit row `disband.confirm`
  with the request timestamp. Maintenance (every 10 min, FULL nodes) executes due disbands and hands over inactive leaders (audit `leader.handover`,
  which `claimLeadership` reads back for the 7-day reclaim by the former leader).
- Tests: `MembershipRulesTest`, `MembershipCatalogTest`, `MembershipCommandTreeTest`, `DefaultClanServiceH2Test` (real Jdbc DAOs + V001 on H2).
