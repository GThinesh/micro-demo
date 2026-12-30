#!/usr/bin/env bash
# CI/local supply-chain gate for one or more images:
#   Trivy scan (threshold gate) -> Syft SBOM -> cosign sign -> optional verify.
# SBOMs are attached to the image (retrievable with cosign download sbom) and
# written to SUPPLY_CHAIN_OUT_DIR for CI upload-artifact.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SIGN=1
VERIFY=1
IMAGES=()

while [ $# -gt 0 ]; do
  case "$1" in
    --no-sign) SIGN=0 ;;
    --no-verify) VERIFY=0 ;;
    --scan-only) SIGN=0; VERIFY=0 ;;
    -h|--help)
      echo "usage: supply-chain-gate.sh [--no-sign] [--no-verify] [--scan-only] IMAGE [IMAGE...]"
      echo "env: COSIGN_KEY, COSIGN_PASSWORD, TRIVY_SEVERITY, SUPPLY_CHAIN_PUBLISH_SBOM, SUPPLY_CHAIN_OUT_DIR"
      exit 0
      ;;
    -*) echo "supply-chain-gate: unknown option '$1'" >&2; exit 2 ;;
    *) IMAGES+=("$1") ;;
  esac
  shift
done

[ "${#IMAGES[@]}" -gt 0 ] || { echo "usage: supply-chain-gate.sh IMAGE [IMAGE...]" >&2; exit 2; }
export SUPPLY_CHAIN_PUBLISH_SBOM="${SUPPLY_CHAIN_PUBLISH_SBOM:-1}"

for image in "${IMAGES[@]}"; do
  bash scripts/supply-chain-scan.sh "$image"
  if [ "$SIGN" = 1 ]; then
    bash scripts/cosign-sign.sh "$image"
  fi
  if [ "$VERIFY" = 1 ]; then
    bash scripts/cosign-verify.sh "$image"
  fi
done
