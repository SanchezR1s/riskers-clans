# model - owner: architect (DONE in scaffold)
Immutable domain records, enums, `Result`/`ErrorCode`, `SettingKeys`. Timestamps are DB-time epoch seconds, 0 = unset, strings "" = unset.
Add a record here only through the architect; changing a record is a cross-module change.
