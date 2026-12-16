#!/usr/bin/env bash
# nexxo-fp: 2e03bde0
# Runs the E2E suite against a fresh stack and returns its exit code (see e2e/README.md).
#   e2e/run.sh           isolated project "wallet-e2e", no host ports (safe next to a running dev stack)
#   e2e/run.sh --keep    keep the database volume (second run on a persistent DB)
set -u
cd "$(dirname "$0")/.." || exit 2
compose=(docker compose -p wallet-e2e -f docker-compose.yml -f e2e/docker-compose.override-local.yml --profile e2e)
"${compose[@]}" up --build --attach e2e --abort-on-container-exit --exit-code-from e2e
code=$?
if [ "${1:-}" = "--keep" ]; then "${compose[@]}" stop; else "${compose[@]}" down -v; fi
echo "E2E exit code: $code (HTML report: e2e/playwright-report/index.html)"
exit $code
