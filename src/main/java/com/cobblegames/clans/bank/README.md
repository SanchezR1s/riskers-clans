# bank - owner: module BANK
Files: `BankModule`, `BankMath`, `DefaultBankService`, `DefaultClanCreationService`, `ImpactorEconomyPort` (+ `EconomyExecutor` = SingleThread "RiskersClans-Economy").
Deposit and create-clan state machines are design 6.5 verbatim: PENDING -> withdraw (economy thread) -> APPLIED + credit, AMBIGUOUS -> NEEDS_REVIEW,
failed credit after a debit -> automatic REFUND (idem `REF:{op_id}`), recovery task every 60 s and at boot (never auto-credit an unknown PENDING).
`chargeInTx` is the shared purchase primitive (rename, tag change, re-roll, level) with the 50% bank_dep rule.
Economy is touched ONLY by deposit and create. Gate: economy needs `economy.enabled` and the Impactor shared-DB cutover (another session owns it).
May call: `Daos`, `EconomyPort`, `SyncService`, `TagSanitizer`, `TierResolver`, `AuditLog`.

## Implemented (economy-tax session)
`PendingOps` holds the whole money state machine (deposit + create share it: PENDING step0 -> withdraw -> step1 -> credit/ REFUND row, recovery of this node's PENDING rows older than 120 s).
`ImpactorEconomyPort(String currencyKey)` must be instantiated by PeerLoader only when `cfg.economyActive()` and Impactor is loaded.
`NamePolicy` (optional service from the tag module) supplies reserved words and badwords to clan creation.
Tests: `BankMathTest`.
