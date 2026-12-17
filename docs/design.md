<!-- nexxo-fp: 049b3860 -->
# Wallet platform: design (final, agreed 2026-12-17)

The API contracts (§6) and schema (§5) are frozen after Phase 0. Change them only through the lead agent.

## 1. Scope

A USD wallet with a double-entry ledger, plus two simulated outside systems so the wallet can be used end to end.
The three are **separate systems** (in the story: three companies), each its own app, URL, database and secrets:

| System | Local URL | Who uses it | What it does |
|---|---|---|---|
| Wallet user site | http://localhost:8080/wallet/ | USER | sign-in / consent pages (OAuth), balance, top up (link to the bank's site), send money, activity |
| Wallet admin site | http://localhost:8080/wallet/admin | ADMIN | reconciliation dashboard, transaction investigation |
| Bank simulator ("Demo Bank") | http://localhost:8090/ | customer | one amount field + button: top up a wallet virtual account; chaos switches; shows what the wallet answered to each webhook |
| Shop ("Gadget Hub") | http://localhost:8070/ | customer | seeded cart, "Pay with Wallet" checkout only |

**Must:** minimal sign-up + seeded accounts; JWT with roles, logout revocation, RBAC; P2P transfers; history; bank top-up
via signed webhook; sign-in and "Pay with Wallet" as OAuth 2 authorization code + PKCE (the wallet is the
authorization server); daily reconciliation job (single instance) with
email alert; admin dashboards; idempotency everywhere money moves; audit trail; one-command Docker run; free deploy.

**Stretch:** seller payout wallet → bank; refunds; shop webhooks; live 2-instance demo on the host.

**Out (README "with more time"):** passkeys/MFA, email verification + password reset, multi-currency/FX, real bank rails,
KYC/AML limits, mTLS (FAPI), admin 4-eyes approval for adjustments.

## 2. Architecture

Three Spring Boot apps (Java 25, Spring Boot 4.1.3), three Maven modules in one repo, deployed separately:

```
 browser ──► Wallet :8080 (API + React SPA)     Bank :8090 (Thymeleaf + API)     Shop :8070 (Thymeleaf)
               │  db: wallet (login wallet)        │  db: bank (login bank)          │  db: shop (login shop)
               │                                   │                                 │
               │◄── POST /api/webhooks/bank ───────┤  HMAC-SHA256 signature          │
               ├── POST /oauth/token, GET /api/v1/…►  OAuth2 client credentials,     │
               │                                      private_key_jwt                │
               │◄── POST /oauth2/par, /oauth2/token ─────────────────────────────────┤  OAuth client (id + secret),
               │◄── POST /api/merchant/v1/charges ───────────────────────────────────┤  code + PKCE, Bearer token
               │                                                                     │
 browser ──► shop "Pay with Wallet" ──► wallet /oauth2/authorize → sign in → consent ──► shop /return?code&state
```

- The systems share **no code and no database**: module `wallet` (`com.walletdemo`), `bank` (`com.demobank`) and
  `shop` (`com.gadgethub`) depend only on libraries, never on each other (the compiler enforces it). They talk only
  over HTTP with their own authentication, through configured URLs. Inside Docker the URLs are container names on
  separate networks (`wallet-bank`, `wallet-shop`; the bank and the shop share none); in production, public HTTPS URLs.
- Each system holds **only its own secrets** (`docker/gen-secrets.sh` writes one file per system): the bank knows the
  wallet only by its public key and the shared webhook secret; the wallet stores only the SHA-256 of the OAuth client
  secret it issued to the shop.
- Each system has its **own database and login**; no login can connect to another system's database
  (`docker/postgres-init.sql`, the same in `system-tests`).
- Wallet packages: `shared` (errors, money, security utils), `auth` (credentials, sessions, logout), `oauth`
  (authorization server: authorize, PAR, token, sign-in / consent API; the web app's BFF login), `ledger`, `transfer`,
  `payment` (payment intents, merchant charge API), `bankintegration` (webhook receiver, bank API client), `reconciliation` (job,
  alerts), `admin` (admin APIs). ArchUnit keeps the ledger independent of the modules that use it.
- Tests: each module has its own tests; module `system-tests` boots the three apps in one JVM (three Spring contexts,
  three databases, real HTTP between them) for the cross-system flows; Playwright drives the three containers.
- Locally the three run on `localhost` with different ports. Browsers share cookies by host, not port, so the bank and
  the shop use their own CSRF cookie names; deployed on different domains, cookies are fully separate.

### Docker (one command)

`docker compose up --build` starts:

| Service | Image | Port | Purpose |
|---|---|---|---|
| `secrets` | alpine + openssl (one-shot) | – | generates dev keys/secrets, one volume per system (`wallet-secrets`, `bank-secrets`, `shop-secrets`) |
| `postgres` | postgres:17 | 5432 | databases `wallet`, `bank`, `shop`, one login each |
| `mailpit` | axllent/mailpit | 8025 (UI) | catches the wallet's alert emails locally |
| `wallet` | `docker/wallet.Dockerfile` | 8080 | wallet API + SPA: http://localhost:8080 |
| `bank` | `docker/bank.Dockerfile` | 8090 | Demo Bank: http://localhost:8090 |
| `shop` | `docker/shop.Dockerfile` | 8070 | Gadget Hub: http://localhost:8070 |

`docker compose --profile ha up --build` adds `wallet2` + `lb` (nginx, port 8088) to show the reconciliation job runs on
only one wallet instance. The Dockerfiles are multi-stage (node → frontend build for the wallet, maven → jar, JRE
runtime), so the host needs only Docker.

## 3. Authentication and authorization

### OAuth 2: authorization code + PKCE (sign-in and "Pay with Wallet")

The wallet is an **OAuth 2 authorization server** (`oauth` package, RFC 6749 + the OAuth 2.1 / Security BCP rules).
Two clients use the authorization code flow, both with **PKCE S256 required** (RFC 7636): the client keeps a random
`code_verifier`, sends `code_challenge = BASE64URL(SHA-256(verifier))` with the request and the verifier with the code,
so a stolen code is useless. Codes: 256-bit, stored as SHA-256, valid 60 s, single use; a code presented twice revokes
the tokens issued from it. Redirect URIs match exactly; every redirect back carries `state` and `iss` (RFC 9207).
Metadata: `/.well-known/oauth-authorization-server` (RFC 8414).

| Client | Kind | How it gets the code | What the code buys |
|---|---|---|---|
| `wallet-web` (the React app) | first party, no secret; its **backend** is the client ("backend for frontend") | `GET /auth/login` makes `state` + verifier, keeps them in an HttpOnly cookie (`wallet_login`, Path `/auth/callback`, 10 min) and redirects to `/oauth2/authorize`; no consent screen (first party) | `GET /auth/callback` checks `state`, redeems the code **in-process** with the verifier, sets the session cookies below. Its codes cannot be redeemed at `/oauth2/token`. JavaScript never sees a code verifier or a token |
| `gadgethub` (the shop's server) | merchant, confidential (client id + secret, `client_secret_basic`) | **Pushed authorization request** (RFC 9126): `POST /oauth2/par` with the payment as `authorization_details` (RFC 9396, `type: payment`, amount, currency, order ref) + `Idempotency-Key`; the browser only carries `request_uri`, so it cannot change the amount. Front-channel requests are refused for merchants | `POST /oauth2/token` (code + verifier + secret) → opaque access token `wat_…`, 5 min, scope `payment`, bound to that one payment; `POST /api/merchant/v1/charges` moves the money (idempotent) |

**Sign-in session at the authorization server:** cookie `wallet_sso` (256-bit, SHA-256 in `sso_sessions`, 12 h,
HttpOnly, SameSite=Lax so it arrives on the top-level redirect from a shop). With it, `/oauth2/authorize` skips the
password: `wallet-web` gets its code at once, a merchant request goes to the consent page. Logout revokes it too.
**A payment needs a recent sign-in:** if the password was typed more than 15 minutes ago (`SsoSessions.PAYMENT_REAUTH`,
the idea of OIDC `max_age`), a merchant request goes to the sign-in page first, and *Approve* answers 401
`reauthentication-required` (the consent page then offers "Sign in again").
The sign-in, sign-up and consent pages are routes of the React app (`/wallet/signin?req=`, `/wallet/signup?req=`,
`/wallet/consent?req=`) calling `/oauth2/login`, `/oauth2/signup`, `/oauth2/requests/{id}[/approve|/deny]` (JSON,
CSRF-checked); each call continues one authorization request and answers `{redirectUrl}`.

**Consent and money:** approving checks the payment can go through (not expired, not the seller's own shop, balance
covers it; else 422 with a top-up link) and issues the code; **no money moves until the shop charges** with its token.

**Reliability and client-side checks** (from the independent review, agent-log `*-oauth-review-fixes.md`):
- PAR answers `payment_id`; the shop stores it with the order at checkout. Burning a code and storing its token commit
  in one transaction. If the shop still loses its token (a timed-out token response, or its own second return
  presented the code again and revoked it), the customer's approval stands: `POST /api/merchant/v1/payment-intents/{id}/charge`
  with the client credentials charges an **APPROVED** payment of that merchant (409 `payment-not-approved` otherwise,
  404 for another merchant's payment). Charges are idempotent, so two returns at once still charge once.
- A PAR replay must repeat the same amount, order, `state` and `code_challenge` (else 400 `invalid_request`); PAR
  validation errors are OAuth errors (`invalid_request` / `invalid_authorization_details`); a body `client_id` that is
  not the authenticated client is refused.
- Both clients check `iss` (RFC 9207). The web callback checks `returnTo` again (its cookie is not signed). The shop
  keeps each checkout's `state` in an HttpOnly cookie (`gadgethub_checkout`, Path `/return`) and redeems a code only
  in the browser that checked out (RFC 9700 §4.7): a victim sent the link to someone else's checkout pays nothing.
- `/oauth2/authorize` is rate-limited per IP (120/min, each call writes a row); expired requests and merchant tokens
  are deleted a day after they expire.

Why not a library (Spring Authorization Server): the flows needed are narrow (one grant, two clients), the session
tokens, revocation and audit already exist, and `authorization_details` would need custom code anyway. The protocol
checks are small and each has a test (`WebSignInFlowTest`, `PaymentAuthorizationTest`, `ShopCheckoutTest`).

### Wallet users (browser)
- Passwords: **Argon2id** (Spring Security `Argon2PasswordEncoder`, m=19 MiB, t=2, p=1, 16-byte salt, 32-byte hash).
  Policy: 12–128 chars, rejects common passwords, no composition rules (NIST SP 800-63B). Generic login error; 5 failures →
  15-minute lock; per-IP rate limit.
- **Access token:** JWT signed **ES256** (ECDSA P-256), 15 minutes, claims `iss`, `sub` (user id), `roles` (`["USER"]` or
  `["ADMIN"]`), `jti`, `iat`, `exp`. Public key at `/.well-known/jwks.json`.
- **Refresh token:** 256-bit random, opaque, stored as SHA-256 hash, 7 days, **rotated on every use**; reuse of a rotated
  token revokes the whole family.
- Both in cookies: `HttpOnly; Secure; SameSite=Strict; Path` scoped (access: `/api`, refresh: `/api/auth`). Never in
  localStorage. CSRF token (`XSRF-TOKEN` cookie → `X-XSRF-TOKEN` header) as defense in depth.
- **Logout:** deletes the refresh token family and inserts the access token's `jti` into `revoked_tokens` (until `exp`).
  Every request checks `jti` (Caffeine cache, 30 s, in front of the table). Trade-off documented: instant revocation costs a
  lookup per request.

### RBAC (URL rules + `@PreAuthorize` + ownership checks)

| Caller | Credential | Allowed |
|---|---|---|
| anyone | – | wallet `/`, `/wallet/**` static, `GET /api/config`, `POST /api/auth/refresh`, `/auth/login`, `/auth/callback`, `/oauth2/authorize`, `/oauth2/login`, `/oauth2/signup`, `/.well-known/{jwks.json,oauth-authorization-server}`, `/actuator/health` |
| signed in at the authorization server | `wallet_sso` cookie | `/oauth2/requests/{id}` + `/approve`, `/deny` (consent) |
| USER | JWT cookie | `/api/me`, `/api/auth/logout`, `/api/wallet`, `/api/transfers`, `/api/recipients`, `/api/transactions/**` (own only) |
| ADMIN | JWT cookie | `/api/me`, `/api/auth/logout`, `/api/admin/**`. **No money-moving endpoints** (separation of duties) except the audited "post missing deposit" |
| Merchant (shop backend) | client id + secret (HTTP Basic; SHA-256 of the secret in DB) | `/oauth2/par`, `/oauth2/token`, `GET /api/merchant/v1/payment-intents/{id}`, `POST …/{id}/charge` (approved payments only) |
| Merchant with a customer's approval | `Authorization: Bearer wat_…` (scope `payment`, one payment) | `POST /api/merchant/v1/charges` |
| Bank | HMAC signature | `POST /api/webhooks/bank` |
| Scheduler (GitHub Actions) | `Authorization: Bearer <cron token>` | `POST /internal/jobs/reconcile` |

A parameterised test checks every (caller × endpoint) pair: 401 / 403 / 2xx.

### Wallet → Bank (wallet as API client)
**OAuth 2.0 client credentials grant with `private_key_jwt` client authentication** (RFC 6749 §4.4, RFC 7523; the
FAPI 2.0 / Open Banking pattern without mTLS):
1. Wallet signs a client assertion JWT (ES256, `iss`=`sub`=client id, `aud`=bank token URL, `jti`, `exp` ≤ 60 s) with its private key.
2. `POST <bank>/oauth/token` `grant_type=client_credentials&scope=statements:read&client_assertion_type=urn:ietf:params:oauth:client-assertion-type:jwt-bearer&client_assertion=...`
3. Bank verifies the signature with the wallet's registered public key, rejects a reused `jti`, and returns an access token
   (JWT signed by the bank, 5 minutes, `scope`).
4. Wallet calls `GET <bank>/api/v1/accounts/{pooledAccount}/statement?date=YYYY-MM-DD` with `Authorization: Bearer`.
No shared secret crosses the network. mTLS is skipped because the host terminates TLS at its proxy (README).

### Bank → Wallet (webhooks)
HMAC-SHA256 over `timestamp + "." + rawBody`, header `Bank-Signature: t=<unix>,v1=<hex>`. The wallet compares in
constant time, accepts only timestamps within ±5 min, stores the raw event, ignores duplicate `eventId`, and answers 2xx.
The bank retries 3× with backoff (1 s, 5 s, 25 s; up to 4 attempts). Event id = `evt_<reference>` (a
duplicate or resend carries the same id). A webhook for an unknown VA is stored and answered 202 without crediting
(reconciliation reports it as MISSING_IN_WALLET). Events with a bad signature are stored with `event_id` NULL and
`signature_valid = false`, so a forger cannot use up a real event id; the endpoint should be rate-limited.

## 4. Money flows (double entry, signed cents, every entry sums to 0)

Sign convention: negative = money leaves the account, positive = money enters.
`BANK_SETTLEMENT` mirrors the wallet's pooled account at the bank: `-balance(BANK_SETTLEMENT)` = money the bank holds
for wallet users = sum of all user wallets.

| Event | Journal type | Postings |
|---|---|---|
| Bank top-up (webhook or admin "post missing deposit") | `BANK_DEPOSIT` (`external_ref` = bank reference, UNIQUE) | BANK_SETTLEMENT −X, user +X |
| P2P send | `TRANSFER` (idempotency key) | sender −X, recipient +X |
| Shop checkout | `PAYMENT` (`payment_intent_id` UNIQUE) | customer −X, seller +X |
| Correction | `ADJUSTMENT` (admin, audited) | reversing lines |

Locking: `SELECT … FOR UPDATE` on the involved accounts in ascending id order, in the same transaction as postings and
balance updates. User wallets `CHECK (balance_minor >= 0)`. `journal_entries`, `postings`, `audit_events`,
`bank_webhook_events` are append-only (triggers). Deferred constraint trigger: postings of a journal entry sum to 0.

Idempotency: `Idempotency-Key` (UUID) required on `POST /api/transfers` and `POST /oauth2/par` (creates the payment intent);
`UNIQUE (initiated_by, idempotency_key)` + `request_hash`; same key + same body → same response; other body → 422.
Deposits are idempotent on bank reference, payments on payment intent id.

## 5. Database

### Schema `wallet`

| Table | Columns (main) |
|---|---|
| `users` | id uuid PK, email UNIQUE (lower-case), display_name, password_hash, role (`USER`/`ADMIN`), failed_login_count, locked_until, created_at |
| `accounts` | id uuid PK, user_id FK null, type (`USER_WALLET`/`BANK_SETTLEMENT`), code UNIQUE null, va_number UNIQUE null (bank virtual account, users only), currency `USD`, balance_minor bigint, version, created_at |
| `journal_entries` | id uuid PK, type, initiated_by FK null, idempotency_key uuid null, request_hash char(64) null, external_ref UNIQUE null, payment_intent_id UNIQUE null, memo, created_at; UNIQUE(initiated_by, idempotency_key) |
| `postings` | id bigserial PK, journal_entry_id FK, account_id FK, amount_minor bigint ≠ 0, currency, balance_after_minor, created_at |
| `refresh_tokens` | id uuid PK, user_id, family_id, token_hash char(64) UNIQUE, expires_at, rotated_at null, revoked_at null, created_at |
| `revoked_tokens` | jti PK, user_id, expires_at, revoked_at |
| `merchants` | id uuid PK, name, seller_user_id FK, client_id UNIQUE, client_secret_hash char(64) UNIQUE, redirect_uri, allowed_return_url_prefix, created_at (each merchant is an OAuth client) |
| `oauth_requests` | id uuid PK, client_id, redirect_uri, scope, state, code_challenge, payment_intent_id UNIQUE null, status (`PENDING`/`APPROVED`/`DENIED`), user_id null, code_hash UNIQUE null, code_expires_at, code_used_at, expires_at, created_at |
| `oauth_access_tokens` | token_hash PK, request_id FK, expires_at, revoked_at null, created_at (merchant tokens, one payment each) |
| `sso_sessions` | token_hash PK, user_id FK, expires_at, revoked_at null, created_at (authorization server sign-in session) |
| `payment_intents` | id uuid PK, merchant_id FK, order_ref, amount_minor, currency, status (`CREATED`/`SUCCEEDED`/`EXPIRED`), return_url, idempotency_key, request_hash, customer_user_id null, journal_entry_id null, expires_at, created_at, updated_at; UNIQUE(merchant_id, idempotency_key) |
| `bank_webhook_events` | id bigserial, event_id UNIQUE, type, bank_reference, va_number, amount_minor, raw_body text, signature_valid bool, received_at, journal_entry_id null |
| `reconciliation_runs` | id uuid PK, business_date UNIQUE, trigger (`SCHEDULED`/`EXTERNAL`/`MANUAL`), status (`RUNNING`/`CLEAN`/`ISSUES`/`FAILED`), started_at, finished_at, matched_count, issue_count, ledger_ok bool, balance_ok bool, error null |
| `reconciliation_items` | id bigserial, run_id FK, kind (`MISSING_IN_WALLET`/`MISSING_IN_BANK`/`AMOUNT_MISMATCH`/`LEDGER_IMBALANCE`/`BALANCE_MISMATCH`), bank_reference null, journal_entry_id null, bank_amount_minor null, wallet_amount_minor null, status (`OPEN`/`RESOLVED`), resolution_note null, resolved_by null, resolved_at null |
| `audit_events` | id bigserial, actor_user_id null, actor_type (`USER`/`ADMIN`/`MERCHANT`/`BANK`/`SYSTEM`), type, ip, user_agent, details jsonb, created_at |
| `shedlock` | name PK, lock_until, locked_at, locked_by |

Re-running reconciliation for the same date = new attempt: on MANUAL re-run the old run row is kept and marked superseded
(implementation detail for the reconciliation agent: `UNIQUE (business_date) WHERE superseded = false`).

### Schema `bank`
| Table | Columns |
|---|---|
| `customers` | id, name, wallet_va (saved payee); seeded Alice, Bob, Sam: the "Signed in as" demo customers |
| `transfers` | id uuid PK, reference UNIQUE (`BNK-20261217-000123`), va_number, amount_minor, direction (`IN`), created_at, webhook_status (`PENDING`/`DELIVERED`/`FAILED`/`SUPPRESSED`), webhook_attempts, chaos (`NONE`/`DROP`/`DUPLICATE`), webhook_last_answer, customer_id null |
| `used_client_assertions` | jti PK, expires_at (replay protection for private_key_jwt) |

The pooled account balance = sum of transfers. Bank API clients (wallet client id + public key) come from configuration.

### Schema `shop`
| Table | Columns |
|---|---|
| `products` | id, sku, name, price_minor, image_url |
| `cart_items` | id, product_id, quantity (the one seeded cart) |
| `orders` | id uuid, order_ref UNIQUE, total_minor, status (`PENDING`/`PAID`/`EXPIRED`), wallet_payment_id, oauth_state UNIQUE, code_verifier, customer_id null, created_at, paid_at |
| `customers` | id, name; seeded Alice, Bob: the "Shopping as" demo customers |

### Seed data (Flyway)
| Who | Email | Role | Wallet | Notes |
|---|---|---|---|---|
| Admin | admin@demo.local | ADMIN | – | |
| Alice | alice@demo.local | USER | $100.00, VA 9704000000000001 | customer |
| Bob | bob@demo.local | USER | $100.00, VA 9704000000000002 | customer |
| Seller | seller@demo.local | USER | $0.00, VA 9704000000000003 | owner of merchant "Gadget Hub" |

Demo password for all: shown in the README (public demo; README says so). The $100 balances are seeded as
`BANK_DEPOSIT` journal entries **with matching `bank.transfers` rows** (yesterday's date), so the first run is clean.
Shop: 3 products: headphones $59.99 ×1, USB-C cable $9.50 ×2, phone case $19.01 ×1 → cart total **$98.00**
(below $100, so Alice can pay right away; a second checkout needs a bank top-up first: good demo of that flow).

Example ledger after: Alice pays the shop $98.00, then tops up $50 at the bank:

| entry | type | postings |
|---|---|---|
| seed-1 | BANK_DEPOSIT BNK-…-000001 | BANK_SETTLEMENT −10000, Alice +10000 |
| seed-2 | BANK_DEPOSIT BNK-…-000002 | BANK_SETTLEMENT −10000, Bob +10000 |
| e3 | PAYMENT (intent pi_…) | Alice −9800, Seller +9800 |
| e4 | BANK_DEPOSIT BNK-…-000003 | BANK_SETTLEMENT −5000, Alice +5000 |

Balances: Alice 7200, Bob 10000, Seller 9800, BANK_SETTLEMENT −27000 → sum 0; bank pooled account = 27000 ✓.

## 6. API contracts

Errors: RFC 9457 `application/problem+json` (`type`, `title`, `status`, `detail`, `errors[]`). Money = integer `amountMinor`.

**Wallet user API**
| Method & path | Body / query | Response |
|---|---|---|
| GET /auth/login?returnTo=/wallet/… | browser | 302 to `/oauth2/authorize` (PKCE S256, state), sets `wallet_login` |
| GET /auth/callback?code&state | browser | 302 to `returnTo` + session cookies; bad state → `/wallet/signin?error=login_expired` |
| POST /api/auth/refresh | (refresh cookie) | 204 + new cookies; 401 |
| POST /api/auth/logout | | 204, cookies cleared; revokes the refresh family (by cookie) and the access token if still valid; works without a valid access token (CSRF still required) |
| GET /api/me | | `{id, email, displayName, role}` |
| GET /api/wallet | | `{accountId, vaNumber, currency, balanceMinor}` |
| GET /api/recipients?email= | | `{displayName, emailMasked}` / 404 |
| POST /api/transfers | `{recipientEmail, amountMinor, memo?}` + Idempotency-Key | 201 `{transaction}` / replay 200 / 422 |
| GET /api/transactions?cursor=&limit=20 | | `{items:[{id,type,direction,amountMinor,counterparty,memo,balanceAfterMinor,createdAt}], nextCursor}` |
| GET /api/transactions/{id} | | item + `postings[]` (only if caller is a party) |
| GET /api/config | public | `{bankUrl}`: the bank's website for *Top up at bank* links (differs locally and on the host) |

**Authorization server** (`/oauth2/**`; JSON calls from the wallet's own pages are CSRF-checked)
| Method & path | Body / query | Response |
|---|---|---|
| GET /oauth2/authorize | `client_id` + `request_uri` (merchants), or `response_type=code, redirect_uri, scope, state, code_challenge, code_challenge_method=S256` (wallet-web) | 302: signed in → code (wallet-web) or `/wallet/consent?req=`; else `/wallet/signin?req=`; bad client/redirect → 400 page; other errors → `redirect_uri?error=…&state&iss` |
| POST /oauth2/login | `{requestId, email, password}` | 200 `{redirectUrl}` + `wallet_sso`; 400 request closed; 401 generic; 423 account-locked (5 failures, 15 min); 429 |
| POST /oauth2/signup | `{requestId, email, displayName, password}` | 201 `{redirectUrl}` + `wallet_sso` (role USER, wallet + VA created); 400 validation; 409 email-taken; 429 |
| GET /oauth2/requests/{id} | `wallet_sso` | `{clientName, signedInAs, payment:{merchantName, amountMinor, orderRef, status}, balanceMinor, vaNumber, expiresAt}`; 401 |
| GET /oauth2/requests/{id}/login-hint | public (the sign-in page is before sign-in) | `{loginHint}`: the email the client suggested, pre-filled on the sign-in page; absent if none |
| POST /oauth2/requests/{id}/approve | `wallet_sso` | 200 `{redirectUrl}` (shop `/return?code&state&iss`); 422 insufficient-funds / payment-expired / cannot-pay-own-merchant; 400 closed |
| POST /oauth2/requests/{id}/deny | `wallet_sso` | 200 `{redirectUrl}` (`?error=access_denied&state&iss`) |
| POST /oauth2/par | form, client auth, `Idempotency-Key`: `response_type=code, redirect_uri, scope=payment, state, code_challenge, code_challenge_method=S256, authorization_details=[{type:"payment", amount_minor, currency, order_ref}]`, optional `login_hint` (an email, OIDC-style; anything else is ignored) | 201 `{request_uri, expires_in, payment_id}`; replay with the same parameters → same; 400 `{error}`; 401 invalid_client |
| POST /oauth2/token | form, client auth: `grant_type=authorization_code, code, redirect_uri, code_verifier` | 200 `{access_token, token_type:"Bearer", expires_in:300, scope, authorization_details:[{payment_id, amount_minor, currency, order_ref}]}`, `no-store`; 400 invalid_grant |

**Merchant API**
| POST /api/merchant/v1/charges | `Bearer wat_…` | 200 `{id, status:"SUCCEEDED", amountMinor, currency, orderRef}`; repeat → same; 422 insufficient-funds / payment-expired |
|---|---|---|
| GET /api/merchant/v1/payment-intents/{id} | client id + secret (Basic) | `{id, status, amountMinor, currency, orderRef}` |
| POST /api/merchant/v1/payment-intents/{id}/charge | client id + secret (Basic) | recovery when the token was lost: 200 like `/charges` for a payment the customer approved; 409 payment-not-approved; 404 not this merchant's |

**Bank → wallet webhook:** `POST /api/webhooks/bank`, body
`{eventId, type:"deposit.completed", reference, vaNumber, amountMinor, currency, occurredAt}`.

**Bank API** (the bank's own origin, e.g. http://localhost:8090)
| POST /oauth/token | client credentials + private_key_jwt | `{access_token, token_type:"Bearer", expires_in:300, scope}` |
|---|---|---|
| GET /api/v1/accounts/{pooled}/statement?date= | Bearer, scope `statements:read` | `{date, openingMinor, closingMinor, entries:[{reference, vaNumber, amountMinor, createdAt}]}` |
| POST /topups (form from bank page) | `va`, `amount` (string "50.00"), `chaos` | redirect back with result message |
| POST /topups/{reference}/resend-webhook | | re-sends the webhook (demo of duplicate safety / repair) |

**Admin API** (ADMIN)
| GET /api/admin/reconciliation/summary | | last run, open issues, ledger_ok, balance_ok |
|---|---|---|
| GET /api/admin/reconciliation/runs?cursor= | | runs list |
| GET /api/admin/reconciliation/runs/{id} | | run + items |
| POST /api/admin/reconciliation/runs | `{businessDate}` | 202, runs now (single-instance lock) |
| POST /api/admin/reconciliation/items/{id}/resolve | `{action: "POST_MISSING_DEPOSIT" \| "MARK_RESOLVED", note}` | 200 |
| GET /api/admin/transactions/search?q=&from=&to=&amountMinor= | | matches (journal entries, payment intents, bank refs) |
| GET /api/admin/transactions/{id}/timeline | | entry, postings, idempotency, webhook event (raw, signature_valid), payment intent, audit events, recon items |

**Internal:** `POST /internal/jobs/reconcile` (cron token) → runs for yesterday UTC.

## 7. Reconciliation job

- Triggers: `@Scheduled(cron = "0 0 1 * * *", zone = "UTC")` + **GitHub Actions cron 01:05 UTC** calling `/internal/jobs/reconcile`
  (wakes a sleeping free host) + admin "Run now". All go through the same service.
- Single instance: **ShedLock** (JDBC, `lockAtMostFor=10m`) + `UNIQUE(business_date) WHERE NOT superseded`.
- Checks for business date D (UTC): (1) ledger integrity: every entry sums to 0, each balance = sum of postings, total = 0;
  (2) bank statement for D (via OAuth client) vs wallet `BANK_DEPOSIT` entries for D, matched by reference →
  MISSING_IN_WALLET / MISSING_IN_BANK / AMOUNT_MISMATCH; (3) bank closing balance = −balance(BANK_SETTLEMENT).
- Issues → one email per run to `APP_ADMIN_ALERT_EMAIL` (Brevo HTTP API in production; SMTP to Mailpit locally), with counts and
  a link to `/wallet/admin/reconciliation/runs/{id}`. Sending failures are logged and never fail the run.

## 8. UX

**Bank (http://localhost:8090/):** "Demo Bank". *Signed in as* dropdown (Guest or a seeded bank customer, instead of a
login; remembered in an HttpOnly cookie): a customer's saved payee (their wallet VA) pre-fills the form and the table
shows only their transfers. Field *Virtual account* (pre-filled from `?va=`), field *Amount (USD)*, button *Top up*.
Collapsed "Simulate problems": radio None / Don't send webhook / Send webhook twice. Below: last 10 transfers with webhook
status and a *Resend webhook* button.

**Shop (http://localhost:8070/):** "Gadget Hub". *Shopping as* dropdown (Guest or a seeded shop customer, instead of a
login): orders are recorded per customer and *Recent orders* shows only theirs; paying still signs in at the wallet. The
shop sends the customer's email as `login_hint` in its pushed request, so the wallet's sign-in page pre-fills it; any
wallet account can still sign in (the shop's customer and the wallet account belong to different companies). Cart table (seeded), total, button *Pay with Wallet* (→ the wallet's
sign-in if needed, then its consent page). Return page: "Order paid ✓", "Payment cancelled", "Not enough money in your
wallet" or "Payment not completed". *Recent orders* lists paid orders only: each click on *Pay with Wallet* opens a PENDING order,
and a failed or cancelled payment leaves it open (the customer may top up and pay the same link). PENDING orders older
than 20 minutes (payment link TTL 15 min + margin) become EXPIRED when the shop page loads; the return page still turns
an EXPIRED order PAID if the wallet says the payment succeeded.

**Wallet user `/wallet`:** Sign in / Sign up (the authorization server's pages, reached through `/auth/login`) → Dashboard (balance, VA number, *Top up at bank* → the bank's site `?va=…`, *Send*,
recent activity) → Send (email shows name → amount → memo → Review → Confirm → Receipt) → Activity → Transaction detail
(with ledger lines). Consent page `/wallet/consent?req=` (who asks, amount, order, balance, top-up link when short,
*Approve $X* / *Cancel*) → back to the shop, which charges.

**Wallet admin `/wallet/admin`:** Reconciliation dashboard (tiles, runs table, *Run now*), run detail (items, resolve
actions with note), Transaction investigation (search box + filters → result list → timeline view).

Sign-in sends ADMIN to `/wallet/admin`, USER to `/wallet`. The SPA hides what a role cannot use; the API enforces it.

## 9. Demo use cases (each = automated test; most also Playwright E2E)

1. Sign up a new user; sign in as user / admin, landing by role.
2. Logout revokes: the old access token → 401; a rotated refresh token reused → family revoked.
3. Top up at the bank → webhook → wallet balance updates.
4. Send money to another user.
5. Rejected transfer: insufficient funds, unknown recipient, self, bad amount.
6. Safe retry: same Idempotency-Key / double click → one movement; duplicate webhook → one deposit.
7. Shop checkout → wallet sign-in (if needed) → consent → Approve → shop redeems the code (PKCE) and charges → paid.
8. Seller sees the income.
9. History + detail with ledger lines.
10. RBAC matrix: USER on admin API → 403, no token → 401, merchant key on user API → 401.
11. Bank "don't send webhook" → reconciliation finds MISSING_IN_WALLET → email in Mailpit.
12. Admin investigates (timeline) and posts the missing deposit; re-run is clean.
13. Two instances (`--profile ha`): the job runs once.
