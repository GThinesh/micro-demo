#!/usr/bin/env bash
# Trivy vulnerability scan + Syft SBOM for one or more images.
# Failure threshold (documented default): fail on any fixable CRITICAL or HIGH
# vulnerability (TRIVY_SEVERITY=CRITICAL,HIGH, TRIVY_IGNORE_UNFIXED=1,
# TRIVY_EXIT_CODE=1). Override with env vars or --no-fail.
# With --publish-sbom / SUPPLY_CHAIN_PUBLISH_SBOM=1 the CycloneDX SBOM is
# attached to the image in the registry; retrieve it with:
#   cosign download sbom <image>
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

OUT_DIR="${SUPPLY_CHAIN_OUT_DIR:-supply-chain-artifacts}"
PUBLISH="${SUPPLY_CHAIN_PUBLISH_SBOM:-0}"
SEVERITY="${TRIVY_SEVERITY:-CRITICAL,HIGH}"
TRIVY_RC="${TRIVY_EXIT_CODE:-1}"
IGNORE_UNFIXED="${TRIVY_IGNORE_UNFIXED:-1}"
IMAGES=()

usage() {
  cat <<'USAGE'
usage: supply-chain-scan.sh [options] IMAGE [IMAGE...]
options:
  --out-dir DIR     output directory (default: supply-chain-artifacts)
  --publish-sbom    attach CycloneDX SBOM to each image with cosign
  --no-fail         scan only, never exit non-zero on vulnerabilities
  --severity LIST   Trivy severities (default: CRITICAL,HIGH)
  --help            this help
env: SUPPLY_CHAIN_OUT_DIR, SUPPLY_CHAIN_PUBLISH_SBOM, TRIVY_SEVERITY,
     TRIVY_IGNORE_UNFIXED, TRIVY_EXIT_CODE
USAGE
}

while [ $# -gt 0 ]; do
  case "$1" in
    --out-dir) shift; OUT_DIR="${1:?--out-dir needs a value}" ;;
    --publish-sbom) PUBLISH=1 ;;
    --no-fail) TRIVY_RC=0 ;;
    --severity) shift; SEVERITY="${1:?--severity needs a value}" ;;
    -h|--help) usage; exit 0 ;;
    --)
      shift
      while [ $# -gt 0 ]; do IMAGES+=("$1"); shift; done
      continue
      ;;
    -*) echo "supply-chain-scan: unknown option '$1'" >&2; exit 2 ;;
    *) IMAGES+=("$1") ;;
  esac
  shift
done

[ "${#IMAGES[@]}" -gt 0 ] || { usage >&2; exit 2; }

is_local_image() {
  case "$1" in
    localhost:*|127.0.0.1:*|localhost/*) return 0 ;;
    *) return 1 ;;
  esac
}

command -v trivy >/dev/null 2>&1 || { echo "supply-chain-scan: trivy not found" >&2; exit 1; }
command -v syft >/dev/null 2>&1 || { echo "supply-chain-scan: syft not found" >&2; exit 1; }
if [ "$PUBLISH" = 1 ]; then
  command -v cosign >/dev/null 2>&1 || { echo "supply-chain-scan: cosign not found (needed for --publish-sbom)" >&2; exit 1; }
fi

mkdir -p "$OUT_DIR"

for image in "${IMAGES[@]}"; do
  slot="$(printf '%s' "$image" | sed 's#[^A-Za-z0-9._-]#_#g')"
  cdx="$OUT_DIR/sbom-${slot}.cdx.json"
  spdx="$OUT_DIR/sbom-${slot}.spdx.json"
  report="$OUT_DIR/trivy-${slot}.json"

  echo "supply-chain-scan: syft SBOM ${image} -> ${cdx}, ${spdx}"
  if is_local_image "$image"; then
    SYFT_REGISTRY_INSECURE_USE_HTTP=true SYFT_REGISTRY_INSECURE_SKIP_TLS_VERIFY=true \
      syft "$image" -q -o "cyclonedx-json=${cdx}" -o "spdx-json=${spdx}"
  else
    syft "$image" -q -o "cyclonedx-json=${cdx}" -o "spdx-json=${spdx}"
  fi

  trivy_args=(image --severity "$SEVERITY" --exit-code "$TRIVY_RC" --format json --output "$report")
  if [ "$IGNORE_UNFIXED" = 1 ]; then
    trivy_args+=(--ignore-unfixed)
  fi
  if is_local_image "$image"; then
    trivy_args+=(--insecure)
  fi
  echo "supply-chain-scan: trivy ${image} (fail on ${SEVERITY}; ignore-unfixed=${IGNORE_UNFIXED})"
  trivy "${trivy_args[@]}" "$image"

  if [ "$PUBLISH" = 1 ]; then
    cosign_args=(attach sbom --sbom "$cdx" --type cyclonedx --registry-referrers-mode=legacy)
    if is_local_image "$image"; then
      cosign_args+=(--allow-http-registry --allow-insecure-registry)
    fi
    echo "supply-chain-scan: publishing CycloneDX SBOM to registry for ${image}"
    cosign "${cosign_args[@]}" "$image"
  fi

  echo "supply-chain-scan: evidence for ${image}: trivy=${report} sbom=${cdx},${spdx}"
done
