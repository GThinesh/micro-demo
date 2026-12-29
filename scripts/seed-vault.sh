#!/usr/bin/env bash
# Idempotently seeds the in-cluster Vault dev server for Members PII envelope
# encryption: enables the transit engine at transit/, creates the members-pii
# key (if missing), writes the scoped members-pii policy and ensures the
# members-vault-token Secret holds a working scoped token. Re-runnable after a
# Vault restart (dev mode is in-memory, so everything must be recreated).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

VAULT_ADDR_INTERNAL="http://127.0.0.1:8200"
KEY_NAME="${VAULT_TRANSIT_KEY:-members-pii}"
POLICY_NAME="${VAULT_POLICY:-members-pii}"

if ! kubectl -n dev get deployment vault >/dev/null 2>&1; then
  echo "seed-vault: vault deployment not found; deploy it first (make deploy or make up)" >&2
  exit 1
fi
kubectl -n dev rollout status deployment/vault --timeout=180s >/dev/null

ROOT_TOKEN="$(kubectl -n dev get secret vault-dev-root-token -o jsonpath='{.data.VAULT_DEV_ROOT_TOKEN_ID}' | base64 -d)"
if [ -z "$ROOT_TOKEN" ]; then
  echo "seed-vault: vault-dev-root-token Secret is missing or empty" >&2
  exit 1
fi

vault_cli() {
  kubectl -n dev exec deployment/vault -- \
    env VAULT_ADDR="$VAULT_ADDR_INTERNAL" VAULT_TOKEN="$ROOT_TOKEN" vault "$@"
}

ready=0
for _ in $(seq 1 60); do
  if vault_cli status >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep 1
done
if [ "$ready" != 1 ]; then
  echo "seed-vault: vault did not become ready" >&2
  exit 1
fi

if ! vault_cli secrets list -format=json | grep -q '"transit/"'; then
  vault_cli secrets enable -path=transit transit >/dev/null
  echo "seed-vault: enabled transit secrets engine"
else
  echo "seed-vault: transit secrets engine already enabled"
fi

if ! vault_cli read "transit/keys/${KEY_NAME}" >/dev/null 2>&1; then
  vault_cli write -f "transit/keys/${KEY_NAME}" >/dev/null
  echo "seed-vault: created transit key ${KEY_NAME}"
else
  echo "seed-vault: transit key ${KEY_NAME} already exists"
fi

kubectl -n dev exec -i deployment/vault -- \
  env VAULT_ADDR="$VAULT_ADDR_INTERNAL" VAULT_TOKEN="$ROOT_TOKEN" vault policy write "$POLICY_NAME" - <<POLICY
path "transit/encrypt/${KEY_NAME}" {
  capabilities = ["update"]
}
path "transit/decrypt/${KEY_NAME}" {
  capabilities = ["update"]
}
POLICY
echo "seed-vault: wrote policy ${POLICY_NAME} (encrypt/decrypt on ${KEY_NAME})"

existing="$(kubectl -n dev get secret members-vault-token -o jsonpath='{.data.VAULT_TOKEN}' 2>/dev/null | base64 -d || true)"
token_valid=0
if [ -n "$existing" ]; then
  if kubectl -n dev exec deployment/vault -- \
      env VAULT_ADDR="$VAULT_ADDR_INTERNAL" VAULT_TOKEN="$existing" vault token lookup >/dev/null 2>&1; then
    token_valid=1
  fi
fi

if [ "$token_valid" = 1 ]; then
  echo "seed-vault: existing scoped token for ${POLICY_NAME} is still valid"
else
  token="$(vault_cli token create -policy="$POLICY_NAME" -orphan -field=token)"
  if [ -z "$token" ]; then
    echo "seed-vault: failed to create scoped token" >&2
    exit 1
  fi
  kubectl -n dev create secret generic members-vault-token \
    --from-literal=VAULT_TOKEN="$token" \
    --dry-run=client -o yaml | kubectl apply -f - >/dev/null
  echo "seed-vault: issued scoped token for policy ${POLICY_NAME} into members-vault-token Secret"
  if kubectl -n dev get deployment members >/dev/null 2>&1; then
    kubectl -n dev rollout restart deployment/members >/dev/null
    kubectl -n dev rollout status deployment/members --timeout=240s >/dev/null
  fi
fi
echo "seed-vault: done"
