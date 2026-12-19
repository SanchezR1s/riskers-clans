# command - owner: module COMMAND
Files: `CommandModule`, `ClanCommands` (/clan, alias /clanes), `ClanAdminCommands`, `DefaultMessageCatalog` (messages_es.json), `DefaultNotifier`,
`DefaultConfirmationStore`, `DefaultLoginHooks`, `FabricPermissionsPort`, `WebhookPortImpl`, `admin/DefaultAdminService`.
Every GUI action of the Ceremony menus must exist here as a command (list in `ClanCommands` javadoc). Text input (tag text, motto, name) is a command
argument. Services are resolved lazily (tree registered at startup in `ClansMod`). Join never waits on the DB. No JDBC here.
May call: every service interface through the registry, `MainThread`, `SnapshotHolder`, `MessageCatalog`.
