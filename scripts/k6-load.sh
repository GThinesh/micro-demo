#!/usr/bin/env bash
# Runs the k6 load scenario in tests/k6/load.js against Kong.
# Extra arguments are passed to `k6 run` before the script path.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

SCRIPT="$ROOT/tests/k6/load.js"
if [ ! -f "$SCRIPT" ]; then
  echo "k6-load: missing $SCRIPT" >&2
  exit 1
fi
if ! command -v k6 >/dev/null 2>&1; then
  echo "k6-load: k6 not found on PATH" >&2
  exit 1
fi

export K6_BASE_URL="${K6_BASE_URL:-http://localhost:${KONG_HOST_PORT}}"
export K6_HOLD="${K6_HOLD:-2m}"
echo "k6-load: running $SCRIPT against $K6_BASE_URL (hold ${K6_HOLD})"
exec k6 run "$@" "$SCRIPT"
