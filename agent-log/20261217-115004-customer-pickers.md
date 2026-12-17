<!-- nexxo-fp: 4cd3cca7 -->
# Demo customer pickers for the bank and the shop

- **Tool / model:** Claude Code / claude-opus-5-5 (lead session)
- **Date:** 2026-12-17

## Task given

"Add a dropdown box to select the user for the e-commerce and bank apps, as a replacement for login." The candidate
chose: each system's own seeded customers (no data shared with the wallet), and the choice sets the identity plus
that customer's saved data.

## What was built

- **Bank:** `bank.customers` (Alice, Bob, Sam, each with their wallet VA as a saved payee) and
  `bank.transfers.customer_id` (`V11__customers.sql`); `BankCustomers`; *Signed in as* dropdown (`POST /customer`,
  CSRF-checked, HttpOnly cookie `BANK-CUSTOMER`). A customer's saved payee pre-fills the form (a `?va=` link from the
  wallet still wins), top-ups record the customer, and the table lists only their transfers (Guest: guest transfers
  and the opening balances).
- **Shop:** `shop.customers` (Alice, Bob) and `shop.orders.customer_id` (`V11__customers.sql`); `ShopCustomers`;
  *Shopping as* dropdown (`POST /customer`, cookie `SHOP-CUSTOMER`). Orders record the customer; *Recent orders*
  shows only theirs. Paying is unchanged: the customer signs in at the wallet.
- Unknown or malformed choices mean Guest. Cookie names are distinct per system (cookies on localhost ignore ports).
  This is a demo convenience, not authentication (documented on the page and in docs/design.md).

## Files changed

`backend/bank/...`: `BankCustomers` (new), `BankTransfers`, `BankPageController`, `templates/bank/index.html`,
`static/css/bank.css`, `db/migration/bank/V11__customers.sql` (new). `backend/shop/...`: `ShopCustomers` (new),
`ShopStore`, `ShopService`, `ShopController`, `templates/shop/index.html`, `static/css/shop.css`,
`db/migration/shop/V11__customers.sql` (new); test `ShopServiceTest`. System tests: `CustomerPickerTest` (new),
`ShopCheckoutTest`. E2E: `tests/pickers.spec.ts` (new). Docs: `docs/design.md` (schemas, UX), `README.md` (Try this).

## How it was checked

- `./mvnw verify`: wallet 254, bank 20, shop 12, system-tests 31 (3 new: saved payee + per-customer transfers,
  unknown choice = Guest + CSRF on the switch, per-customer orders), BUILD SUCCESS.
- `bash e2e/run.sh`: 23 passed (2 new picker tests; the first run failed both because the form and its dropdown
  shared the accessible name "Signed in as", fixed); `scripts/check-fingerprints.sh` OK.

## Human intervention / open issues

- The candidate picked the design (own seeded customers; identity + saved data) from two options the agent offered.
- A user who signs up at the wallet is not a bank or shop customer: they use Guest (and type the VA at the bank).
