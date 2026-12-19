# RiskersClans (com.cobblegames.clans)

Cross-server clans for Cobblegames (owner-authorised exception to the no-new-mods rule, 2026-10-24). Binding spec:
`docs/CLANS_DESIGN_2026-10-24.md` (tail "Correcciones del dueno" wins) and `docs/CLANS_DECISIONS_2026-10-24.md`.
Implementation plan, module owners, contracts and gates: `docs/CLANS_IMPL_PLAN_2026-10-24.md`.

Hard rules (owner): MariaDB is the source of truth, nodes keep immutable in-memory snapshots; ALL I/O (JDBC, Redis, HTTP, disk, Impactor)
off the server thread, no get()/join() reachable from tick, event or command; zero per-tick work, event hooks only bump LongAdders;
every game-state mutation on the server thread via MainThread.post / MainThread.apply; optional peers behind reflection or guarded classes;
player text in Spanish, never the section sign; menus are Ceremony GUIs calling /clan commands and reading riskers_clans placeholders (no Java GUIs).

Build: `./gradlew build` (add `-x test` if the forked test worker dies with Winsock 10106).
