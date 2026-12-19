# week - DONE (module WEEK)

Workers nodes only (`nodeMode.runsWorkers`). Singleton by lease with fencing.

* `WeekCalendar` (pure, both Chilean DST changes pinned in tests), `Eligibility`, `RankingMath`, `XpMath`, `WeekTuning`, `AnnounceText` (pure).
* `DefaultMissionGenerator` (seeded by week id, same set for every clan of a class; `replacementFor` for the Wednesday swap).
* `DefaultWeeklyService`: dedicated `RiskersClans-Week` thread; tick every 60 s opens the current week (lease step 0) and closes every due week
  (oldest first = catch-up). `CloseStepHandler.run` is synchronous, so the Week thread blocks on the DB thread through `DbCalls` (refuses to run on the
  server thread or the DB thread). `simulate` = all seven steps in ONE transaction that is rolled back. Job numbering: `clan_jobs.step = CloseStep.ordinal()+1`,
  keyed by the CLOSING week W (the tax engine fences on `previous(T)`).
* `AbstractStep`: batches of 10 clans, each transaction starts with `holdsEpoch` + `renew`; `LeaseLostException` aborts quietly.
* S1 seal (OPEN -> SEALED), S2 settle (member flags, scores, ranking, win counters, rival result), S3 prizes (ledger PRIZE rows, XP, streak, crown,
  item prizes within `itemWeeklyBudget`), S4 tax (TaxEngine), S5 transitions (autoDisband, effect expiry), S6 next week (missions, opening snapshot, rivals),
  S7 notices + broadcast.
* `DefaultWeeklyAnnouncer`: Wed 20:00 partial, Fri 20:00 goal + tax warning, Sat/Sun 18:00 tax warning, Sat/Sun happy hour, Sun 20:00 final stretch.

Ledger slots of S3: `100+n` completed mission n, `10` all required done, `11` personal-goal bonus per qualified member, `21..23` rank 1..3.
Extra `clan_settings` keys (all optional, defaults in `WeekTuning`): `missionPrize`, `allMissionsBonus`, `goalBonusPerMember`, `rankPrizeGold|Silver|Bronze`,
`xp*`, `qualifyMinPlaytimeHours`, `qualifyMinClanHours`, `itemMinPlaytimeHours`, `happyHour*`, `prizePreset.<KIND>`, `prizeMaxAgeDays`.
