#!/usr/bin/env bash
# Pod-kill resilience scenario: keep a steady request stream flowing through
# Kong to a service with at least two replicas, kill one pod, and assert that
# no user request failed because traffic rerouted to the healthy replica.
# Env:
#   POD_KILL_TARGET      catalog (default) or bff
#   POD_KILL_REPLICAS    minimum replicas to run with (default 2)
#   POD_KILL_DURATION    total seconds of probing (default 15)
#   POD_KILL_DELAY       seconds before killing the pod (default 3)
#   POD_KILL_INTERVAL    seconds between probes (default 0.5)
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

if [ "${1:-}" = "catalog" ] || [ "${1:-}" = "bff" ]; then
  TARGET="$1"
else
  TARGET="${POD_KILL_TARGET:-catalog}"
fi
case "$TARGET" in
  catalog|bff) ;;
  *) echo "usage: $0 [catalog|bff]" >&2; exit 2 ;;
esac

NS="${RESILIENCE_NAMESPACE:-dev}"
REPLICAS="${POD_KILL_REPLICAS:-2}"
DURATION="${POD_KILL_DURATION:-15}"
DELAY="${POD_KILL_DELAY:-3}"
INTERVAL="${POD_KILL_INTERVAL:-0.5}"
KONG="${KONG_BASE_URL:-http://localhost:${KONG_HOST_PORT}}"
if [ "$TARGET" = "bff" ]; then
  PROBE_URL="${KONG}/api/bff/home"
else
  PROBE_URL="${KONG}/api/catalog/books"
fi

TMP_DIR="$(mktemp -d)"
LOOP_PID=""
cleanup() {
  if [ -n "$LOOP_PID" ]; then
    kill "$LOOP_PID" 2>/dev/null || true
    wait "$LOOP_PID" 2>/dev/null || true
  fi
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"
command -v curl >/dev/null 2>&1 || fail "curl not found on PATH"

kubectl -n "$NS" get deployment "$TARGET" >/dev/null 2>&1 || fail "deployment $TARGET is not present in namespace $NS"

current="$(kubectl -n "$NS" get deployment "$TARGET" -o jsonpath='{.spec.replicas}' 2>/dev/null | tr -d '\r')"
current="${current:-1}"
if [ "$current" -lt "$REPLICAS" ]; then
  echo "pod-kill: scaling $TARGET from $current to $REPLICAS replicas for the reroute proof"
  kubectl -n "$NS" scale deployment "$TARGET" --replicas="$REPLICAS" >/dev/null
fi
kubectl -n "$NS" rollout status "deployment/$TARGET" --timeout=180s >/dev/null \
  || fail "deployment $TARGET did not become ready with $REPLICAS replicas"

pods="$(kubectl -n "$NS" get pods -l "app=$TARGET" -o jsonpath='{.items[*].metadata.name}' 2>/dev/null | tr -d '\r')"
victim="$(printf '%s\n' "$pods" | awk '{print $1}')"
[ -n "$victim" ] || fail "no running $TARGET pods found to kill"
echo "pod-kill: target=$TARGET victim=$victim endpoint=$PROBE_URL"

RESULT_FILE="$TMP_DIR/result"
FAILURES_FILE="$TMP_DIR/failures"
: > "$FAILURES_FILE"

probe_loop() {
  local total=0 failed=0 start now elapsed code
  start="$(date +%s)"
  while true; do
    code="$(curl -sS --max-time 5 -o /dev/null -w '%{http_code}' "$PROBE_URL" 2>/dev/null || echo 000)"
    total=$((total + 1))
    if [ "$code" != "200" ]; then
      failed=$((failed + 1))
      printf '%s %s\n' "$(date +%s)" "$code" >> "$FAILURES_FILE"
    fi
    now="$(date +%s)"
    elapsed=$((now - start))
    if [ "$elapsed" -ge "$DURATION" ] && [ "$total" -gt 0 ]; then
      break
    fi
    sleep "$INTERVAL"
  done
  printf '%s %s\n' "$total" "$failed" > "$RESULT_FILE"
}

probe_loop &
LOOP_PID=$!

sleep "$DELAY"
echo "pod-kill: deleting pod $victim"
kubectl -n "$NS" delete pod "$victim" --wait=false >/dev/null
kubectl -n "$NS" rollout status "deployment/$TARGET" --timeout=180s >/dev/null \
  || fail "deployment $TARGET did not recover after deleting $victim"

wait "$LOOP_PID"
LOOP_PID=""

read -r total failed < "$RESULT_FILE"
if [ "$total" -lt 1 ]; then
  fail "probe loop made no requests"
fi
if [ "$failed" -ne 0 ]; then
  echo "pod-kill: failed responses:" >&2
  cat "$FAILURES_FILE" >&2
  fail "$failed of $total requests failed while killing pod $victim"
fi
echo "PASS: pod-kill - 0 failures across $total requests while $victim was replaced (traffic rerouted to healthy replicas)"
