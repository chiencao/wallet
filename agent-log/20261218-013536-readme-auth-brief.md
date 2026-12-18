<!-- nexxo-fp: 4651b03b -->
# README: authentication section checked against the brief

- **Tool / model:** Claude Code / claude-opus-5-5
- **Task:** make sure the README's authentication section answers every point of the brief's "Authentication" part
  (choose and explain the sign-in method; store credentials, secrets and sessions safely and explain the cryptography;
  simple sign-in without weaker security; trade-offs and next steps).

## Changes
- `README.md`, Authentication:
  - New table comparing passkeys, magic links and one-time codes with passwords, and why each was not chosen.
  - New "Simple for users" list.
  - New rows for the sign-in session and for OAuth codes and shop tokens.
  - New "Secrets, and the cryptography I rely on" part: where secrets live, randomness, Argon2id against SHA-256,
    ES256, HMAC, PKCE, constant-time comparison, in transit and at rest.
  - Run table: E2E count 19 → 24.
- `docker/gen-secrets.sh`: header comment said "merchant API key"; it is now the shop's OAuth client secret.

## How it was checked
- Every new claim was checked against the code (`Hashing` with `SecureRandom` and `MessageDigest.isEqual`;
  `SsoSessions` stores SHA-256 and sets the `Secure` flag only when configured; codes and shop tokens hashed in
  `AuthorizationService`; sign-up issues a session in `SignInController`).
- `scripts/check-fingerprints.sh`.

## Human intervention / open issues
- None. Not committed yet (waiting for the candidate).

## Follow-up: evals and tests deliverable
- `README.md`: the one-paragraph "Evals" note became the subsection "Evals and tests that checked the agents' code":
  definition of done given to each agent, a table of test layers (counts, what each proves, real test names), where
  CI runs them, the two independent reviews, and which layer caught which agent bug.
- Checked: every test name quoted exists (grep); counts match the last full run (256/20/12/32 backend, 33 frontend,
  24 Playwright); CI steps read from `.github/workflows/ci.yml` and `e2e.yml`. Fixed two of my own drafting errors
  (a frontend API client test that does not exist; the 100/60 figures attached to the wrong test).

## Follow-up: no live deploy
- The candidate decided not to deploy a live instance; `README.md` "Live demo" now says so and points to the
  one-command local run and to `docs/deploy.md`.
