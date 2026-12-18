#!/usr/bin/env bash
# nexxo-fp: c0a8e19f
# Generates the keys and secrets of the three systems. Each system gets only what it needs:
#   wallet: its JWT signing keys, its private_key_jwt client key, the webhook secret, the SHA-256 of the OAuth client
#           secret it issued to the shop, the cron token
#   bank:   its token-signing keys, the wallet's *public* client key, the webhook secret
#   shop:   its OAuth client secret
# Usage:
#   bash docker/gen-secrets.sh <dir>   writes <dir>/wallet.properties, bank.properties, shop.properties
#                                      (docker compose does this once, into one volume per system)
#   bash docker/gen-secrets.sh         prints the three sets (to paste as environment variables on the host)
# EC keys are P-256, base64 DER (private: PKCS#8, public: X.509) so each fits on one line.
set -euo pipefail
command -v openssl >/dev/null || { echo "openssl is required" >&2; exit 1; }
work="$(mktemp -d)"; trap 'rm -rf "$work"' EXIT

ec_pair() { # $1 = name → sets ${1}_PRIV and ${1}_PUB
  openssl ecparam -name prime256v1 -genkey -noout -out "$work/k.pem" 2>/dev/null
  printf -v "${1}_PRIV" '%s' "$(openssl pkcs8 -topk8 -nocrypt -in "$work/k.pem" -outform DER | base64 | tr -d '\n')"
  printf -v "${1}_PUB" '%s' "$(openssl ec -in "$work/k.pem" -pubout -outform DER 2>/dev/null | base64 | tr -d '\n')"
}

ec_pair JWT          # wallet access tokens (ES256)
ec_pair CLIENT       # wallet's private_key_jwt key; the bank registers the public half
ec_pair BANKTOKEN    # bank's own access-token signing key
WEBHOOK_SECRET="whsec_$(openssl rand -hex 32)"           # bank signs webhooks, wallet verifies (HMAC-SHA256)
SHOP_SECRET="sk_$(openssl rand -hex 32)"                 # the shop's OAuth client secret, issued by the wallet
SHOP_SECRET_SHA256="$(printf '%s' "$SHOP_SECRET" | openssl dgst -sha256 -r | cut -d' ' -f1)"
CRON_TOKEN="$(openssl rand -hex 32)"
stamp="# generated $(date -u +%Y-%m-%dT%H:%M:%SZ): DEV/DEMO secrets, never commit"

wallet() {
  echo "$stamp"
  echo "APP_JWT_PRIVATE_KEY=$JWT_PRIV"
  echo "APP_JWT_PUBLIC_KEY=$JWT_PUB"
  echo "APP_BANK_CLIENT_PRIVATE_KEY=$CLIENT_PRIV"
  echo "APP_BANK_WEBHOOK_SECRET=$WEBHOOK_SECRET"
  echo "APP_SHOP_CLIENT_SECRET_SHA256=$SHOP_SECRET_SHA256"
  echo "APP_CRON_TOKEN=$CRON_TOKEN"
}
bank() {
  echo "$stamp"
  echo "BANK_TOKEN_PRIVATE_KEY=$BANKTOKEN_PRIV"
  echo "BANK_TOKEN_PUBLIC_KEY=$BANKTOKEN_PUB"
  echo "BANK_CLIENT_WALLET_PUBLIC_KEY=$CLIENT_PUB"
  echo "BANK_WEBHOOK_SECRET=$WEBHOOK_SECRET"
}
shop() {
  echo "$stamp"
  echo "SHOP_CLIENT_SECRET=$SHOP_SECRET"
}

if [ $# -ge 1 ]; then
  for s in wallet bank shop; do
    "$s" > "$1/$s.properties.tmp" && mv "$1/$s.properties.tmp" "$1/$s.properties"
  done
else
  for s in wallet bank shop; do echo "### $s"; "$s"; echo; done
fi
