<!-- nexxo-fp: 5fafedcf -->
# End-to-end tests (Playwright)

Browser tests of the demo use cases of `docs/design.md` §9, run against the real stack (wallet, bank and shop containers, Postgres, Mailpit)
started by Docker Compose. Only Docker is needed on the host.

## Run

From the repository root, one command (builds the three apps, waits for them to be healthy, runs the suite, returns its exit code):

```bash
docker compose --profile e2e up --build --attach e2e --abort-on-container-exit --exit-code-from e2e
docker compose --profile e2e down -v      # afterwards: remove containers and the database volume
```

`--attach e2e` matters: without it `--abort-on-container-exit` stops everything as soon as the one-shot `secrets`
container finishes (exit 0), before the apps have even started.

Next to a running dev stack (ports 8080/8090/8070/8025/5432 already taken), use the script: it runs in its own compose
project `wallet-e2e` with no published host ports (`e2e/docker-compose.override-local.yml`) and removes it afterwards:

```bash
e2e/run.sh          # fresh database
e2e/run.sh --keep   # keep the database volume, to check a second run on a persistent DB
```

Report: `e2e/playwright-report/index.html` (traces and screenshots of failures in `e2e/test-results/`).
CI: `.github/workflows/e2e.yml` runs the same command on every push and pull request to `main`.

Against the systems already running on http://localhost:8080 / 8090 / 8070 (e.g. `docker compose up`), with Node 22 on the host:
`cd e2e && npm ci && npx playwright install chromium && npx playwright test` (no proxy is started then).

## How the browser reaches the three systems: the localhost proxy

The systems build absolute URLs from their public base URLs (shop :8070 → wallet sign-in / consent :8080 → back to the
shop), so the browser must use exactly `http://localhost:8080`, `:8090` and `:8070`. Inside the `e2e` container "localhost" is the
container itself, and the compose host names would give the wrong origins (and Chrome forces HTTPS for a host named `app`,
`.app` being an HSTS-preloaded top-level domain). `localhost` is also a secure context, which the SPA
needs for `crypto.randomUUID` (Idempotency-Key).

So `global-setup.ts` starts a tiny TCP proxy (`support/proxy.ts`, Node `net`) inside the test container, from
`PROXY_TARGETS=8080=wallet:8080,8090=bank:8090,8070=shop:8070,8025=mailpit:8025` (set in `docker-compose.yml`):

```
browser → localhost:8080 → proxy → wallet:8080
browser → localhost:8090 → proxy → bank:8090
browser → localhost:8070 → proxy → shop:8070
tests   → localhost:8025 → proxy → mailpit:8025    (Mailpit API: alert emails)
```

Then it waits for `/actuator/health/readiness`. Without `PROXY_TARGETS` (tests run on the host) no proxy starts.

## Tests

| File | Use cases |
|---|---|
| `tests/auth.spec.ts` | 1 sign up → dashboard $0.00; USER → `/wallet/`, ADMIN → `/wallet/admin`; wrong password, lockout after 5 failures · 2 logout revokes the captured access token (401) |
| `tests/money.spec.ts` | 3 bank top-up (pre-filled `?va=`) · 4 send with recipient lookup, receipt, recipient sees it · 5 insufficient funds, self, unknown recipient · 6 double-click Confirm = one transfer; same Idempotency-Key = same transfer · 9 activity + detail, ledger entries sum to $0.00 |
| `tests/checkout.spec.ts` | 7 shop → wallet consent (OAuth code + PKCE) → Approve → "Order paid ✓"; not signed in → wallet sign-in first; Cancel → "Payment cancelled", no money taken · 8 seller sees the income |
| `tests/reconciliation.spec.ts` | 11 "Don't send webhook" → admin "Run now" (today) → MISSING_IN_WALLET → alert email in Mailpit · 12 "Post missing deposit" with a note → user credited → re-run no longer reports it |
| `tests/rbac.spec.ts` | 10 USER on `/wallet/admin` redirected; USER on admin API 403; anonymous 401; ADMIN on money API 403 |

Use case 13 (two instances, job runs once) is not covered here.

## Design rules

- **Repeatable on a persistent database:** every test creates its own users (unique emails per run) and funds them
  through the Bank page; seeded users are only used where the use case needs them (admin, seller, Bob as a
  recipient for a declined transfer). Reconciliation runs for today (UTC); a manual run supersedes older ones.
- **Rate limits:** sign-in and sign-up allow 10 attempts per minute per IP, and every test comes from the same
  container IP. Helpers (`support/api.ts`, `support/ui.ts`) wait for `Retry-After` and try again on 429. Users are
  mostly created through the API in the page's context (`page.request` shares the browser's cookies); the sign-up
  and sign-in forms are tested once each in `auth.spec.ts`.
- **Serial:** one worker, so tests never race on rate limits or on today's reconciliation run.
- **Accessible selectors:** `getByRole` / `getByLabel` / `getByText`, the same names a user or screen reader sees.
