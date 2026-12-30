#!/usr/bin/env bash
# Autoscaling demonstration: installs metrics-server + HPAs, runs the k6 load
# script through Kong, waits for the bff/catalog HPAs to scale out, then waits
# for replicas to settle back to the baseline after the load stops.
# Tunables:
#   K6_HOLD                 load duration passed to k6 (default 2m)
#   BASELINE_REPLICAS       expected settled replica count (default 2)
#   TARGET_REPLICAS         replica count that proves scale-up (default 3)
#   SCALE_UP_TIMEOUT        seconds to wait for scale-up (default 300)
#   SCALE_DOWN_TIMEOUT      seconds to wait for scale-down (default 300)
#   POLL_INTERVAL           seconds between HPA polls (default 5)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

NS="${AUTOSCALING_NAMESPACE:-dev}"
BASELINE_REPLICAS="${BASELINE_REPLICAS:-2}"
TARGET_REPLICAS="${TARGET_REPLICAS:-3}"
SCALE_UP_TIMEOUT="${SCALE_UP_TIMEOUT:-300}"
SCALE_DOWN_TIMEOUT="${SCALE_DOWN_TIMEOUT:-300}"
POLL_INTERVAL="${POLL_INTERVAL:-5}"
K6_HOLD="${K6_HOLD:-2m}"
TMP_DIR="$(mktemp -d)"
K6_LOG="$TMP_DIR/k6.log"
K6_PID=""

cleanup() {
  if [ -n "$K6_PID" ]; then
    kill "$K6_PID" 2>/dev/null || true
    wait "$K6_PID" 2>/dev/null || true
  fi
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  if [ -s "$K6_LOG" ]; then
    echo "--- k6 log (tail) ---" >&2
    tail -n 20 "$K6_LOG" >&2 || true
  fi
  exit 1
}

command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"

hpa_replicas() {
  local value
  value="$(kubectl -n "$NS" get hpa "$1" -o jsonpath='{.status.currentReplicas}' 2>/dev/null | tr -d '\r' || true)"
  case "$value" in
    ''|*[!0-9]*) echo 0 ;;
    *) echo "$value" ;;
  esac
}

max_replicas() {
  local bff_replicas catalog_replicas
  bff_replicas="$(hpa_replicas bff)"
  catalog_replicas="$(hpa_replicas catalog)"
  if [ "$bff_replicas" -ge "$catalog_replicas" ]; then
    echo "$bff_replicas"
  else
    echo "$catalog_replicas"
  fi
}

report_replicas() {
  local label="$1"
  echo "autoscaling-demo: $label bff=$(hpa_replicas bff) catalog=$(hpa_replicas catalog)"
}

bash "$ROOT/scripts/autoscaling-install.sh"

echo "autoscaling-demo: starting k6 load through Kong (hold ${K6_HOLD})"
K6_HOLD="$K6_HOLD" bash "$ROOT/scripts/k6-load.sh" >"$K6_LOG" 2>&1 &
K6_PID=$!

start="$(date +%s)"
scaled_up=0
while true; do
  report_replicas "scale-up poll"
  current="$(max_replicas)"
  if [ "$current" -ge "$TARGET_REPLICAS" ]; then
    scaled_up=1
    break
  fi
  if ! kill -0 "$K6_PID" 2>/dev/null; then
    wait "$K6_PID" || true
    K6_PID=""
    fail "k6 load finished before any HPA reached $TARGET_REPLICAS replicas"
  fi
  if [ $(( $(date +%s) - start )) -ge "$SCALE_UP_TIMEOUT" ]; then
    break
  fi
  sleep "$POLL_INTERVAL"
done
[ "$scaled_up" = "1" ] || fail "no HPA scaled to $TARGET_REPLICAS replicas within ${SCALE_UP_TIMEOUT}s"

echo "autoscaling-demo: scale-up observed:"
kubectl -n "$NS" top pods --no-headers 2>/dev/null | grep -E '^(bff|catalog)-' || true

if kill -0 "$K6_PID" 2>/dev/null; then
  echo "autoscaling-demo: waiting for k6 load to finish"
fi
if ! wait "$K6_PID"; then
  K6_PID=""
  fail "k6 load scenario failed"
fi
K6_PID=""

start="$(date +%s)"
scaled_down=0
while true; do
  report_replicas "scale-down poll"
  current="$(max_replicas)"
  if [ "$current" -le "$BASELINE_REPLICAS" ]; then
    scaled_down=1
    break
  fi
  if [ $(( $(date +%s) - start )) -ge "$SCALE_DOWN_TIMEOUT" ]; then
    break
  fi
  sleep "$POLL_INTERVAL"
done
[ "$scaled_down" = "1" ] || fail "HPAs did not settle back to $BASELINE_REPLICAS replicas within ${SCALE_DOWN_TIMEOUT}s"

echo "autoscaling-demo: settled after load:"
kubectl -n "$NS" top pods --no-headers 2>/dev/null | grep -E '^(bff|catalog)-' || true
kubectl -n "$NS" get hpa bff catalog >/dev/null 2>&1 || true

echo "autoscaling-demo: PASS - replicas scaled from $BASELINE_REPLICAS to >=$TARGET_REPLICAS under k6 load and settled back to <=$BASELINE_REPLICAS"
