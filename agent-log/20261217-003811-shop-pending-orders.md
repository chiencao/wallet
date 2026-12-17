<!-- nexxo-fp: c6b47769 -->
# shop-pending-orders
- Tool / model: Claude Code / claude-opus-5-5
- Task (bug reported by the candidate): after a wallet payment failed with "Not enough money in your wallet", the
  shop's "Recent orders" showed a new PENDING row for every attempt.
- Cause: every *Pay with Wallet* click creates a PENDING order + payment intent. Insufficient funds leaves the intent
  open on purpose (top up, come back, pay the same link), and *Cancel* just goes back to the shop, so nothing ever
  closed the order; the shop page listed every order, newest first.
- Fix (shop module only):
  - `ShopStore`: `recentPaid` (PAID only, newest paid first) replaces `recent`; `expirePendingCreatedBefore`;
    `markPaid` also accepts EXPIRED (the wallet is the source of truth).
  - `ShopService.recentPaidOrders()`: closes PENDING orders older than `PAYMENT_WINDOW` (20 min = intent TTL 15 min
    + margin) as EXPIRED, then returns the last 5 paid orders.
  - `ShopController` / `templates/shop/index.html`: table shows paid time; empty text "No paid orders yet."
  - `docs/design.md` §8 shop: the order lifecycle.
- Checked: `ShopCheckoutTest` +2 tests (failed payment not listed, stays PENDING, expires after the window; a payment
  confirmed before the sweep still turns the order PAID on return). `./mvnw verify` 299 green; E2E suite re-run.
- Human intervention / open issues: bug found by the candidate while clicking through. Not done (future): a wallet
  "cancel payment" API so *Cancel* closes the intent and the order at once.
