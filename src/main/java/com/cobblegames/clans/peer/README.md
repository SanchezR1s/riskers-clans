# peer - interfaces: architect; implementations: the consumer module owner
Optional peers behind ports. `PeerLoader.detect` instantiates real implementations REFLECTIVELY (Class.forName) so a display node never loads
Cobblemon/Impactor/LuckPerms classes. Absent peer = `unavailable()` no-op. Implementations to write:
EconomyPort -> bank (`ImpactorEconomyPort`, own `RiskersClans-Economy` SingleThread, pattern Gyms EconomyBridge);
LuckPermsPort -> tag (`LuckPermsPortImpl`); CourierPort -> prize (`ConsoleCourierPort`); CobblemonPort -> mission (`mission.CobblemonMissionHooks`);
CarbonPort -> display (`CarbonPortImpl`, routes A/B/C after gates G1/G2); PermissionsPort -> command (`FabricPermissionsPort`); WebhookPort -> command.
