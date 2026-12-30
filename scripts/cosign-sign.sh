#!/usr/bin/env bash
# Signs one or more images with a key-based cosign signature.
# Local path: default key platform/delivery/supply-chain/keys/cosign.key.
# CI path: COSIGN_KEY=env://COSIGN_PRIVATE_KEY with COSIGN_PASSWORD secret.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

KEY="${COSIGN_KEY:-platform/delivery/supply-chain/keys/cosign.key}"
SIGNING_CONFIG="${COSIGN_SIGNING_CONFIG:-platform/delivery/supply-chain/cosign-offline-signing-config.json}"
IMAGES=()

while [ $# -gt 0 ]; do
  case "$1" in
    --key) shift; KEY="${1:?--key needs a value}" ;;
    --signing-config) shift; SIGNING_CONFIG="${1:?--signing-config needs a value}" ;;
    -h|--help)
      echo "usage: cosign-sign.sh [--key KEY] [--signing-config FILE] IMAGE [IMAGE...]"
      echo "env: COSIGN_KEY (path or env://VAR), COSIGN_PASSWORD, COSIGN_SIGNING_CONFIG"
      exit 0
      ;;
    -*) echo "cosign-sign: unknown option '$1'" >&2; exit 2 ;;
    *) IMAGES+=("$1") ;;
  esac
  shift
done

[ "${#IMAGES[@]}" -gt 0 ] || { echo "usage: cosign-sign.sh [--key KEY] IMAGE [IMAGE...]" >&2; exit 2; }
command -v cosign >/dev/null 2>&1 || { echo "cosign-sign: cosign not found" >&2; exit 1; }
[ -n "${COSIGN_PASSWORD:-}" ] || { echo "cosign-sign: set COSIGN_PASSWORD for the signing key" >&2; exit 1; }

case "$KEY" in
  *://*) ;;
  *) [ -f "$KEY" ] || { echo "cosign-sign: key not found at ${KEY}; run scripts/cosign-keygen.sh or set COSIGN_KEY" >&2; exit 1; } ;;
esac
[ -f "$SIGNING_CONFIG" ] || { echo "cosign-sign: signing config not found at ${SIGNING_CONFIG}" >&2; exit 1; }

is_local_image() {
  case "$1" in
    localhost:*|127.0.0.1:*|localhost/*) return 0 ;;
    *) return 1 ;;
  esac
}

for image in "${IMAGES[@]}"; do
  args=(sign --yes --key "$KEY" --signing-config "$SIGNING_CONFIG" --registry-referrers-mode=legacy)
  if is_local_image "$image"; then
    args+=(--allow-http-registry --allow-insecure-registry)
  fi
  echo "cosign-sign: signing ${image}"
  cosign "${args[@]}" "$image"
done
