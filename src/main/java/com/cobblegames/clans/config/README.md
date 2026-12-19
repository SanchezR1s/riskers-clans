# config - owner: architect (DONE in scaffold)
`ClansConfig` (config/RiskersClans/config.json, local node knobs only), `ConfigManager` (atomic hot reload, `ReloadParticipant` two-phase),
`ClanSettings` (typed view of the clan_settings table: ALL economy numbers live in the DB, not in files).
A module owning a hot file implements `ReloadParticipant` and registers it with `ConfigManager.register` in its `init()`.
