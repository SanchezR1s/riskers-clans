# claims - Flan claim sharing (Round 6)
`ShareAccess` = pure decision (no Flan types). `SharedClaimIndex`/`SharedClaimsState` = immutable in-memory index read by the Flan listener on the server thread.
`DefaultSharedClaimService` = DB thread writes + audit + republish. `FlanSupport` loads `FlanPermissionListener` / `FlanClaimLocator` reflectively, only when Flan is installed.
Rules and rationale: docs/CLANS_IMPL_PLAN_2026-10-24.md "Flan claim sharing".
