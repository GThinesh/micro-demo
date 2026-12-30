#!/usr/bin/env bash
# Generates the local cosign key pair under the git-ignored keys directory.
# Requires COSIGN_PASSWORD (never commit the private key or password).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

KEY_DIR="${COSIGN_KEY_DIR:-platform/delivery/supply-chain/keys}"
FORCE=0

while [ $# -gt 0 ]; do
  case "$1" in
    --key-dir) shift; KEY_DIR="${1:?--key-dir needs a value}" ;;
    --force) FORCE=1 ;;
    -h|--help)
      echo "usage: cosign-keygen.sh [--key-dir DIR] [--force]"
      echo "env: COSIGN_PASSWORD (required), COSIGN_KEY_DIR"
      exit 0
      ;;
    *) echo "cosign-keygen: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v cosign >/dev/null 2>&1 || { echo "cosign-keygen: cosign not found" >&2; exit 1; }
[ -n "${COSIGN_PASSWORD:-}" ] || { echo "cosign-keygen: set COSIGN_PASSWORD to protect the private key" >&2; exit 1; }

mkdir -p "$KEY_DIR"
key_path="$KEY_DIR/cosign.key"
pub_path="$KEY_DIR/cosign.pub"
if [ -f "$key_path" ] && [ -f "$pub_path" ] && [ "$FORCE" != 1 ]; then
  chmod 600 "$key_path" 2>/dev/null || true
  echo "cosign-keygen: key pair already exists at ${key_path} and ${pub_path} (use --force to regenerate)"
  exit 0
fi

prefix="$KEY_DIR/cosign"
if command -v cygpath >/dev/null 2>&1 && [[ "$KEY_DIR" == /* ]]; then
  prefix="$(cygpath -m "$KEY_DIR")/cosign"
fi
echo "cosign-keygen: generating key pair in ${KEY_DIR}"
cosign generate-key-pair --output-key-prefix "$prefix" >/dev/null
[ -f "$key_path" ] && [ -f "$pub_path" ] || { echo "cosign-keygen: expected ${key_path} and ${pub_path}" >&2; exit 1; }
chmod 600 "$key_path" 2>/dev/null || true
echo "cosign-keygen: private key ${key_path} (git-ignored); public key ${pub_path}"
