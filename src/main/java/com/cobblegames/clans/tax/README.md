# tax - owner: module TAX
Files: `TaxModule`, `TaxMath` (pure; unit tests first), `DefaultTaxEngine`.
Implements design 6.9 with the owner correction: NO accumulating debt (unfreeze = pay the current week only). `closeWeek` runs inside the
weekly-close transaction: lock the clan row, `JobDao.holdsEpoch`, pay (prize first, then dep) + ledger TAX with idem_key `TAX:{clan}:{T}` in the same commit,
or ledger TAX_MISSED `TAXMISS:{clan}:{T}` + unpaid_weeks. A duplicate idem_key rolls the whole transaction back.
Founding weeks and tax pause skip. 4th unpaid close disbands only when `autoDisband` is true, otherwise flags staff.
May call: `Daos`, `DisbandService`, `AuditLog`, `SyncService`.

## Implemented (economy-tax session)
`TaxMath` (pure), `ClanRowEdit` (copy-on-write ClanRow + commit helper, shared with bank), `DefaultTaxEngine`, `TaxModule`.
`weekT` = charged week T = W+1; fencing row = job of week previous(T), step `CloseStep.S4_TAX.ordinal()+1`. Ledger insert happens BEFORE any clan mutation
(duplicate idem_key = ALREADY_DONE, nothing touched). `pauseTax(Actor)` is on `DefaultTaxEngine` only (interface change requested).
Tests: `TaxMathTest`, `TaxEngineTest` (in-memory DAOs).
