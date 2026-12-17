<!-- nexxo-fp: 45c0cf18 -->
# Demo password on the wallet sign-in page

- **Tool / model:** Claude Code / claude-opus-5-5 (lead session)
- **Date:** 2026-12-17

## Task given

On the wallet sign-in page, show the demo password instead of "The password is in the project README". Also asked why
"Shopping as Bob" at the shop still lets the customer sign in to another wallet account (answered: the shop's customer
and the wallet account are identities at two different companies, like a shop account and the PayPal account that
pays; offered OIDC `login_hint` to pre-fill the email, not built).

## Files changed

`backend/wallet/.../shared/web/PublicConfigController.java` (`/api/config` also returns `demoPassword`, public demo
data), `frontend/src/api/queries.ts`, `frontend/src/pages/SignIn.tsx` (shows "Password: …" under the demo accounts),
test `oauth/WebSignInFlowTest` (`/api/config` answers bankUrl and demoPassword), `README.md` (test count).

## How it was checked

`./mvnw -pl wallet verify`: 255 tests, BUILD SUCCESS. Frontend `tsc` clean, `vitest` 33 passed. Local stack rebuilt:
`/api/config` answers the demo password; `scripts/check-fingerprints.sh` OK.

## Human intervention / open issues

None.
