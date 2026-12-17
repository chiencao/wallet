<!-- nexxo-fp: 3ae1a037 -->
# Independent review of the OAuth server, and fixes

- **Tool / model:** Claude Code / claude-opus-5-5. Review by a separate, read-only subagent (general-purpose, fresh
  context, given the code paths, the RFCs and the grading criteria, not the lead's conclusions; it changed no file).
  Fixes by the lead session.
- **Date:** 2026-12-17

## Task given

The candidate re-read the brief and asked to (2) get an independent review of the hand-written OAuth server and fix
what it finds, (3) make the README's auth section consistent and add OAuth trade-offs, (4) fix the stale "Try this"
step; then commit and push.

## Review findings and what was done

| # | Severity | Finding | Done |
|---|---|---|---|
| 1 | medium | An approved payment could become impossible to charge: the shop learned the payment id only from the token response, and a second presentation of the code (two returns at once, or a lost token response) revoked its only token | PAR now returns `payment_id`, stored at checkout; burning the code and storing the token are one transaction; new recovery charge `POST /api/merchant/v1/payment-intents/{id}/charge` (client credentials, APPROVED payments of that merchant only, idempotent); the shop falls back to it |
| 2 | low-medium | A PAR replay with other `state` / `code_challenge` silently returned the old request; intent and request in two commits | Replay must match (else 400 `invalid_request`); closed request refused; intent + request in one transaction |
| 3 | low | Web callback trusted the unsigned cookie's `returnTo` | Checked again at the callback |
| 4 | low | Shop `state` not bound to the browser | HttpOnly `gadgethub_checkout` cookie (Path `/return`); a return in another browser is not redeemed |
| 5 | low | `iss` sent but not checked | Both clients check it |
| 6 | low | A payment could be approved with a 12-hour-old sign-in | Step-up: payment consent needs a password typed in the last 15 min (`SsoSessions.PAYMENT_REAUTH`); consent page offers "Sign in again" |
| 7 | low | Lockout by others; 423 reveals accounts | Kept (hard lock stops guessing; sign-up's 409 reveals emails anyway); written in README trade-offs |
| 8 | low | `/oauth2/authorize` writes rows without a limit; OAuth tables never cleaned | 120/min per IP on authorize; expired requests and tokens deleted a day after expiry |
| 9 | low | PAR errors in problem+json instead of OAuth format; body `client_id` ignored; token insert after code burn | OAuth errors (`invalid_request` / `invalid_authorization_details`); mismatching body `client_id` → 401; token in the same transaction |

Test gaps it listed, now covered: a second merchant (code and `request_uri` bound to their client, recovery charge
refused for another merchant's payment), expired token, PAR replay mismatch, step-up, `iss` mismatch, tampered
`returnTo` cookie, return in another browser, lost-token recovery across systems.

## Files changed

Wallet: `oauth/AuthorizationService`, `oauth/AuthorizationEndpoints`, `oauth/SignInController`,
`oauth/WebAppLoginController`, `oauth/OAuthClients`, `auth/SsoSessions`, `auth/AuthService`,
`payment/MerchantPaymentController`; tests `oauth/PaymentAuthorizationTest`, `oauth/WebSignInFlowTest`.
Shop: `WalletMerchantClient`, `ShopService`, `ShopController`; test `ShopServiceTest`. System tests:
`ShopCheckoutTest`. Frontend: `pages/Consent.tsx`. Docs: `README.md` (auth section rewritten as credential vs protocol,
OAuth trade-offs, "Try this" step 1, Phase 3 note, test counts), `docs/design.md` §3 and §6.

## How it was checked

- `./mvnw verify`: wallet 254, bank 20, shop 12, system-tests 28, BUILD SUCCESS.
- Frontend `tsc` clean, `vitest` 33 passed; `bash e2e/run.sh` 21 passed; `scripts/check-fingerprints.sh` OK.

## Human intervention / open issues

- The candidate asked for the review after re-reading the brief ("run many agents in parallel", "check output").
- Open by choice: hand-written authorization server (README trade-off), in-memory per-IP rate limits, no "not you?"
  on the consent page.
