#!/usr/bin/env bash
# Fault-injection scenario for the Circulation -> Fines dependency.
# Modes:
#   abort  Inject HTTP 500 into Fines; every borrow attempt must fail closed
#          with HTTP 503, release the reserved Catalog copy, leave no ACTIVE
#          loan and recover once the fault is removed.
#   delay  Inject a 2-second delay into Fines; the borrow must either complete
#          after the delay (within the 3s client timeout) or degrade with HTTP
#          503 and compensate, never leak stock, and recover afterwards.
#   all    Run abort then delay (default).
# The script always removes the fault manifests on exit.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

MODE="${1:-all}"
case "$MODE" in
  abort|delay|all) ;;
  *) echo "usage: $0 [abort|delay|all]" >&2; exit 2 ;;
esac

KONG="${KONG_BASE_URL:-http://localhost:${KONG_HOST_PORT}}"
NS="${RESILIENCE_NAMESPACE:-dev}"
MEMBER_USER="${MEMBER_USER:-member1}"
MEMBER_PASSWORD="${MEMBER_PASSWORD:-member-demo-pass}"
LIBRARIAN_USER="${LIBRARIAN_USER:-librarian1}"
LIBRARIAN_PASSWORD="${LIBRARIAN_PASSWORD:-librarian-demo-pass}"
CURL_MAX_TIME="${RESILIENCE_TIMEOUT:-20}"
FAULT_PROPAGATION_SECONDS="${FAULT_PROPAGATION_SECONDS:-2}"
FAULT_ATTEMPTS="${FAULT_ATTEMPTS:-3}"
RECOVERY_ATTEMPTS="${RECOVERY_ATTEMPTS:-6}"
RECOVERY_INTERVAL="${RECOVERY_INTERVAL:-1}"
RESILIENCE_SKIP_METRICS="${RESILIENCE_SKIP_METRICS:-0}"
WAYPOINT_METRICS_PORT="${WAYPOINT_METRICS_PORT:-18030}"

ABORT_MANIFEST="$ROOT/platform/resilience/fault-fines-abort.yaml"
DELAY_MANIFEST="$ROOT/platform/resilience/fault-fines-delay.yaml"

TMP_DIR="$(mktemp -d)"
PF_PID=""
REQUEST_SEQ=0

cleanup() {
  if [ -n "$PF_PID" ]; then
    kill "$PF_PID" 2>/dev/null || true
    wait "$PF_PID" 2>/dev/null || true
  fi
  kubectl -n "$NS" delete -f "$ABORT_MANIFEST" --ignore-not-found >/dev/null 2>&1 || true
  kubectl -n "$NS" delete -f "$DELAY_MANIFEST" --ignore-not-found >/dev/null 2>&1 || true
  rm -rf "$TMP_DIR"
}
trap cleanup EXIT

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

require_tools() {
  command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"
  command -v curl >/dev/null 2>&1 || fail "curl not found on PATH"
  command -v python3 >/dev/null 2>&1 || fail "python3 not found on PATH"
}

json_field() {
  python3 - "$1" "$2" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    data = json.load(fh)
value = data.get(sys.argv[2], "")
print("" if value is None else value)
PY
}

fetch_token() {
  local username="$1" password="$2" out="$TMP_DIR/token-${1}.json"
  curl -sS --max-time "$CURL_MAX_TIME" -X POST \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data "grant_type=password&client_id=library-spa&username=${username}&password=${password}" \
    -o "$out" \
    "${KONG}/auth/realms/library/protocol/openid-connect/token"
  local token
  token="$(json_field "$out" access_token)"
  [ -n "$token" ] || fail "could not obtain an access token for $username"
  printf '%s' "$token"
}

# request METHOD URL TOKEN DATA IDEMPOTENCY BODY_FILE -> prints "<http_code> <time_total>"
request() {
  local method="$1" url="$2" token="$3" data="$4" idempotency="$5" body_file="$6"
  local -a args=(-sS --max-time "$CURL_MAX_TIME" -o "$body_file" -w '%{http_code} %{time_total}' -X "$method" "$url")
  if [ -n "$token" ]; then
    args+=(-H "Authorization: Bearer ${token}")
  fi
  if [ -n "$data" ]; then
    args+=(-H 'Content-Type: application/json' -d "$data")
  fi
  if [ -n "$idempotency" ]; then
    args+=(-H "Idempotency-Key: ${idempotency}")
  fi
  curl "${args[@]}" || echo "000 0.000"
}

apply_fault() {
  kubectl -n "$NS" apply -f "$1" >/dev/null
  sleep "$FAULT_PROPAGATION_SECONDS"
}

remove_faults() {
  kubectl -n "$NS" delete -f "$ABORT_MANIFEST" --ignore-not-found >/dev/null 2>&1 || true
  kubectl -n "$NS" delete -f "$DELAY_MANIFEST" --ignore-not-found >/dev/null 2>&1 || true
}

available_copies() {
  request GET "${KONG}/api/catalog/books/${BOOK_ID}" "" "" "" "$TMP_DIR/book.json" >/dev/null
  local copies
  copies="$(json_field "$TMP_DIR/book.json" availableCopies)"
  [ -n "$copies" ] || fail "could not read availableCopies for book $BOOK_ID"
  printf '%s' "$copies"
}

borrow_once() {
  REQUEST_SEQ=$((REQUEST_SEQ + 1))
  BORROW_BODY_FILE="$TMP_DIR/borrow-${REQUEST_SEQ}.json"
  local key="resilience-${MODE}-$(date +%s)-${REQUEST_SEQ}-${RANDOM}"
  BORROW_RESPONSE="$(request POST "${KONG}/api/circulation/loans" "$MEMBER_TOKEN" \
    "{\"bookId\":\"${BOOK_ID}\"}" "$key" "$BORROW_BODY_FILE")"
}

return_loan() {
  local loan_id="$1" out="$TMP_DIR/return.json"
  read -r code _elapsed <<< "$(request POST "${KONG}/api/circulation/loans/${loan_id}/return" "$MEMBER_TOKEN" "" "return-${REQUEST_SEQ}" "$out")"
  [ "$code" = "200" ] || fail "returning loan $loan_id failed with HTTP $code: $(cat "$out")"
}

verify_compensated() {
  local label="$1"
  local copies
  copies="$(available_copies)"
  if [ "$copies" != "$BASELINE_COPIES" ]; then
    fail "$label: Catalog stock leaked (availableCopies=$copies, expected $BASELINE_COPIES)"
  fi
  request GET "${KONG}/api/circulation/loans" "$MEMBER_TOKEN" "" "" "$TMP_DIR/loans.json" >/dev/null
  if ! python3 - "$TMP_DIR/loans.json" "$BOOK_ID" <<'PY'
import json, sys
with open(sys.argv[1], encoding="utf-8") as fh:
    loans = json.load(fh)
book_id = sys.argv[2]
active = [loan for loan in loans if loan.get("bookId") == book_id and loan.get("status") == "ACTIVE"]
if active:
    print(f"active loans remain for book {book_id}: {active}", file=sys.stderr)
    raise SystemExit(1)
PY
  then
    fail "$label: compensation did not clear the loan row"
  fi
}

scrape_waypoint_metrics() {
  local out="$1" port="$WAYPOINT_METRICS_PORT" i
  kubectl -n "$NS" port-forward deploy/waypoint "${port}:15020" --address=127.0.0.1 \
    >"$TMP_DIR/port-forward.log" 2>&1 &
  PF_PID=$!
  for i in $(seq 1 20); do
    if curl -fsS --max-time 2 "http://127.0.0.1:${port}/stats/prometheus" -o "$out" 2>/dev/null; then
      kill "$PF_PID" 2>/dev/null || true
      wait "$PF_PID" 2>/dev/null || true
      PF_PID=""
      return 0
    fi
    sleep 0.5
  done
  kill "$PF_PID" 2>/dev/null || true
  wait "$PF_PID" 2>/dev/null || true
  PF_PID=""
  return 1
}

observe_fault_metrics() {
  local file="$TMP_DIR/waypoint.metrics"
  if [ "$RESILIENCE_SKIP_METRICS" = "1" ]; then
    echo "metrics: skipped (RESILIENCE_SKIP_METRICS=1)"
    return 0
  fi
  if ! scrape_waypoint_metrics "$file"; then
    echo "metrics: WARNING could not scrape waypoint /stats/prometheus; skipping assertion" >&2
    return 0
  fi
  if grep -E 'istio_requests_total.*destination_service="fines\.dev\.svc\.cluster\.local".*response_code="500"|istio_requests_total.*response_code="500".*destination_service="fines\.dev\.svc\.cluster\.local"' "$file" >/dev/null 2>&1; then
    local sample
    sample="$(grep -E 'istio_requests_total.*fines\.dev\.svc\.cluster\.local' "$file" | grep 'response_code="500"' | head -n 1)"
    echo "metrics: observed Fines HTTP 500 traffic at the waypoint: ${sample}"
  else
    echo "metrics: WARNING no waypoint istio_requests_total 500 sample for Fines yet" >&2
  fi
  if grep -E 'circuit_breakers.*fines|fines.*circuit_breakers' "$file" >/dev/null 2>&1; then
    echo "metrics: waypoint exposes circuit breaker stats for Fines"
  fi
}

wait_for_recovery() {
  local label="$1" attempt code elapsed loan_id
  remove_faults
  for attempt in $(seq 1 "$RECOVERY_ATTEMPTS"); do
    borrow_once
    read -r code elapsed <<< "$BORROW_RESPONSE"
    if [ "$code" = "201" ]; then
      loan_id="$(json_field "$BORROW_BODY_FILE" id)"
      [ -n "$loan_id" ] || fail "$label: successful borrow response had no loan id"
      return_loan "$loan_id"
      verify_compensated "$label recovery"
      echo "PASS: $label recovery - borrow succeeded again and the loan was returned"
      return 0
    fi
    if [ "$code" != "503" ]; then
      fail "$label recovery: unexpected HTTP $code: $(cat "$BORROW_BODY_FILE")"
    fi
    sleep "$RECOVERY_INTERVAL"
  done
  fail "$label recovery: borrow still returned HTTP 503 after $RECOVERY_ATTEMPTS attempts"
}

run_abort_scenario() {
  echo "fault-injection: applying HTTP 500 abort to Fines"
  apply_fault "$ABORT_MANIFEST"
  local attempt code elapsed
  for attempt in $(seq 1 "$FAULT_ATTEMPTS"); do
    borrow_once
    read -r code elapsed <<< "$BORROW_RESPONSE"
    if [ "$code" != "503" ]; then
      fail "abort attempt $attempt: expected graceful HTTP 503, got HTTP $code: $(cat "$BORROW_BODY_FILE")"
    fi
    grep -q 'Fines service is unavailable' "$BORROW_BODY_FILE" \
      || fail "abort attempt $attempt: 503 body did not name the Fines fallback: $(cat "$BORROW_BODY_FILE")"
    verify_compensated "abort attempt $attempt"
  done
  echo "PASS: ${FAULT_ATTEMPTS}/${FAULT_ATTEMPTS} borrow attempts degraded gracefully (HTTP 503, copy released, no active loan)"
  observe_fault_metrics
  wait_for_recovery "abort"
}

run_delay_scenario() {
  echo "fault-injection: applying 2s delay to Fines"
  apply_fault "$DELAY_MANIFEST"
  local code elapsed loan_id
  borrow_once
  read -r code elapsed <<< "$BORROW_RESPONSE"
  if [ "$code" = "201" ]; then
    if ! python3 - "$elapsed" <<'PY'
import sys
raise SystemExit(0 if float(sys.argv[1]) >= 1.5 else 1)
PY
    then
      fail "delay: borrow succeeded in ${elapsed}s, expected the 2s fault delay to be observable"
    fi
    loan_id="$(json_field "$BORROW_BODY_FILE" id)"
    [ -n "$loan_id" ] || fail "delay: successful borrow response had no loan id"
    return_loan "$loan_id"
    verify_compensated "delay"
    echo "PASS: delay - borrow completed in ${elapsed}s (2s Fines delay observed) and returned cleanly"
  elif [ "$code" = "503" ]; then
    grep -q 'Fines service is unavailable' "$BORROW_BODY_FILE" \
      || fail "delay: 503 body did not name the Fines fallback: $(cat "$BORROW_BODY_FILE")"
    verify_compensated "delay"
    echo "PASS: delay - borrow degraded gracefully with HTTP 503 in ${elapsed}s and compensated the copy"
  else
    fail "delay: unexpected HTTP $code: $(cat "$BORROW_BODY_FILE")"
  fi
  wait_for_recovery "delay"
}

main() {
  require_tools
  kubectl -n "$NS" get deployment fines >/dev/null 2>&1 || fail "Fines deployment is not present in namespace $NS"
  kubectl -n "$NS" get deployment circulation >/dev/null 2>&1 || fail "Circulation deployment is not present in namespace $NS"

  echo "fault-injection: acquiring tokens through Kong at $KONG"
  LIBRARIAN_TOKEN="$(fetch_token "$LIBRARIAN_USER" "$LIBRARIAN_PASSWORD")"
  MEMBER_TOKEN="$(fetch_token "$MEMBER_USER" "$MEMBER_PASSWORD")"

  local epoch isbn title
  epoch="$(date +%s)"
  isbn="978${epoch}"
  title="Resilience Fault Fixture ${epoch}"
  local create_body
  create_body="{\"title\":\"${title}\",\"author\":\"Resilience Scenario\",\"isbn\":\"${isbn}\",\"subject\":\"Resilience\",\"description\":\"Created by scripts/resilience-fault-injection.sh\"}"
  read -r code _elapsed <<< "$(request POST "${KONG}/api/catalog/books" "$LIBRARIAN_TOKEN" "$create_body" "" "$TMP_DIR/create-book.json")"
  [ "$code" = "201" ] || fail "could not create fixture book (HTTP $code): $(cat "$TMP_DIR/create-book.json")"
  BOOK_ID="$(json_field "$TMP_DIR/create-book.json" id)"
  [ -n "$BOOK_ID" ] || fail "fixture book response had no id"
  BASELINE_COPIES="$(json_field "$TMP_DIR/create-book.json" availableCopies)"
  [ -n "$BASELINE_COPIES" ] || BASELINE_COPIES="$(available_copies)"
  echo "fault-injection: fixture book $BOOK_ID with $BASELINE_COPIES available copies"

  case "$MODE" in
    abort) run_abort_scenario ;;
    delay) run_delay_scenario ;;
    all)
      run_abort_scenario
      run_delay_scenario
      ;;
  esac
  echo "fault-injection: all requested scenarios passed (faults removed, stock restored)"
}

main
