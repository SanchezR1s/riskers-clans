# admin - owner: AuditLog impl -> module SYNC; AdminService impl -> module COMMAND
`AuditLog` is registered in `SyncModule.init` so every later module can require it at init. `AdminService` covers the /clanadmin actions no other module owns.
