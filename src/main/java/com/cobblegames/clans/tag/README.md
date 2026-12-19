# tag - owner: module TAG
Files: `TagModule`, `TagSanitizer`, `ContrastCheck`, `JsonTagCatalog` (tag_catalog.json, ReloadParticipant), `TagRenderer`, `DefaultTierResolver`,
`DefaultTagService`, `LuckPermsPortImpl`.
Tag = vanilla team tag (owner 10-24): ONE render for tab and nametag, injected through TAB placeholders; we never create scoreboard teams.
Sanitizer corpus tests first (leetspeak, confusables, PUA, MiniMessage, section sign, zalgo, bidi, zero width). Emoji only by catalogue id, PUA E600-E67F by escapes.
Tier = clan level AND leader paid rank; resolved in one place (FULL worker), stored on the clan row; display nodes read it.
May call: `Daos`, `SyncService`, `LuckPermsPort`, `AuditLog`, `BankService.chargeInTx` (lazy, bank is initialised later).

## Implemented (module TAG)
- **Pure, unit-tested:** `TagSanitizer` (tag, clan name, free text, skeleton, bad words, near-bad-word), `ContrastCheck`, `TagColors`, `TagPolicy` (unlock rules and exact Spanish lock reasons), `TagRenderer` (4 strings + degrade), `TierMath` (grace rules), `StoredTag`, `TagRenderJson`, `TagDefaults`.
- **Catalogue / lists (hot reload via `ConfigManager.reload()`):** `JsonTagCatalog` reads `config/RiskersClans/tag_catalog.json`; `TagLists` reads `badwords.json` (bad words, `allow` fragments, `reservedTags`, `reservedNames`). Both write their default from `src/main/resources/riskers_clans/*.default.json` when missing. A broken file never half-applies and never blocks boot (embedded default).
- **Services registered:** `TagCatalog`, `TagLists` (membership/bank: `services.require(TagLists.class).clanName(raw, staff)` and `.tag(raw, staff)` = the SAME pipeline), `TagDrafts` (per-player editor draft, memory only), `TierResolver` (+ concrete `DefaultTierResolver`), `TagService`.
- **Tier model:** `leader_tier` = leader's REAL paid-rank step (1 = none/cracked, 2 Aprendiz+, 3 Elite+, 4 Maestro+, 5 Leyenda+). Render tier = `min(levelTier(level), rank tier)`, with the 7-day grace holding the rank the selection was made under (`selected_by_rank`). Leader change: no grace (`tier_grace_until` = now as an "already consumed" marker). `clan_settings.tierGroups` (JSON rank to LP group, reserved key `_context` = `server=survival`) must be filled in Phase 0 (G10); empty map = everyone is tier 1 (safe default).
- **`clans.tag_spec` is an envelope** (`StoredTag`): `{v,status,spec,paidDep,paidPrize,refunded}`; status AUTO/PENDING/APPROVED/REJECTED/FORCED/DEFAULT. Default tag = grey `[CLAN]`, `tag_key = "!c<id>"` (never producible by the sanitizer, so UNIQUE(tag_key) is safe). `clans.tag_render` is `{chat,tab,nametag,plain}` (`TagRenderJson`).
- **Async only:** LuckPerms lookups on LP's executor, JDBC on the DB thread, no `get()/join()`. The only periodic job is `resolveAll()` every 10 min (FULL nodes with LuckPerms); the join hook is a map lookup that schedules the refresh on the DB thread.
