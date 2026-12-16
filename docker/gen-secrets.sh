#!/usr/bin/env bash
# nexxo-fp: c0a8e19f
# Generates every key and secret the platform needs, as KEY=VALUE lines (stdout).
# - docker compose runs it once and mounts the result as a properties file (see docker-compose.yml).
# - For production (Render), run it locally and paste the lines as environment variables:
#     bash docker/gen-secrets.sh
# EC keys are P-256, base64 DER (private: PKCS#8, public: X.509) so each fits on one line.
set -euo pipefail
command -v openssl >/dev/null || { echo "openssl is required" >&2; exit 1; }
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT

ec_pair() { # $1 = name prefix → prints PREFIX_PRIVATE_KEY= and PREFIX_PUBLIC_KEY=
  openssl ecparam -name prime256v1 -genkey -noout -out "$work/k.pem" 2>/dev/null
  echo "${1}_PRIVATE_KEY=$(openssl pkcs8 -topk8 -nocrypt -in "$work/k.pem" -outform DER | base64 | tr -d '\n')"
  echo "${1}_PUBLIC_KEY=$(openssl ec -in "$work/k.pem" -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')"
}

echo "# generated $(date -u +%Y-%m-%dT%H:%M:%SZ): DEV/DEMO secrets, never commit"
ec_pair APP_JWT                 # wallet access tokens (ES256)
ec_pair APP_BANK_CLIENT         # wallet's private_key_jwt client key; the bank registers the public half
ec_pair APP_BANK_SIM            # bank simulator's own access-token signing key
echo "APP_BANK_WEBHOOK_SECRET=whsec_$(openssl rand -hex 32)"
echo "APP_SHOP_MERCHANT_API_KEY=sk_$(openssl rand -hex 32)"
echo "APP_CRON_TOKEN=$(openssl rand -hex 32)"
