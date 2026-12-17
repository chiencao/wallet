<!-- nexxo-fp: d5b34a3f -->
# Deploy (free, no credit card)

Three Render web services (wallet, bank, shop; Docker) + Neon (Postgres: three databases, three logins) + Brevo
(alert email over HTTPS) + GitHub Actions (daily trigger). The three systems are deployed like three companies:
separate services, URLs, databases, logins and secrets. They call each other only over public HTTPS, with their own
authentication (bank webhook: HMAC signature; wallet to bank: OAuth2 `private_key_jwt`; shop to wallet: OAuth client id + secret, authorization code + PKCE).
Free-tier facts checked in December 2026; re-check when you sign up.

| Piece | Free tier | Note |
|---|---|---|
| Render web service (x3) | 512 MB RAM, 0.1 CPU each, sleeps after 15 min idle; 750 instance hours/month per workspace | the first request after sleep takes about 1 min (cold start). A sleeping service called by another one wakes up too: the clients wait up to 75 s |
| Neon Postgres | 1 GB, does not expire | one project, three databases and three roles |
| Brevo | 300 emails/day, HTTP API | Render free blocks outbound SMTP (25/465/587), so the wallet uses Brevo's HTTPS API |
| GitHub Actions cron | free for public repos | wakes the wallet at 01:05 UTC; its reconciliation wakes the bank |

## 1. Secrets

```bash
bash docker/gen-secrets.sh      # prints three sets: ### wallet, ### bank, ### shop
```
Keep the output private (password manager). Each set goes to its own service in step 3, and only there: the bank
gets the wallet's *public* client key, and the wallet gets only the *hash* of the shop's OAuth client secret.

## 2. Neon

1. Sign up at https://console.neon.tech/signup and create a project (region: AWS US East, close to Render Virginia/Ohio).
2. *Roles*: create three roles `wallet`, `bank`, `shop` (Neon generates their passwords).
3. *Databases*: create `wallet` owned by `wallet`, `bank` owned by `bank`, `shop` owned by `shop`.
4. *SQL Editor*: run `REVOKE ALL ON DATABASE wallet FROM PUBLIC;` and the same for `bank` and `shop`, so no login can
   open another system's database (as `docker/postgres-init.sql` does locally).
5. Each service gets its own JDBC URL and login, from *Connection details* with that database and role selected:
   `DB_URL=jdbc:postgresql://<host>/<database>?sslmode=require`, `DB_USERNAME=<role>`, `DB_PASSWORD=<password>`.
   Use the **direct** (non-pooler) host: Flyway migrations need a normal session.
6. Nothing else: each app creates its schema and seed data on first start.

## 3. Render

1. Sign up at https://dashboard.render.com/register with GitHub; make sure the repo is public (the brief requires it).
2. *New → Blueprint* → pick this repo → Render reads `render.yaml`.
3. Render creates `nexxo-wallet`, `nexxo-bank` and `nexxo-shop`, with URLs `https://<name>.onrender.com` shown on each
   service page (if a name is taken, Render adds a suffix). Fill each service's `sync: false` variables:
   - its own Neon database and login (step 2) and its own set of secrets (step 1);
   - the URLs:
     - wallet: `APP_BASE_URL` (itself), `APP_BANK_API_URL` and `APP_BANK_PUBLIC_URL` (the bank URL),
       `APP_SHOP_RETURN_URL_PREFIX` (the shop URL + `/`);
     - bank: `BANK_BASE_URL` (itself), `BANK_WALLET_WEBHOOK_URL` (the wallet URL + `/api/webhooks/bank`);
     - shop: `SHOP_BASE_URL` (itself), `SHOP_WALLET_API_URL` and `SHOP_WALLET_PUBLIC_URL` (both the wallet URL);
   - the wallet's Brevo values (step 4).
4. Deploy. Health check: `/actuator/health/readiness` on each service. Open the three URLs: wallet, bank, shop.

Note: the seeded merchant's allowed return URL prefix (`APP_SHOP_RETURN_URL_PREFIX`) is stored in the wallet
database on its first start. Set it before the first successful start (or reset the wallet database).

## 4. Brevo (alert email)

1. Sign up at https://www.brevo.com (free plan), verify a sender address (*Senders, domains & dedicated IPs*).
2. *SMTP & API → API keys* → create a key.
3. In the wallet service: `APP_BREVO_API_KEY=<key>`, `APP_ALERT_FROM_EMAIL=<verified sender>`,
   `APP_ADMIN_ALERT_EMAIL=<your inbox>`.

## 5. Daily reconciliation trigger (GitHub)

Repo → *Settings → Secrets and variables → Actions*:
- variable `APP_URL` = the wallet's `APP_BASE_URL`
- secret `CRON_TOKEN` = the wallet's `APP_CRON_TOKEN` value

`.github/workflows/reconcile.yml` then calls `POST /internal/jobs/reconcile` at 01:05 UTC (also runnable by hand:
*Actions → Daily reconciliation → Run workflow*). The wallet's own `@Scheduled` job at 01:00 UTC runs too when awake;
ShedLock plus "one run per day" make sure the day is reconciled once.

## 6. Check

- The wallet loads; sign in as `alice@demo.local` / `DemoPass-2026!`; *Top up at bank* opens the bank's own site;
  after the top-up the bank page shows the wallet's answer to its webhook (`HTTP 200 CREDITED`); pay at the shop.
- Bank "Don't send webhook" → admin *Run now* for today → issue listed → email arrives → *Post missing deposit*.
- Cold start: after 15 idle minutes the first request takes about a minute; tell reviewers in the README.

## Known risk to check after the first deploy

The per-IP login rate limit uses the client IP from `X-Forwarded-For`, trusted only from private-network proxies
(`server.forward-headers-strategy: native`). If Render's proxy is not in a private range, every request appears to
come from the proxy and all users share one rate-limit bucket. Check by signing in and looking at the `ip` of the
LOGIN_SUCCESS row in `wallet.audit_events`; if it is a proxy address, set
`SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to Render's proxy range.
