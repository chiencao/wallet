<!-- nexxo-fp: bda5d9ba -->
# Wallet platform

A USD wallet on a double-entry ledger, with a simulated bank (top-ups, statements) and a simulated shop (checkout),
built for the Nexxo "Technical Lead, Core Technology" take-home test (topic 01 Wallet).

> 🚧 Work in progress: Phase 0 (foundation) is done. This README is completed in Phase 2.

## Run it (one command)

```bash
docker compose up --build
```

Open http://localhost:8080 (portal with links to Bank, Shop, Wallet). Alert emails: http://localhost:8025.
Demo accounts and password are shown on the portal page. Only Docker is needed.

Two instances behind a load balancer (shows the daily job runs on one only):
`docker compose --profile ha up --build` → http://localhost:8088

## Live demo

_TBD (Render + Neon)._

## Scope, decisions, security, trade-offs

_TBD. See [docs/design.md](docs/design.md) for the full design._

## How the agents were run and checked

- Agent rules: [AGENTS.md](AGENTS.md) (copied from the brief); project context: [CLAUDE.md](CLAUDE.md).
- Every finished task has a log in [agent-log/](agent-log/).
- Evals: `backend` tests (`sh backend/mvnw -f backend/pom.xml verify`), `scripts/check-fingerprints.sh`,
  `scripts/check-commit-trailers.sh`, CI in `.github/workflows/ci.yml`.

## Where I had to step in

_TBD._

## License

MIT
