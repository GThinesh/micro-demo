#!/usr/bin/env bash
# Induces a Fines HTTP 500 fault and drives borrow traffic to exercise the
# ticket 27 alerts end to end: firing at Alertmanager, visible email in
# Mailpit, then clearing after the fault is removed.
# Usage: alerts-scenario.sh borrow-saga|circuit-open|slo-burn|all|status|cleanup
# Env overrides: KONG_URL, ALERTS_ALERTMANAGER_URL, ALERTS_PROMETHEUS_URL,
# ALERTS_MAILPIT_URL, ALERTS_SINK_EMAIL, BOOK_ID, MEMBER_TOKEN,
# ALERTS_POLL_INTERVAL_SECONDS, ALERTS_ALERT_TIMEOUT_SECONDS,
# ALERTS_TRAFFIC_INTERVAL_SECONDS, ALERTS_FAULT_SETTLE_SECONDS.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

KONG_URL="${KONG_URL:-http://localhost:8000}"
ALERTMANAGER_URL="${ALERTS_ALERTMANAGER_URL:-}"
PROMETHEUS_URL="${ALERTS_PROMETHEUS_URL:-}"
MAILPIT_URL="${ALERTS_MAILPIT_URL:-$KONG_URL/mailpit}"
SINK_EMAIL="${ALERTS_SINK_EMAIL:-alerts@library.test}"
POLL_INTERVAL="${ALERTS_POLL_INTERVAL_SECONDS:-5}"
ALERT_TIMEOUT="${ALERTS_ALERT_TIMEOUT_SECONDS:-420}"
TRAFFIC_INTERVAL="${ALERTS_TRAFFIC_INTERVAL_SECONDS:-1}"
FAULT_SETTLE="${ALERTS_FAULT_SETTLE_SECONDS:-5}"
FAULT_FILE="platform/observability/alerts/scenarios/fines-fault-500.yaml"

PF_PIDS=()
TRAFFIC_PID=""
FAULT_ACTIVE=0

stop_traffic() {
  if [ -n "$TRAFFIC_PID" ]; then
    kill "$TRAFFIC_PID" 2>/dev/null || true
    wait "$TRAFFIC_PID" 2>/dev/null || true
    TRAFFIC_PID=""
  fi
}

remove_fault() {
  kubectl delete -f "$FAULT_FILE" --ignore-not-found >/dev/null 2>&1 || true
  FAULT_ACTIVE=0
}

cleanup() {
  stop_traffic
  if [ "$FAULT_ACTIVE" = 1 ]; then
    remove_fault
  fi
  local pid
  for pid in "${PF_PIDS[@]:-}"; do
    [ -n "$pid" ] && kill "$pid" 2>/dev/null || true
  done
}
trap cleanup EXIT

fail() {
  echo "alerts-scenario: $*" >&2
  exit 1
}

usage() {
  cat <<'EOF'
usage: alerts-scenario.sh <command>
  borrow-saga   induce Fines 500, wait for BorrowSagaFailureRateHigh + Mailpit, clear fault, wait resolved
  circuit-open  induce Fines 500, wait for CircuitBreakerOpen + Mailpit, clear fault, wait resolved
  slo-burn      induce Fines 500, wait for BorrowSagaErrorBudgetBurn + Mailpit, clear fault, wait resolved
  all           exercise all three required alerts with one induced Fines fault
  status        show active alerts from Alertmanager and Mailpit messages to the sink
  cleanup       delete the scenario fault injection
EOF
}

ensure_port_forwards() {
  if [ -z "$ALERTMANAGER_URL" ]; then
    kubectl -n observability port-forward svc/alertmanager 19093:9093 --address=127.0.0.1 >/dev/null 2>&1 &
    PF_PIDS+=("$!")
    ALERTMANAGER_URL="http://127.0.0.1:19093"
    sleep 1
  fi
  if [ -z "$PROMETHEUS_URL" ]; then
    kubectl -n observability port-forward svc/prometheus 19090:9090 --address=127.0.0.1 >/dev/null 2>&1 &
    PF_PIDS+=("$!")
    PROMETHEUS_URL="http://127.0.0.1:19090"
    sleep 1
  fi
}

get_token() {
  if [ -n "${MEMBER_TOKEN:-}" ]; then
    printf '%s' "$MEMBER_TOKEN"
    return 0
  fi
  local response
  response="$(curl -sS -X POST "$KONG_URL/auth/realms/library/protocol/openid-connect/token" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data-urlencode 'client_id=library-spa' \
    --data-urlencode 'grant_type=password' \
    --data-urlencode 'username=member1' \
    --data-urlencode 'password=member-demo-pass')" || return 1
  if command -v python3 >/dev/null 2>&1; then
    python3 -c 'import json,sys; print(json.load(sys.stdin)["access_token"])' <<< "$response"
  else
    printf '%s' "$response" | sed -n 's/.*"access_token" *: *"\([^"]*\)".*/\1/p'
  fi
}

fetch_book_id() {
  local token="$1"
  if [ -n "${BOOK_ID:-}" ]; then
    printf '%s' "$BOOK_ID"
    return 0
  fi
  local response
  response="$(curl -sS "$KONG_URL/api/bff/catalog/books" -H "Authorization: Bearer $token")" || return 1
  if command -v python3 >/dev/null 2>&1; then
    python3 -c '
import json, sys
data = json.load(sys.stdin)
if isinstance(data, dict):
    for key in ("books", "content", "items"):
        if isinstance(data.get(key), list):
            data = data[key]
            break
if isinstance(data, list):
    for item in data:
        if isinstance(item, dict) and item.get("id"):
            print(item["id"])
            raise SystemExit(0)
raise SystemExit(1)
' <<< "$response"
  else
    printf '%s' "$response" | sed -n 's/.*"id" *: *"\([^"]*\)".*/\1/p' | head -1
  fi
}

alert_is_active() {
  local name="$1" body
  body="$(curl -sS --get "$ALERTMANAGER_URL/api/v2/alerts" \
    --data-urlencode "filter=alertname=\"$name\"" 2>/dev/null)" || return 1
  if command -v python3 >/dev/null 2>&1; then
    python3 -c '
import json, sys
name, raw = sys.argv[1], sys.argv[2]
try:
    alerts = json.loads(raw)
except Exception:
    raise SystemExit(1)
if isinstance(alerts, dict):
    alerts = alerts.get("data") or []
for alert in alerts or []:
    labels = alert.get("labels") or {}
    state = (alert.get("status") or {}).get("state", "")
    if labels.get("alertname") == name and state == "active":
        raise SystemExit(0)
raise SystemExit(1)
' "$name" "$body"
  else
    printf '%s' "$body" | grep -q "\"alertname\":\"$name\""
  fi
}

alert_is_absent() {
  local name="$1" body
  body="$(curl -sS --get "$ALERTMANAGER_URL/api/v2/alerts" \
    --data-urlencode "filter=alertname=\"$name\"" 2>/dev/null)" || return 1
  if command -v python3 >/dev/null 2>&1; then
    python3 -c '
import json, sys
name, raw = sys.argv[1], sys.argv[2]
try:
    alerts = json.loads(raw)
except Exception:
    raise SystemExit(1)
if isinstance(alerts, dict):
    alerts = alerts.get("data") or []
for alert in alerts or []:
    labels = alert.get("labels") or {}
    state = (alert.get("status") or {}).get("state", "")
    if labels.get("alertname") == name and state == "active":
        raise SystemExit(1)
raise SystemExit(0)
' "$name" "$body"
  else
    ! printf '%s' "$body" | grep -q "\"alertname\":\"$name\""
  fi
}

sink_has_message() {
  local alert="$1" phase="$2" body
  body="$(curl -sS --get "$MAILPIT_URL/api/v1/search" \
    --data-urlencode "query=to:\"$SINK_EMAIL\" $alert" \
    --data-urlencode "limit=100" 2>/dev/null)" || return 1
  if command -v python3 >/dev/null 2>&1; then
    python3 -c '
import json, sys
alert, phase, raw = sys.argv[1], sys.argv[2].upper(), sys.argv[3]
try:
    data = json.loads(raw)
except Exception:
    raise SystemExit(1)
messages = data.get("messages") or data.get("Messages") or []
for message in messages:
    subject = message.get("Subject") or message.get("subject") or ""
    if alert in subject and phase in subject.upper():
        raise SystemExit(0)
raise SystemExit(1)
' "$alert" "$phase" "$body"
  else
    printf '%s' "$body" | grep -q "$alert" && printf '%s' "$body" | grep -qi "$phase"
  fi
}

wait_for_state() {
  local alert="$1" phase="$2" kind="$3"
  local start now
  start="$(date +%s)"
  while :; do
    if [ "$kind" = "active" ] && alert_is_active "$alert"; then
      echo "alerts-scenario: ${alert} is firing in Alertmanager"
      return 0
    fi
    if [ "$kind" = "absent" ] && alert_is_absent "$alert"; then
      echo "alerts-scenario: ${alert} cleared in Alertmanager"
      return 0
    fi
    now="$(date +%s)"
    if [ $((now - start)) -ge "$ALERT_TIMEOUT" ]; then
      echo "alerts-scenario: timed out waiting for ${alert} to become ${kind}" >&2
      return 1
    fi
    sleep "$POLL_INTERVAL"
  done
}

wait_for_sink() {
  local alert="$1" phase="$2"
  local start now
  start="$(date +%s)"
  while :; do
    if sink_has_message "$alert" "$phase"; then
      echo "alerts-scenario: ${alert} ${phase} email is visible in Mailpit for ${SINK_EMAIL}"
      return 0
    fi
    now="$(date +%s)"
    if [ $((now - start)) -ge "$ALERT_TIMEOUT" ]; then
      echo "alerts-scenario: timed out waiting for ${alert} ${phase} email in Mailpit" >&2
      return 1
    fi
    sleep "$POLL_INTERVAL"
  done
}

apply_fault() {
  kubectl apply -f "$FAULT_FILE" >/dev/null
  FAULT_ACTIVE=1
  echo "alerts-scenario: applied Fines HTTP 500 fault (${FAULT_FILE})"
}

start_traffic() {
  local token="$1" book_id="$2" attempt=0
  (
    while true; do
      attempt=$((attempt + 1))
      curl -sS -o /dev/null -m 10 -X POST "$KONG_URL/api/bff/circulation/loans" \
        -H "Authorization: Bearer $token" \
        -H 'Content-Type: application/json' \
        -H "Idempotency-Key: alerts-scenario-$$-${attempt}-$(date +%s)" \
        -d "{\"bookId\":\"${book_id}\"}" >/dev/null 2>&1 || true
      sleep "$TRAFFIC_INTERVAL"
    done
  ) &
  TRAFFIC_PID=$!
  echo "alerts-scenario: driving borrow traffic through ${KONG_URL}/api/bff/circulation/loans (book ${book_id})"
}

run_scenario() {
  local alerts=("$@")
  ensure_port_forwards
  local token book_id
  token="$(get_token)" || fail "could not obtain member1 token from Kong"
  [ -n "$token" ] || fail "empty member1 token"
  book_id="$(fetch_book_id "$token")" || fail "could not resolve a catalog book id (set BOOK_ID)"
  [ -n "$book_id" ] || fail "no catalog book id found (set BOOK_ID)"

  apply_fault
  if [ "$FAULT_SETTLE" != "0" ]; then
    sleep "$FAULT_SETTLE"
  fi
  start_traffic "$token" "$book_id"

  local alert
  for alert in "${alerts[@]}"; do
    wait_for_state "$alert" firing active || fail "alert ${alert} did not fire"
    wait_for_sink "$alert" FIRING || fail "sink email for ${alert} not found"
  done

  stop_traffic
  remove_fault
  echo "alerts-scenario: fault removed; waiting for alerts to clear"

  for alert in "${alerts[@]}"; do
    wait_for_state "$alert" resolved absent || fail "alert ${alert} did not clear"
    wait_for_sink "$alert" RESOLVED || fail "resolved sink email for ${alert} not found"
  done

  echo "alerts-scenario: ${alerts[*]} fired, appeared in Mailpit (${SINK_EMAIL}), and cleared after removing the fault"
}

command="${1:-}"
case "$command" in
  borrow-saga|saga)
    run_scenario BorrowSagaFailureRateHigh
    ;;
  circuit-open|circuit)
    run_scenario CircuitBreakerOpen
    ;;
  slo-burn|slo)
    run_scenario BorrowSagaErrorBudgetBurn
    ;;
  all)
    run_scenario BorrowSagaFailureRateHigh CircuitBreakerOpen BorrowSagaErrorBudgetBurn
    ;;
  status)
    ensure_port_forwards
    echo "alerts-scenario: active alerts from Alertmanager (${ALERTMANAGER_URL}):"
    curl -sS "$ALERTMANAGER_URL/api/v2/alerts" || true
    echo
    echo "alerts-scenario: Mailpit messages to ${SINK_EMAIL}:"
    curl -sS --get "$MAILPIT_URL/api/v1/search" \
      --data-urlencode "query=to:\"$SINK_EMAIL\"" \
      --data-urlencode "limit=20" || true
    echo
    ;;
  cleanup)
    remove_fault
    echo "alerts-scenario: scenario fault removed"
    ;;
  -h|--help|"")
    usage
    [ -n "$command" ] || exit 2
    ;;
  *)
    echo "alerts-scenario: unknown command '$command'" >&2
    usage >&2
    exit 2
    ;;
esac
