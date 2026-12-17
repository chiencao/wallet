#!/usr/bin/env bash
# nexxo-fp: f7c84c6a
# Demo/eval: the daily reconciliation runs once even with two instances (use case 13).
# Starts the ha profile (wallet + wallet2 behind nginx on :8088), fires N concurrent triggers for one date through the load
# balancer, then shows which instance served each request and how many runs exist for that date (expected: 1).
# Usage: scripts/ha-demo.sh [YYYY-MM-DD] [N]     (requires Docker; leaves the stack running)
set -euo pipefail
cd "$(git rev-parse --show-toplevel)"
DATE="${1:-2026-01-01}"; N="${2:-10}"
docker compose --profile ha up --build -d >/dev/null
echo "waiting for both instances..."
for _ in $(seq 1 100); do
  a=$(docker compose ps -q wallet | xargs docker inspect -f '{{.State.Health.Status}}')
  b=$(docker compose ps -q wallet2 | xargs docker inspect -f '{{.State.Health.Status}}')
  [ "$a" = healthy ] && [ "$b" = healthy ] && break; sleep 3
done
TOKEN=$(docker compose exec -T wallet sh -c 'grep APP_CRON_TOKEN /run/secrets/wallet.properties | cut -d= -f2' | tr -d '\r')
echo "firing $N concurrent triggers for $DATE via http://localhost:8088 ..."
for _ in $(seq 1 "$N"); do
  curl -s -o /dev/null -w "%{http_code} " -X POST -H "Authorization: Bearer $TOKEN" \
    "http://localhost:8088/internal/jobs/reconcile?date=$DATE" &
done; wait; echo
echo "requests per instance (status upstream):"
docker compose logs lb 2>&1 | grep "date=$DATE" | sed -E 's/.*" ([0-9]+) upstream=([0-9.:]+).*/\1 \2/' | sort | uniq -c
for s in wallet wallet2; do echo "  $s = $(docker compose ps -q $s | xargs docker inspect -f '{{(index .NetworkSettings.Networks "wallet-platform_wallet-internal").IPAddress}}')"; done
runs=$(docker compose exec -T postgres psql -U wallet -d wallet -tAc \
  "SELECT count(*) FROM wallet.reconciliation_runs WHERE business_date = '$DATE'")
echo "runs for $DATE: $runs (expected 1)"
[ "$runs" = 1 ]
