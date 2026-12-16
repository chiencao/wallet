<!-- nexxo-fp: d5b34a3f -->
# Deploy (free, no credit card)

Render (app, Docker) + Neon (Postgres) + Brevo (alert email over HTTPS) + GitHub Actions (daily trigger).
Free-tier facts checked in December 2026; re-check when you sign up.

| Piece | Free tier | Note |
|---|---|---|
| Render web service | 512 MB RAM, 0.1 CPU, sleeps after 15 min idle | first request after sleep takes ~1 min (cold start) |
| Neon Postgres | 1 GB, does not expire | Render's own free Postgres expires after 30 days |
| Brevo | 300 emails/day, HTTP API | Render free blocks outbound SMTP (25/465/587), so the app uses Brevo's HTTPS API |
| GitHub Actions cron | free for public repos | wakes the sleeping app at 01:05 UTC and runs the daily reconciliation |

## 1. Secrets

```bash
bash docker/gen-secrets.sh      # prints APP_JWT_PRIVATE_KEY=..., APP_CRON_TOKEN=..., etc.
```
Keep the output private (password manager). You paste each value into Render in step 3.

## 2. Neon

1. Sign up at https://console.neon.tech/signup and create a project (region: AWS US East, close to Render Virginia/Ohio).
2. From *Connection details* take host, database, user, password. The app needs a JDBC URL:
   `DB_URL=jdbc:postgresql://<host>/<database>?sslmode=require`, `DB_USERNAME=<user>`, `DB_PASSWORD=<password>`.
   Use the **direct** (non-pooler) host: Flyway migrations need a normal session.
3. Nothing else: the app creates the schemas `wallet`, `bank`, `shop` and seed data on first start.

## 3. Render

1. Sign up at https://dashboard.render.com/register with GitHub; make sure the repo is public (the brief requires it).
2. *New → Blueprint* → pick this repo → Render reads `render.yaml`.
3. Fill the `sync: false` variables: the Neon values, `APP_BASE_URL` (e.g. `https://wallet-platform.onrender.com`,
   shown on the service page; you can set it after the first deploy and redeploy), the secrets from step 1, and the
   Brevo values from step 4.
4. Deploy. Health check: `/actuator/health/readiness`. Open `APP_BASE_URL`: the portal with Bank, Shop, Wallet.

Note: the seeded merchant's allowed return URL is `APP_BASE_URL + /shop/`, stored on first start. Set `APP_BASE_URL`
before the first successful start (or reset the Neon database) so checkout returns work.

## 4. Brevo (alert email)

1. Sign up at https://www.brevo.com (free plan), verify a sender address (*Senders, domains & dedicated IPs*).
2. *SMTP & API → API keys* → create a key.
3. In Render: `APP_BREVO_API_KEY=<key>`, `APP_ALERT_FROM_EMAIL=<verified sender>`, `APP_ADMIN_ALERT_EMAIL=<your inbox>`.

## 5. Daily reconciliation trigger (GitHub)

Repo → *Settings → Secrets and variables → Actions*:
- variable `APP_URL` = your `APP_BASE_URL`
- secret `CRON_TOKEN` = the `APP_CRON_TOKEN` value

`.github/workflows/reconcile.yml` then calls `POST /internal/jobs/reconcile` at 01:05 UTC (also runnable by hand:
*Actions → Daily reconciliation → Run workflow*). The app's own `@Scheduled` job at 01:00 UTC runs too when awake;
ShedLock plus "one run per day" make sure the day is reconciled once.

## 6. Check

- Portal loads; sign in as `alice@demo.local` / `DemoPass-2026!`; top up at the bank; pay at the shop.
- Bank "Don't send webhook" → admin *Run now* for today → issue listed → email arrives → *Post missing deposit*.
- Cold start: after 15 idle minutes the first request takes about a minute; tell reviewers in the README.

## Known risk to check after the first deploy

The per-IP login rate limit uses the client IP from `X-Forwarded-For`, trusted only from private-network proxies
(`server.forward-headers-strategy: native`). If Render's proxy is not in a private range, every request appears to
come from the proxy and all users share one rate-limit bucket. Check by signing in and looking at the `ip` of the
LOGIN_SUCCESS row in `wallet.audit_events`; if it is a proxy address, set
`SERVER_TOMCAT_REMOTEIP_INTERNAL_PROXIES` to Render's proxy range.
