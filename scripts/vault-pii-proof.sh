#!/usr/bin/env bash
# Live proof that PII reads depend on the Vault Transit key: rotates the
# members-pii key, disables decryption of the older version used by stored
# wrapped data keys (profile read must fail with 503), then restores the
# older version and verifies the profile decrypts again (200).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

KONG="http://localhost:${KONG_HOST_PORT}"
KEY_NAME="${VAULT_TRANSIT_KEY:-members-pii}"
ADDR_INTERNAL="http://127.0.0.1:8200"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

kubectl -n dev rollout status deployment/vault --timeout=120s >/dev/null
kubectl -n dev rollout status deployment/members --timeout=120s >/dev/null

TOKEN_JSON="$(curl -fsS -X POST "$KONG/auth/realms/library/protocol/openid-connect/token" \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  --data-urlencode grant_type=password \
  --data-urlencode client_id=library-spa \
  --data-urlencode username=member1 \
  --data-urlencode password=member-demo-pass)"
ACCESS_TOKEN="$(python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])' <<< "$TOKEN_JSON")"
[ -n "$ACCESS_TOKEN" ] || fail "could not obtain member1 access token"

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

profile_status="$(curl -s -o "$TMP_DIR/before.json" -w '%{http_code}' \
  -H "Authorization: Bearer $ACCESS_TOKEN" "$KONG/api/members/me")"
[ "$profile_status" = 200 ] || fail "expected profile read 200 before disabling key, got $profile_status"
grep -q '"email":"member1@library.test"' "$TMP_DIR/before.json" \
  || fail "profile read did not return decrypted PII before disabling key"
echo "PASS: member profile PII decrypts through Vault Transit (HTTP 200)"

ROOT_TOKEN="$(kubectl -n dev get secret vault-dev-root-token -o jsonpath='{.data.VAULT_DEV_ROOT_TOKEN_ID}' | base64 -d)"
vault_cli() {
  kubectl -n dev exec deployment/vault -- \
    env VAULT_ADDR="$ADDR_INTERNAL" VAULT_TOKEN="$ROOT_TOKEN" vault "$@"
}

latest_before="$(vault_cli read -field=latest_version "transit/keys/$KEY_NAME" | tr -d '\r')"
vault_cli write -f "transit/keys/$KEY_NAME/rotate" >/dev/null
latest="$(vault_cli read -field=latest_version "transit/keys/$KEY_NAME" | tr -d '\r')"
if [ "$latest" -le "$latest_before" ]; then
  fail "transit key rotation did not advance latest_version (was $latest_before, now $latest)"
fi

restore_key() {
  vault_cli write "transit/keys/$KEY_NAME/config" \
    min_decryption_version=1 min_encryption_version=0 >/dev/null 2>&1 || true
}
trap 'restore_key; rm -rf "$TMP_DIR"' EXIT

# Stored records have data keys wrapped at version 1; disabling decryption of
# versions below $latest makes those wrapped keys unusable until restored.
vault_cli write "transit/keys/$KEY_NAME/config" \
  min_decryption_version="$latest" min_encryption_version="$latest" >/dev/null

disabled_status="$(curl -s -o "$TMP_DIR/disabled.json" -w '%{http_code}' \
  -H "Authorization: Bearer $ACCESS_TOKEN" "$KONG/api/members/me")"
[ "$disabled_status" = 503 ] \
  || fail "expected profile read 503 with old transit key version disabled, got $disabled_status: $(cat "$TMP_DIR/disabled.json")"
grep -q 'encryption key is unavailable' "$TMP_DIR/disabled.json" \
  || fail "expected encryption-key-unavailable problem detail"
echo "PASS: disabling transit key version $latest made PII read fail (HTTP 503)"

vault_cli write "transit/keys/$KEY_NAME/config" \
  min_decryption_version=1 min_encryption_version=0 >/dev/null
trap 'rm -rf "$TMP_DIR"' EXIT

restored_status="$(curl -s -o "$TMP_DIR/restored.json" -w '%{http_code}' \
  -H "Authorization: Bearer $ACCESS_TOKEN" "$KONG/api/members/me")"
[ "$restored_status" = 200 ] || fail "expected profile read 200 after restoring key version, got $restored_status"
grep -q '"email":"member1@library.test"' "$TMP_DIR/restored.json" \
  || fail "restored profile read did not decrypt PII"
echo "PASS: restoring transit key version made PII read succeed (HTTP 200)"
