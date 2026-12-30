#!/usr/bin/env bash
# End-to-end local supply-chain demo:
#   generate local key (if missing), build+push signed-demo and unsigned-demo
#   images to the local registry, sign + verify the signed image, install
#   Kyverno with the verifyImages policy, and prove signed is admitted while
#   unsigned is rejected at admission.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SIGNED_IMAGE="${SIGNED_IMAGE:-localhost:5001/micro-demo/signed-demo:latest}"
UNSIGNED_IMAGE="${UNSIGNED_IMAGE:-localhost:5001/micro-demo/unsigned-demo:latest}"
KEY_DIR="${COSIGN_KEY_DIR:-platform/delivery/supply-chain/keys}"
BUILD_IMAGES=1
SKIP_INSTALL=0
WITH_SCAN=0

while [ $# -gt 0 ]; do
  case "$1" in
    --signed-image) shift; SIGNED_IMAGE="${1:?--signed-image needs a value}"; BUILD_IMAGES=0 ;;
    --unsigned-image) shift; UNSIGNED_IMAGE="${1:?--unsigned-image needs a value}"; BUILD_IMAGES=0 ;;
    --no-build) BUILD_IMAGES=0 ;;
    --skip-install) SKIP_INSTALL=1 ;;
    --with-scan) WITH_SCAN=1 ;;
    -h|--help)
      echo "usage: supply-chain-demo.sh [--signed-image IMG] [--unsigned-image IMG] [--no-build] [--skip-install] [--with-scan]"
      echo "env: COSIGN_PASSWORD (required), COSIGN_KEY_DIR, SIGNED_IMAGE, UNSIGNED_IMAGE"
      exit 0
      ;;
    *) echo "supply-chain-demo: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v kubectl >/dev/null 2>&1 || { echo "supply-chain-demo: kubectl not found; run make up first" >&2; exit 1; }
[ -n "${COSIGN_PASSWORD:-}" ] || { echo "supply-chain-demo: set COSIGN_PASSWORD first" >&2; exit 1; }

key_path="$KEY_DIR/cosign.key"
pub_path="$KEY_DIR/cosign.pub"
if [ ! -f "$key_path" ] || [ ! -f "$pub_path" ]; then
  bash scripts/cosign-keygen.sh --key-dir "$KEY_DIR"
fi
export COSIGN_KEY="$key_path"
export COSIGN_PUB_KEY="$pub_path"

if [ "$BUILD_IMAGES" = 1 ]; then
  command -v podman >/dev/null 2>&1 || { echo "supply-chain-demo: podman not found" >&2; exit 1; }
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  cat > "$tmp/Dockerfile" <<'DOCKERFILE'
FROM nginx:1.30.9-alpine
DOCKERFILE
  echo "supply-chain-demo: building signed-demo and unsigned-demo images from nginx:1.30.9-alpine"
  podman build -q -t "$SIGNED_IMAGE" -t "$UNSIGNED_IMAGE" -f "$tmp/Dockerfile" "$tmp" >/dev/null
  podman push -q --tls-verify=false "$SIGNED_IMAGE" >/dev/null
  podman push -q --tls-verify=false "$UNSIGNED_IMAGE" >/dev/null
  rm -rf "$tmp"
  trap - EXIT
fi

echo "supply-chain-demo: signing ${SIGNED_IMAGE} with local key"
bash scripts/cosign-sign.sh --key "$key_path" "$SIGNED_IMAGE"
bash scripts/cosign-verify.sh --key "$pub_path" "$SIGNED_IMAGE"

if [ "$WITH_SCAN" = 1 ]; then
  TRIVY_EXIT_CODE="${TRIVY_EXIT_CODE:-0}" bash scripts/supply-chain-scan.sh --publish-sbom "$SIGNED_IMAGE"
fi

if [ "$SKIP_INSTALL" = 0 ]; then
  bash scripts/kyverno-install.sh --pub-key "$pub_path"
fi

bash scripts/kyverno-verify.sh --signed-image "$SIGNED_IMAGE" --unsigned-image "$UNSIGNED_IMAGE"
echo "supply-chain-demo: signed image admitted, unsigned image rejected"
