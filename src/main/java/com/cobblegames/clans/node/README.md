# node - owner: architect (DONE in scaffold)
`NodeMode`, `NodeState`, `NodeRuntime` (boot on the DB thread), `ClansModule` + `ModuleList` (init order), `ServiceRegistry`, `MainThread`.
Rule: `init()` may `require()` services of EARLIER modules only. A service of a LATER module is fetched lazily at call time
(`services.require(X.class)` inside the method), never stored in a constructor.
