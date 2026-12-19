# shop - clan block shop (0.1.8, owner 11-14)

The leader and officers pay building blocks from the clan bank. The bank stays a sink: money never reaches a wallet, it only becomes blocks.

- `ShopCatalog`: READS the server block shop (`config/skiesguis/guis/<shopSourcePrefix>*.json`): item id + unit price from each menu item that
  has `give %player% <item> <n>` and a `CURRENCY_WITHDRAW` on the same click. Highest unit price of the clicks wins. DB thread, every 60 s, only
  when a file changed; a broken file keeps the last good catalogue. No second price list.
- `ShopRules` (pure): settings `shopEnabled` (default false), `shopRole` (2 = leader + officers), `shopPricePct`, `shopMaxUnits`,
  `shopOfficerDailyMax` (officers only, Chile day), `shopSourcePrefix`, `shopAnnounce`.
- `DefaultShopService`: ONE tx = role re-read, clan row lock, officer cap (`LedgerDao.spentSince`), `DefaultBankService.charge` (ledger TAGBUY,
  idem `SHOP:<uuid>`, stamped with the buyer; the kind column is an ENUM, so no new kind and no migration), audit `shop.buy`, BANK event.
  `refund` = ledger REFUND row `REF:SHOP:<uuid>` (flag SHOP) + both balances back + audit `shop.refund`; idempotent.
- `command/ShopCommands`: `/clan tienda` (alias `/clan bloques`) `precio <bloque> [n]`, `comprar <bloque> <n> [confirmar]`. Charge first, then the
  hand-over on the server thread (inventory, the rest dropped as the buyer's items). Buyer gone before the hand-over = automatic refund.
- Known gap: a server crash between the commit and the hand-over leaves a charge without blocks. The audit row `shop.buy` has everything
  needed for `/clanadmin ajuste`.
- FULL nodes only (`registersCommands && allowsWrites`). Tests: `shop/ShopPureTest`, `shop/ShopServiceH2Test`.
