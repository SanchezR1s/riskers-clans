# db - owner: architect (DONE in scaffold)
`Database.tx/read` is the only door to JDBC and runs on the single `RiskersClans-DB` thread. `Tx` is valid only inside its `TxBody`.
`MigrationRunner` + `V001__initial.sql` (additive, idempotent). New schema = new `V00N__*.sql` + a line in `Migrations.ALL`; never edit a shipped file.
`DbClock` is DB time; use `tx.now()` or `clock.nowSeconds()`, never `System.currentTimeMillis()` for game logic.
