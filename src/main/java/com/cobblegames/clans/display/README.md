# display - owner: module DISPLAY
Files: `DisplayModule`, `PlaceholderRegistrar implements ClanPlaceholders`, `CarbonPortImpl`.
Register EVERY key in `PlaceholderKeys` with pb4. Callbacks are off-thread: read `SnapshotHolder` only, catch everything, return "" never raw text.
Docs to produce with the module: TAB `groups.yml` snippets per node (`%riskers_clans:tag_tab%` after rank and gym badge, `%riskers_clans:tag_nt%` in tagprefix),
Carbon format snippets for the route chosen by gates G1/G2, and the `scripts/clans` restart-check entries.
May call: `SnapshotHolder`, `SettingsHolder`, `ConfigManager`, `CarbonPort`. NEVER `Database`.

## Implemented (module DISPLAY)
- `PlaceholderValues` (pure: key + arg + viewer uuid to String, snapshot only) + `PlaceholderRegistrar` (pb4 `Placeholders.register`, answers `""` on any failure, never `invalid()`), `PlaceholderKeyList` (reflective list of `PlaceholderKeys`), `CarbonPortImpl` (route A only), `DisplayModule` (all node modes).
- Arguments: `tag_chat|tag_tab|tag_nt|tag_plain` accept `sp` (trailing space only when the player has a clan). `bank*`, `xp*`, `mission_*` accept `raw` for the unformatted number. `tag_preview [chat|tab|plain]` renders the player's `TagDrafts` draft (or the current tag). `locked_reason <kind> <id>` returns the exact Spanish lock reason or `""`. Families take a 1-based index: `member_name 3`, `mission_pct 2`, `top_name 1`, `dir_name 4`.
- Return `""` today (data not in `ClanView` yet, see interfaceChangesNeeded): `member_seen/points/eligible`, `invite_clan`, `invites`, `requests`, `prize_*`, `top_score`, `unpaid_weeks`, `rival`, `happy_hour`, `eligibility`.

### TAB `groups.yml` snippets (edit per node, then `/tab reload`; do NOT touch team names or sort keys)
```yaml
# survival / survival2 / minigames / lobby: append the clan tag AFTER rank + gym badge (the existing value stays first)
_DEFAULT_:
  tabprefix: '%luckperms:prefix%%luckperms:suffix%%riskers_clans:tag_tab sp%'
  tagprefix: '%luckperms:prefix%%luckperms:suffix%%riskers_clans:tag_nt sp%'
```
If TAB does not accept the `sp` argument (gate G9), use `%riskers_clans:tag_tab%` and put the separating space inside a TAB conditional. `tag_nt` is the SAME string as `tag_tab` (vanilla team prefix injected through TAB; we create no scoreboard teams). With a clan `nameColor` set the string ends with a legacy colour code (`&6`), which TAB may use as the team colour (G9: verify). `nametag.enabled=false` in config.json blanks `tag_nt` only (emergency switch for the Pokemon-inherits-team-prefix effect).

### Carbon (gates G1/G2)
Route A (implemented): Carbon resolves `%riskers_clans:tag_chat sp%` itself from the pb4 placeholder, inserted before `<display_name>` in each channel format. Phase 0 must prove it with a remote sender; if it fails, route B/C are NOT implemented (C needs a Gyms change in the same restart). `tag_chat` is MiniMessage (`<gradient:#a:#b>[RKS]</gradient>`, emoji glyph wrapped in `<#ffffff>`).

### Restart checks to add (scripts/survival/restart_checks.json, not edited by this module)
- `clans_placeholders_registered`: `log_has` `\[RiskersClans\] \d+ placeholders riskers_clans:\* registrados`.
- `clans_tag_catalog_ok`: `log_lacks` `tag_catalog.json invalido|badwords.json invalido`.
- `clans_tag_files_exist`: `file_contains` on `config/RiskersClans/tag_catalog.json` for `"rankTiers"` and on `badwords.json` for `"reservedTags"`.
- `clans_tab_no_raw_percent`: after `/tab reload`, a bot's tab entry must not contain `%riskers_clans` (T20).
