#!/usr/bin/env bash
# Verifies key-based cosign signatures offline (no Rekor dependency).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

PUB_KEY="${COSIGN_PUB_KEY:-platform/delivery/supply-chain/keys/cosign.pub}"
IMAGES=()

while [ $# -gt 0 ]; do
  case "$1" in
    --key) shift; PUB_KEY="${1:?--key needs a value}" ;;
    -h|--help)
      echo "usage: cosign-verify.sh [--key PUBLIC_KEY] IMAGE [IMAGE...]"
      echo "env: COSIGN_PUB_KEY (default platform/delivery/supply-chain/keys/cosign.pub)"
      exit 0
      ;;
    -*) echo "cosign-verify: unknown option '$1'" >&2; exit 2 ;;
    *) IMAGES+=("$1") ;;
  esac
  shift
done

[ "${#IMAGES[@]}" -gt 0 ] || { echo "usage: cosign-verify.sh [--key PUBLIC_KEY] IMAGE [IMAGE...]" >&2; exit 2; }
command -v cosign >/dev/null 2>&1 || { echo "cosign-verify: cosign not found" >&2; exit 1; }
case "$PUB_KEY" in
  *://*) ;;
  *) [ -f "$PUB_KEY" ] || { echo "cosign-verify: public key not found at ${PUB_KEY}; run scripts/cosign-keygen.sh" >&2; exit 1; } ;;
esac

is_local_image() {
  case "$1" in
    localhost:*|127.0.0.1:*|localhost/*) return 0 ;;
    *) return 1 ;;
  esac
}

for image in "${IMAGES[@]}"; do
  args=(verify --key "$PUB_KEY" --rekor-threshold=0)
  if is_local_image "$image"; then
    args+=(--allow-http-registry --allow-insecure-registry)
  fi
  echo "cosign-verify: verifying ${image}"
  cosign "${args[@]}" "$image"
done
