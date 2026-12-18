<!-- nexxo-fp: bda5d9ba -->
# Wallet platform

A USD wallet on a **double-entry ledger**, with a simulated **bank** (top-ups, statements) and a simulated **shop**
(checkout), a **daily reconciliation** job with email alerts, and an **admin** site for reconciliation and
transaction investigation. Built for the Nexxo "Technical Lead, Core Technology" test, topic **01 Wallet**, AI-first:
agents wrote the code, I scoped, directed, reviewed and decided.

- **Live demo:** not deployed. The whole platform (three apps, Postgres, email inbox) runs locally with one command,
  `docker compose up --build`: see [Run it](#run-it-one-command). A deploy plan for free hosting is in
  [docs/deploy.md](docs/deploy.md).
- **Demo accounts:** `alice@demo.local`, `bob@demo.local`, `seller@demo.local`,
  `admin@demo.local`, password `DemoPass-2026!`. Public demo data. You can also sign up.

| Balance and history (every line shows the balance after it) | Money sent to another user |
|---|---|
| ![Wallet dashboard: balance, virtual account, recent activity with running balances](docs/screenshots/balance_history.png) | ![Transfer receipt: amount, masked recipient, new balance, transaction id](docs/screenshots/transfer_success.png) |

## Run it (one command)

```bash
docker compose up --build
```

Three separate systems start, each on its own port:

| System | URL |
|---|---|
| Wallet (users and admin) | http://localhost:8080 |
| Demo Bank (top up a wallet) | http://localhost:8090 |
| Gadget Hub (shop checkout) | http://localhost:8070 |
| Alert emails (Mailpit) | http://localhost:8025 |

Only Docker is needed: keys and secrets are generated on first start, one Docker volume per system (nothing secret in
the repo).

| Also | Command |
|---|---|
| Backend tests (Testcontainers: each app, then the three together) | `cd backend && ./mvnw verify` |
| Frontend tests + build | `cd frontend && npm ci && npm test && npm run build` |
| End-to-end (Playwright, in Docker, 24 tests) | `docker compose --profile e2e up --build --attach e2e --abort-on-container-exit --exit-code-from e2e` (or `bash e2e/run.sh` if the ports are busy); see [e2e/README.md](e2e/README.md) |
| Two instances, job runs once | `bash scripts/ha-demo.sh` (nginx on :8088 in front of two wallet instances) |

## Try this (5 minutes)

1. **Pay at the shop**: open the shop (:8070), optionally pick *Shopping as: Alice Nguyen* (the shop and the bank have
   no login: a dropdown picks one of their own demo customers) → *Pay with Wallet* → the wallet's sign-in page, with
   Alice's email already filled in from the shop's `login_hint` (any account can still sign in): sign in as Alice →
   the wallet's consent page ("Gadget Hub asks to charge your wallet") → *Approve $98.00* → back on the shop:
   "Order paid ✓". *Cancel* instead takes no money.
2. **Seller income**: sign in as `seller@demo.local` → the payment is in Activity.
3. **Top up**: Wallet dashboard → *Top up at bank* opens the bank's own site (virtual account pre-filled) → amount →
   *Top up* (or open the bank directly and pick *Signed in as: Alice Nguyen*: her saved payee fills in her wallet's
   virtual account): the bank's server sends a signed webhook to the wallet's server (not through your browser) and the
   balance updates. The bank page shows what the wallet answered (`HTTP 200 CREDITED`).
4. **Break it**: at the bank pick *Simulate problems → Don't send webhook* and top up again: the bank has the money,
   the wallet does not.
5. **Catch it**: sign in as admin → *Run now* for today → the run shows `MISSING_IN_WALLET` and a balance mismatch;
   an alert email arrives in Mailpit.
6. **Fix it**: open the run → *Post missing deposit* (note required) → re-run: **CLEAN**. *Investigation* shows the
   full timeline of any transaction (postings, raw webhook, payment intent, audit events).

## Scope

The brief asks for balances, transfers and history on a double-entry ledger. I scoped it as the smallest
**realistic** wallet: money has to come from somewhere (a bank), go somewhere (a merchant), and be checked every day
(reconciliation), because these are the core primitives of the role.

| In | Out (next steps) |
|---|---|
| Sign up / sign in / sign out, USER and ADMIN roles | Passkeys, MFA, email verification, password reset |
| One USD wallet per user, P2P transfers with memo, history, detail with ledger lines | Multi-currency and FX |
| Bank simulator: top-up to a virtual account, signed webhooks, statement API, chaos switches | Real bank rails, withdrawals/payouts |
| Shop simulator: seeded cart, "Pay with Wallet" (OAuth code + PKCE, consent on the wallet) | Refunds, partial captures, shop webhooks |
| Daily reconciliation (single instance), email alert, admin repair | Suspense account for unmatched money, 4-eyes approval |
| Admin: reconciliation dashboard, transaction investigation | Back-office user management, KYC/AML limits |

This is larger than the brief's "3–4 hours" guide on purpose; the extra pieces are where wallet bugs usually hide
(external money in, reconciliation, idempotent retries across systems), so I preferred to show them working.

## Architecture

Three separate systems, as three companies would run them: the **wallet**, a **bank** and a **shop**. Each is its
own Spring Boot app (Java 25, Spring Boot 4.1.3), with its own container, URL, database, database login and
secrets. They live in one repo (three Maven modules) only because this is a demo.

```
 browser ──► Wallet :8080 (API + React SPA)     Bank :8090 (pages + API)        Shop :8070 (pages)
               │  db: wallet                       │  db: bank                       │  db: shop
               │◄── webhook: deposit.completed ────┤  HMAC-SHA256 signature          │
               ├── statement API ─────────────────►│  OAuth2 client credentials,     │
               │                                   │  private_key_jwt                │
               │◄── PAR, token, charge ──────────────────────────────────────────────┤  OAuth client: code + PKCE
```

- **No shared code, no shared database.** The modules depend only on libraries, never on each other, so the compiler
  keeps them apart. Each database login can open only its own database. In Docker they sit on separate networks:
  wallet↔bank and wallet↔shop; the bank and the shop cannot even reach each other.
- **Each system holds only its own secrets.** The bank knows the wallet only by its public key (and the shared webhook
  secret); the wallet stores only a hash of the OAuth client secret it gave the shop.
- **Calls between systems are server to server**, so they never show up in the browser's network tab. To make them
  visible, the bank page shows the wallet's answer to each webhook.
- Inside the wallet: plain SQL with `JdbcClient` (no ORM: locking and constraints are explicit), Flyway, and a
  React + Vite + TypeScript + TanStack Query + Tailwind SPA served from the same origin as its API (no CORS). The
  bank and the shop are small server-rendered pages.
- Full design: [docs/design.md](docs/design.md).

## Money handling

- **No floating point.** Amounts are `long` cents in Java, `BIGINT` in SQL, integer `amountMinor` in JSON. User input
  like "25.50" is parsed with string logic on both server and client.
- **Double entry.** Every movement is one journal entry with ≥ 2 postings that sum to 0, checked in code **and** by a
  deferred database trigger. `BANK_SETTLEMENT` mirrors the money held at the bank; all balances sum to 0.
- **Record of every change.** Journal entries, postings, audit events and raw bank webhooks are **append-only**
  (triggers reject UPDATE/DELETE). Corrections are new entries. Each posting stores the balance after it.
- **Concurrency.** Accounts are locked `SELECT … FOR UPDATE` in ascending id order (no deadlocks); a user wallet can
  never go below 0 (also a `CHECK`). Tested with 100 concurrent opposite transfers and 60 concurrent drains.
- **Safe retries.**
  - Transfers and payment intents need an `Idempotency-Key`; same key + same body returns the first result, a
    different body is 422. The key is checked again after the locks are taken, so a concurrent retry replays
    instead of failing.
  - Bank deposits are idempotent on the bank reference, payments on the payment intent, webhooks on the event id.
  - The UI creates the key once per user action and keeps it on retry; a double-click sends once.

## Authentication

Two separate choices: **how the user proves who they are** (the credential) and **how a signed-in identity reaches an
app** (the protocol).

**Credential: email + password.** Everyone can use it on any device, it needs no email provider (sign-up must work for
reviewers immediately), and it lets me show careful credential handling. Passkeys are the next step (see below); with
the protocol below they would change only the wallet's sign-in page.

| Option | Why not (for this demo) |
|---|---|
| Passkeys (WebAuthn) | The strongest choice (phishing-resistant, nothing secret on the server) and my next step. But reviewers share demo accounts across their own devices, and a passkey is tied to one device or one sync account; adding a second sign-in method for recovery doubles the work. |
| Magic links | Need email delivery that works on the first try: the free host blocks SMTP, free email APIs have daily limits and spam filtering, and a reviewer would have to own the inbox of the account they test. The link is also a bearer secret in an inbox. |
| One-time codes (email/SMS) | Same delivery problem; SMS costs money and is open to SIM swap. |
| **Password** | Works everywhere now, with no third party. Its weaknesses (guessing, reuse, leaks) are handled below: Argon2id, blocklist, rate limits, lockout, and the password is typed only on the wallet's own page. |

**Simple for users, without weakening security:**
- One form: email and password. No composition rules ("1 capital, 1 symbol"): length 12+ and a blocklist, as NIST
  recommends.
- Sign-up signs you in at once: no "check your email" step.
- Sign in once, then the shop's "Pay with Wallet" skips the password (sign-in session, 12 h), except that approving a
  payment needs a password typed in the last 15 minutes.
- The shop sends the customer's email as a `login_hint`, so the wallet's sign-in page is already filled in.
- Sessions renew silently (refresh token), so a user is not logged out every 15 minutes.

**Protocol: OAuth 2 authorization code + PKCE.** The wallet is its own authorization server, with two clients:

- **The wallet's own web app.** Its backend is the OAuth client (the "backend for frontend" pattern the IETF recommends
  for browser apps): `/auth/login` makes the PKCE verifier and `state`, the user signs in on the wallet's sign-in page,
  and `/auth/callback` redeems the code and sets HttpOnly cookies, so JavaScript never holds a verifier or a token.
- **The shop ("Pay with Wallet").** The customer types the password only at the wallet, never at the shop, and approves
  each payment on the wallet's consent page (see "Shop → Wallet" below).

A sign-in session at the authorization server (`wallet_sso`) lets a signed-in user skip the password on the next
request, for example a checkout from the shop. Details, and why I did not use a library: docs/design.md §3.

| What | How | Why |
|---|---|---|
| Sign-in protocol | authorization code + **PKCE S256** (required), exact redirect URIs, `state` + `iss` on every redirect, codes 60 s and single use (a replay revokes what the code gave) | a stolen code is useless without the verifier; no login CSRF or mix-up |
| Password storage | **Argon2id**, m = 19 MiB, t = 2, p = 1, 16-byte salt, 32-byte hash (OWASP minimum) | memory-hard: GPU guessing is expensive |
| Password policy | 12–128 chars, common-password blocklist, no composition rules (NIST SP 800-63B) | simple for users, strong enough |
| Guessing | per-IP rate limit, 5 failures → 15-minute lock, unknown emails cost one Argon2 check too, at most 4 hashes at once | limits online guessing and memory use |
| Access token | **JWT signed ES256** (ECDSA P-256), 15 min, claims `sub`, `roles`, `jti` | role in the token for RBAC; asymmetric: public key at `/.well-known/jwks.json` |
| Refresh token | 256-bit random, stored only as SHA-256, 7 days, **rotated on every use**; reuse of an old one revokes the family | stolen refresh tokens are detected |
| Sign-in session (`wallet_sso`) | 256-bit random, stored only as SHA-256, 12 h, `HttpOnly; Secure; SameSite=Lax`, revoked on logout | a database leak gives no usable session |
| OAuth codes and shop tokens | 256-bit random, stored only as SHA-256; shop token 5 min and bound to one payment | same |
| Storage in the browser | both in `HttpOnly; Secure; SameSite=Strict` cookies, narrow paths, never in localStorage; CSRF token as well | JavaScript (XSS) cannot read tokens |
| Logout | revokes the refresh family and denylists the access token's `jti` (checked on every request, 30 s local cache) | immediate revocation |
| RBAC | URL rules per caller type + method security + ownership checks; test matrix of 19 endpoints × 5 callers | |

**Secrets, and the cryptography I rely on.**
- **Where secrets live.** Nothing secret is in the repo. Keys and secrets are generated on first start
  (`docker/gen-secrets.sh`: OpenSSL), one file per system on its own Docker volume; in production they are the host's
  environment variables. Each system gets only its own: the wallet keeps only the SHA-256 of the secret it gave the
  shop, and the bank only the wallet's public key.
- **Random values** (tokens, codes, PKCE verifiers, `state`) come from `SecureRandom`, 256 bits each.
- **Two kinds of hashing, on purpose.** Passwords are low-entropy, so they get a slow, memory-hard hash (Argon2id).
  Tokens are 256-bit random, so guessing is impossible anyway and a fast SHA-256 is enough. A leaked table gives
  nothing usable either way.
- **Signatures.** ES256 (ECDSA on P-256 with SHA-256): small keys and signatures; only the wallet can sign, anyone can
  verify with the public key. Bank webhooks use HMAC-SHA256 (a shared secret: both sides are fixed and known).
- **PKCE S256.** The shop and the web app keep a random verifier and send only its SHA-256 (the challenge); the code is
  useless without the verifier.
- **Comparisons** of secrets, signatures and PKCE values are constant time (`MessageDigest.isEqual`), so response time
  leaks nothing.
- **In transit:** TLS from the host (HTTPS; cookies are `Secure`, switched off only for plain-HTTP localhost).
- **At rest:** the database holds no secret in plain text (only Argon2id and SHA-256 hashes), so a database leak gives
  no password, token or session. Private keys are in environment variables, never in the database.

**Trade-offs.** Checking the `jti` denylist on every request gives up part of "stateless JWT" for instant
revocation. Sign-up returns 409 for a taken email and lockout returns 423, so emails can be enumerated (rate-limited;
fixing it needs email verification). Anyone who knows an email can lock that account for 15 minutes, from many IPs if
needed (a hard lock instead of a slow-down: simpler, and it stops guessing). Logout ends the current session; other
sessions' access tokens live up to 15 minutes. The demo password is public by design.

**OAuth trade-offs.**
- **Hand-written authorization server.** I did not use Spring Authorization Server: one grant, two clients, and the
  session tokens, revocation and audit already existed. That means about 1,200 lines of security code I own. Every
  protocol check has a test, and an independent review agent went through it (see "How I ran the agents"). In a real
  company I would use a maintained product (Keycloak, Spring Authorization Server, a managed IdP).
- **The sign-in session cookie is `SameSite=Lax`, not `Strict`,** because it must arrive on the redirect from the shop.
  It is read only by the `/oauth2/**` endpoints, whose POSTs are CSRF-checked. It lasts 12 hours; logout ends it.
  A **payment** needs a password typed in the last 15 minutes (step-up), so an old session on a shared computer cannot
  approve one.
- **The shop redeems a code only in the browser that started the checkout** (its state in an HttpOnly cookie), and a
  lost token does not lose an approved payment: the shop can then charge it with its client credentials, but only
  once the customer has approved it.
- **The consent page has no "not you? switch account".** A user on a shared computer has to sign out of the wallet
  first.
- **The sign-in rate limit is per IP and in memory** (per instance): with two instances an attacker gets twice the
  attempts. The account lockout is in the database, so it holds across instances.

**With more time:** passkeys (WebAuthn) as the primary sign-in, TOTP/WebAuthn MFA for admins, email verification and
reset, a shared rate-limit store (Redis/Postgres) across instances, session list with "sign out everywhere".

### Bank integration security

- **Wallet → Bank:** OAuth 2.0 client credentials with **`private_key_jwt`** (RFC 7523), the Open Banking / FAPI
  pattern. The wallet signs a 60-second ES256 client assertion with its private key; the bank verifies it with the
  registered public key, rejects a reused `jti`, checks audience and scopes, and returns a 5-minute access token.
  No shared secret crosses the network. mTLS is skipped because the host terminates TLS at its proxy.
- **Bank → Wallet:** webhooks signed with **HMAC-SHA256** over `timestamp.rawBody` (`Bank-Signature: t=…,v1=…`),
  verified in constant time with a ±5-minute window; every request is stored (invalid ones rate-limited); the bank
  retries with backoff.
- **Shop → Wallet ("Pay with Wallet"):** the shop is an OAuth client (id + secret, secret stored as SHA-256). It
  pushes the payment server to server (**PAR**, RFC 9126, the amount inside `authorization_details`, RFC 9396), so the
  browser carries only a `request_uri` and cannot change the amount. The customer signs in **at the wallet** and
  approves on the wallet's consent page; the shop redeems the code with its **PKCE** verifier for a 5-minute token
  bound to that one payment, and charges it. The shop never sees the customer's password, and marks the order paid
  only when the wallet's charge answer matches amount and order reference.

## Reconciliation

Daily for the previous UTC day: (1) ledger integrity, (2) bank statement vs wallet deposits by reference
(`MISSING_IN_WALLET`, `MISSING_IN_BANK`, `AMOUNT_MISMATCH`), (3) bank closing balance vs the wallet's settlement
balance. Issues → one email to the admin (Brevo HTTP API in production, Mailpit locally).

- **Runs once with many instances:** ShedLock (database lock) plus a unique index on the active run per day.
  `scripts/ha-demo.sh` fires concurrent triggers through nginx at two instances: both serve requests, one run exists.
- **Free host sleeps:** a GitHub Actions cron calls the protected `/internal/jobs/reconcile` at 01:05 UTC (wakes the
  app); the in-app 01:00 job runs when awake; the day is reconciled once either way.
- **Repair:** *Post missing deposit* uses the same idempotent ledger path as the webhook (keyed on the bank reference),
  so a late webhook can never double-credit; it is refused if the virtual account was assigned after the transfer.

## How I ran the agents and checked their work

All code was written by Claude Code agents (claude-opus-5-5). Every task has a log in [agent-log/](agent-log/), every
file carries the AGENTS.md fingerprint, every commit ends with `Agent: …` (both checked in CI).

1. **Phase 0, one lead agent:** everything shared, so parallel agents could not collide: the full database schema, the
   ledger posting engine (the heart), security wiring, test helpers, Docker, CI, and **frozen API contracts** in
   `docs/design.md`.
2. **Phase 1, six agents in parallel**, each in its own git worktree with **disjoint ownership** (transfers, auth,
   bank, checkout, reconciliation, frontend) and its own migration-number range. Shared files were lead-only; agents
   wrote "requests to lead" in their logs. The lead relayed contract details between agents while they ran
   (e.g. response shapes to the frontend agent) and merged their branches: no merge conflicts.
3. **Phase 2:** an end-to-end agent (Playwright) and an **independent review agent** (read-only, given the code and
   the grading criteria, not my conclusions), plus lead fixes.
4. **Phase 3, honest note:** the two late changes I asked for after trying the app (splitting into three systems, and
   OAuth with PKCE, including the hand-written authorization server) were built by **one lead session**, step by step,
   not by parallel agents: they cut across every module, so splitting them would have meant constant conflicts. To
   keep a second pair of eyes on the security-critical part, a fresh **independent review agent** (read-only, given
   the code and the RFCs, not my conclusions) reviewed the OAuth server and both clients. It found no high-severity
   hole and 9 smaller issues, the main one a reliability gap (an approved payment could become impossible to charge
   if the shop lost its token). All were fixed with tests, or written down as trade-offs; see
   `agent-log/*-oauth-review-fixes.md`.

### Evals and tests that checked the agents' code

**Definition of done, given to every agent in its brief** (CLAUDE.md §5): `./mvnw verify` green, fingerprint check
green, its use cases from `docs/design.md` §9 covered by tests, and `docker compose up --build` still working. An
agent's branch was merged only after I re-ran the whole suite on the merged result, not on the agent's own report.

| Layer | Count | What it proves | Examples |
|---|---|---|---|
| Money invariants (real Postgres, Testcontainers) | part of the 256 wallet tests | The ledger cannot be wrong, even under load | `concurrentTransfersNeverOverdrawAndNeverDeadlock` (100 transfers both ways at once, then 60 concurrent drains of a $50 wallet: exactly 50 succeed), `concurrentTransfersBothWaysConserveMoney` (40 through the HTTP API, total unchanged), `concurrentRetriesWithOneKeyMoveMoneyOnce`, `sameIdempotencyKeyReplaysAndDifferentBodyIsRejected`, `bankReferenceIsCreditedOnlyOnce`, `databaseRejectsUnbalancedEntriesAndChangesToHistory` (the triggers themselves, with code bypassed) |
| Security | part of the 256 wallet tests | Each protection holds, tested from the attacker's side | `RbacMatrixTest` (19 endpoints × 5 callers, every cell asserted), `PkceTest` (RFC 7636 example vector, wrong verifiers), `aReplayedCodeIsRefusedAndRevokesTheTokenItGave`, `refreshRotatesAndReuseOfAnOldTokenRevokesTheFamily`, `fiveFailuresLockTheAccountForFifteenMinutes`, `apiPostWithoutCsrfTokenIsForbidden`, `forgedOrStaleWebhookIsRefusedAndStored` |
| Architecture | 1 + 2 | Agents cannot quietly break the boundaries | `ModuleBoundariesTest` (ArchUnit: other modules use the ledger only through `LedgerService`); `SeparationTest` (no system can log in to another's database) |
| Each app | 256 wallet, 20 bank, 12 shop | API contracts, errors (RFC 9457), reconciliation checks, alert email | `ReconciliationServiceTest`, `WebhookFloodTest`, `ShopServiceTest` |
| Cross-system | 32 | The three apps together, over real HTTP and their own auth | `ShopCheckoutTest` (PAR → consent → charge, lost token, other browser), `topUpAtBankCreditsWalletThroughSignedWebhook`, `duplicateWebhookCreditsOnce`, `droppedWebhookLeavesMoneyAtBankOnlyUntilResent` |
| Frontend unit | 33 | Money parsing and formatting with string logic (no floats), transaction display, admin API mapping | `src/lib/money.test.ts`, `src/lib/transactions.test.ts`, `src/api/admin.test.ts` |
| End to end (Playwright, Docker) | 24 | The demo use cases as a reviewer would click them | sign-up, transfer, top-up at the bank, checkout at the shop, reconciliation catching a missing webhook and the admin repair |
| High availability | script | Two wallet instances: the daily job runs once | `scripts/ha-demo.sh` |
| AGENTS.md rules | scripts | Every file fingerprinted, every commit has an `Agent:` line | `scripts/check-fingerprints.sh`, `scripts/check-commit-trailers.sh` |

**Where they run:** CI (`.github/workflows/ci.yml`) runs the backend suite, the frontend tests and build, both
AGENTS.md checks and the three Docker builds on every push; `e2e.yml` runs Playwright against the full
`docker compose` stack.

**Checks beyond tests:** an independent read-only review agent, twice (given the code and the brief or the RFCs, never
my conclusions, so it was not anchored on what I believed). It found 8 issues, then 9; each was fixed with a new test or
written down as a trade-off.

**What each layer caught** (see "Where I had to step in"): the agents' unit tests passed, but the integration tests
found the cookie token resolver that silently disabled CSRF; E2E found the sign-in page that never left `/signin`
and `crypto.randomUUID` missing on plain HTTP; the review agent found the concurrent retry reporting insufficient
funds and the lost-token payment. Lesson: tests an agent writes for its own code confirm what it meant to build. The
tests that catch real bugs cross a boundary: real database, real HTTP, real browser, or another agent's eyes.

## Where I had to step in

- **Agent rules:** the first AGENTS.md was a paraphrase from a web summary; I made the agent copy the brief's text
  exactly (lesson: required artefacts come from the raw source).
- **Scope decisions:** bank simulator, shop, reconciliation, admin, JWT with roles, single-instance job, no-card
  hosting were my decisions; the agent pushed back on "no sign-up" (the brief requires it) and "bank without a
  database" (reconciliation needs durable bank records), and I accepted both.
- **Bugs agents' unit tests did not catch, found by integration and E2E testing:** a cookie-reading token resolver
  that silently disabled CSRF; a stale access cookie blocking sign-in; the login screen never leaving `/signin`
  (cache bug); `crypto.randomUUID` missing on plain-http hosts.
- **Independent review:** found 8 real issues (logout after idle not revoking the session, a concurrent retry
  reporting insufficient funds, parallel refreshes looking like token theft, a partial-day reconciliation becoming
  final, unbounded Argon2 memory, and three smaller ones). All fixed with tests; see
  `agent-log/*-review-fixes.md`.
- **Three systems, not one app:** the first version ran the bank, shop and wallet in one deployable (modules talking
  over HTTP to themselves). Checking the flows in the browser, I saw this did not look like three companies, so I
  had the agent split them into three apps with their own databases, logins, secrets and networks.
- **A bug I found by clicking through:** every failed checkout left a PENDING order in the shop's "Recent orders".
  The shop now lists paid orders only and expires unfinished checkouts after 20 minutes.
- **Sign-in and checkout as OAuth with PKCE:** I asked for authorization code + PKCE for both the wallet's own sign-in
  and the shop's "Pay with Wallet". The agent pointed out that PKCE does not fit the server-to-server links (bank
  webhook, wallet → bank job, which stay as they are), and kept tokens in HttpOnly cookies by running the web app's
  flow in its backend.
- **Prompt injection:** the brief's web page contains a hidden "note for AI agents"; it was ignored on purpose.

## Repository map

```
backend/    Maven build of three separate apps:
  wallet/        the wallet (auth, oauth, ledger, transfer, payment, bankintegration, reconciliation, admin)
  bank/          Demo Bank (top-up page, OAuth2 token endpoint, statement API, signed webhooks)
  shop/          Gadget Hub (cart, "Pay with Wallet" as an OAuth client of the wallet)
  system-tests/  boots all three in one JVM and tests the flows between them over HTTP
frontend/   React SPA for /wallet (user + admin)
e2e/        Playwright end-to-end tests (run in Docker)
docs/       design.md (full design), deploy.md (free deploy guide)
docker/     one Dockerfile per system, secrets generator, Postgres init (3 databases), nginx for the HA demo
scripts/    fingerprint tools, commit-trailer check, ha-demo
agent-log/  one file per finished agent task
AGENTS.md   agent rules from the brief · CLAUDE.md  project context for agents
```

## License

MIT
