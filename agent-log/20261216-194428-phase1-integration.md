<!-- nexxo-fp: 3f3bf711 -->
# phase1-integration
- Tool / model: Claude Code / claude-opus-5-5
- Task: lead work for Phase 1: launch 6 parallel agents (A transfers, B auth, C bank, D checkout, E reconciliation,
  F frontend) in separate git worktrees with disjoint ownership, relay contract details between them, merge their
  branches, apply their "Requests to lead", and test the merged platform end to end.
- Files changed (lead only; agents' files are listed in their own logs):
  - bankintegration/BankStatementClient.java (shared contract, committed before launch so C and E do not collide)
  - shared/web/GlobalExceptionHandler.java (+ shared/ErrorHandlingTest): malformed JSON / bad params → 400 (A, D, E)
  - shared/security/AccessCookieFilter.java: skip public auth POSTs so a stale cookie cannot block sign-in (B);
    removed auth/PublicAuthCookieFilter and auth/AuthExceptionHandler workarounds
  - application.yml: forward-headers-strategy native (client-set X-Forwarded-For cannot bypass the rate limit) (B)
  - docs/design.md: auth status codes, refresh cookie path, bank webhook rules (B, C)
  - admin/TransactionInvestigation.java: search also finds open reconciliation items (bank references with no
    wallet record); frontend Investigation/admin.ts: only posted entries open a timeline, recon items link to the run
  - frontend/src/auth/AuthContext.tsx: queryClient.clear() detached the auth query → login never left /signin
  - frontend/src/api/client.ts: Idempotency-Key fallback when crypto.randomUUID is unavailable (non-secure contexts)
  - .gitignore (.claude/ worktrees), .github/workflows/ci.yml (runs frontend unit tests)
- How it was checked:
  - Backend `./mvnw verify`: 292 tests green. Frontend: `npm test` 33 green, `npm run build` green.
  - docker compose, HTTP script: login → bank top-up via signed webhook → shop checkout → pay → shop "paid" →
    lost webhook (DROP) → EXTERNAL trigger returns the day's existing run → admin MANUAL run finds MISSING_IN_WALLET
    + BALANCE_MISMATCH → alert email in Mailpit → admin POST_MISSING_DEPOSIT (repeat → 409) → re-run CLEAN →
    USER on admin API 403 → after logout 401.
  - Browser (Playwright 1.66 in Docker): sign in, dashboard, send with recipient lookup, review, receipt, activity,
    detail with balanced ledger entries, sign out, admin dashboard, run now, investigation. Screenshots reviewed.
- Human intervention / open issues:
  - The browser test found two frontend bugs that unit tests and the build could not (login cache, randomUUID);
    the HTTP script found nothing wrong in the backend flows.
  - Chrome forces HTTPS for a host named "app" (.app is an HSTS-preloaded TLD): E2E tests must use another hostname.
  - Phase 2 TODO: rate limit on /api/webhooks/bank, Playwright E2E suite in the repo, ha-profile test, deploy, README.
