# prize - DONE (module PRIZE)

* `DefaultPrizeService`: `enqueueInTx` (inside S3; top `itemRecipientsPerClan`, item-eligible only, UNIQUE row makes it idempotent), `forPlayer`, `adminResend`.
  Money prizes are ledger rows written by week S3. No gems, no gem-shop items, no Pokemon. Preset id: `clan_settings prizePreset.<KIND>` (default `clans_<kind>`).
* `DefaultPrizeWorker`: runs only where `courier.enabled`; ONE row at a time, `courier.perMinute` per rolling minute.
  claim (step 1, lease 90 s) -> LP node `riskers.clans.courier.<uuid>` granted + verified visible -> step 2 -> step 3 committed BEFORE the command ->
  SENT / LIMIT -> DEFERRED (due time in `lease_until`) / "to 0 players" -> DEFERRED / definite failure -> FAILED / unknown -> UNCERTAIN.
  After step 3 a failure never releases the row. LP orphan sweep 5 s after boot and every 10 min (shares the busy flag with a send).
* `ConsoleCourierPort`: runs `courier.sendCommand` as console with a capturing `CommandOutput`, completes off the server thread after 1.5 s, parses
  `Sent preset <id> to 1 players`. Command tokens are validated (no spaces / separators).
