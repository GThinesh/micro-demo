#!/usr/bin/env bash
# Behavior tests for the resilience artifacts (ticket 25): YAML fields and
# scripts/resilience-*.sh exercised at their kubectl/curl CLI seam with stubs.
# No cluster required.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"

TEMP_DIRS=()
cleanup() {
  local dir
  for dir in "${TEMP_DIRS[@]:-}"; do
    [ -n "$dir" ] && rm -rf "$dir"
  done
}
trap cleanup EXIT

make_temp_dir() {
  local dir
  dir="$(mktemp -d)"
  TEMP_DIRS+=("$dir")
  printf '%s' "$dir"
}

STUB_DIR="$(make_temp_dir)"

cat > "$STUB_DIR/kubectl" <<'EOF'
#!/usr/bin/env bash
echo "kubectl $*" >> "$STUB_STATE/calls.log"
case "$*" in
  *"apply -f "*fault-fines-abort*) touch "$STUB_STATE/fault_abort" ;;
  *"delete -f "*fault-fines-abort*) rm -f "$STUB_STATE/fault_abort" ;;
  *"apply -f "*fault-fines-delay*) touch "$STUB_STATE/fault_delay" ;;
  *"delete -f "*fault-fines-delay*) rm -f "$STUB_STATE/fault_delay" ;;
  *"get deployment catalog -o jsonpath="*) echo "${STUB_DEPLOY_REPLICAS:-2}" ;;
  *"get pods -l app=catalog"*) echo "catalog-old catalog-new" ;;
  *"get hpa "*"jsonpath="*) echo "2" ;;
esac
exit 0
EOF
chmod +x "$STUB_DIR/kubectl"

cat > "$STUB_DIR/curl" <<'EOF'
#!/usr/bin/env bash
echo "curl $*" >> "$STUB_STATE/calls.log"
method="GET"; out=""; w=""; url=""; data=""
while [ $# -gt 0 ]; do
  case "$1" in
    -o) out="$2"; shift 2 ;;
    -w) w="$2"; shift 2 ;;
    -X) method="$2"; shift 2 ;;
    -H) shift 2 ;;
    -d|--data) data="$2"; shift 2 ;;
    --max-time) shift 2 ;;
    -sS|-fsS|-s|-f) shift ;;
    http://*|https://*) url="$1"; shift ;;
    *) shift ;;
  esac
done

respond() {
  local code="$1" time="$2" body="$3"
  if [ -n "$out" ]; then
    printf '%s' "$body" > "$out"
  fi
  if [ -n "$w" ]; then
    case "$w" in
      *time_total*) printf '%s %s' "$code" "$time" ;;
      *) printf '%s' "$code" ;;
    esac
  fi
}

active=0
if [ -f "$STUB_STATE/active" ]; then
  active="$(cat "$STUB_STATE/active")"
fi
book_id="11111111-1111-1111-1111-111111111111"

if [ "${STUB_CURL_CODE:-200}" != "200" ] && [[ "$url" != *"/protocol/openid-connect/token" ]]; then
  respond "$STUB_CURL_CODE" 0.010 '{"detail":"boom"}'
  exit 0
fi

case "$url" in
  *"/protocol/openid-connect/token")
    respond 200 0.010 '{"access_token":"stub-token","token_type":"Bearer"}'
    ;;
  *"/stats/prometheus")
    respond 200 0.010 'istio_requests_total{destination_service="fines.dev.svc.cluster.local",response_code="500"} 3'
    ;;
  *"/api/catalog/books"*)
    if [ "$method" = "POST" ]; then
      respond 201 0.020 "{\"id\":\"${book_id}\",\"availableCopies\":3}"
    else
      respond 200 0.010 "{\"id\":\"${book_id}\",\"availableCopies\":$((3 - active))}"
    fi
    ;;
  *"/api/circulation/loans"*)
    if [ "$method" = "POST" ] && [[ "$url" == *"/return"* ]]; then
      if [ "$active" -gt 0 ]; then active=$((active - 1)); fi
      printf '%s' "$active" > "$STUB_STATE/active"
      respond 200 0.020 '{"id":"loan-1","status":"RETURNED"}'
    elif [ "$method" = "POST" ]; then
      if [ "${STUB_FAULT_BROKEN:-0}" = "1" ]; then
        active=$((active + 1)); printf '%s' "$active" > "$STUB_STATE/active"
        respond 201 0.050 '{"id":"loan-broken"}'
      elif [ -f "$STUB_STATE/fault_abort" ]; then
        respond 503 0.050 '{"detail":"Fines service is unavailable"}'
      elif [ -f "$STUB_STATE/fault_delay" ]; then
        active=$((active + 1)); printf '%s' "$active" > "$STUB_STATE/active"
        respond 201 2.100 '{"id":"loan-delayed"}'
      else
        active=$((active + 1)); printf '%s' "$active" > "$STUB_STATE/active"
        respond 201 0.050 "{\"id\":\"loan-${active}\"}"
      fi
    else
      if [ "$active" -gt 0 ]; then
        respond 200 0.010 "[{\"id\":\"loan-1\",\"bookId\":\"${book_id}\",\"status\":\"ACTIVE\"}]"
      else
        respond 200 0.010 '[]'
      fi
    fi
    ;;
  *"/api/catalog/books/"*)
    respond 200 0.010 "{\"id\":\"${book_id}\",\"availableCopies\":$((3 - active))}"
    ;;
  *)
    if [ "${STUB_CURL_CODE:-200}" = "200" ]; then
      respond 200 0.010 '{"ok":true}'
    else
      respond "${STUB_CURL_CODE:-200}" 0.010 '{"detail":"boom"}'
    fi
    ;;
esac
exit 0
EOF
chmod +x "$STUB_DIR/curl"

new_case() {
  STATE_DIR="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

calls() { cat "$STATE_DIR/calls.log" 2>/dev/null || true; }
output() { cat "$OUT"; }
contains() { printf '%s\n' "$1" | grep -qF -- "$2"; }

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT"
  echo "  calls:"
  calls | sed 's/^/    /'
}

test_manifests_have_expected_fields() {
  python3 - "$ROOT" <<'PY'
import pathlib
import sys
import yaml

root = pathlib.Path(sys.argv[1])

def load(path):
    docs = [doc for doc in yaml.safe_load_all((root / path).read_text(encoding="utf-8")) if doc]
    assert docs, f"{path} has no YAML documents"
    return docs

def first(path):
    return load(path)[0]

abort = first("platform/resilience/fault-fines-abort.yaml")
assert abort["apiVersion"].startswith("networking.istio.io/"), abort["apiVersion"]
assert abort["kind"] == "VirtualService"
assert abort["metadata"]["namespace"] == "dev"
assert "fines.dev.svc.cluster.local" in abort["spec"]["hosts"]
http = abort["spec"]["http"][0]
assert http["fault"]["abort"]["percentage"]["value"] == 100
assert http["fault"]["abort"]["httpStatus"] == 500
assert http["route"][0]["destination"]["host"] == "fines.dev.svc.cluster.local"

delay = first("platform/resilience/fault-fines-delay.yaml")
assert delay["kind"] == "VirtualService"
http = delay["spec"]["http"][0]
assert http["fault"]["delay"]["percentage"]["value"] == 100
assert http["fault"]["delay"]["fixedDelay"] == "2s"

fines_dr = first("platform/resilience/fines-resilience.yaml")
assert fines_dr["kind"] == "DestinationRule"
assert fines_dr["spec"]["host"] == "fines.dev.svc.cluster.local"
policy = fines_dr["spec"]["trafficPolicy"]
assert policy["outlierDetection"]["consecutive5xxErrors"] == 3
assert policy["outlierDetection"]["baseEjectionTime"] == "30s"
assert policy["connectionPool"]["tcp"]["connectTimeout"] == "1s"
assert policy["connectionPool"]["http"]["http1MaxPendingRequests"] == 50

catalog_dr = first("platform/resilience/catalog-resilience.yaml")
assert catalog_dr["kind"] == "DestinationRule"
assert catalog_dr["spec"]["host"] == "catalog.dev.svc.cluster.local"
assert catalog_dr["spec"]["trafficPolicy"]["outlierDetection"]["consecutive5xxErrors"] == 3
PY
}

test_fault_injection_abort_and_delay_graceful() {
  new_case
  env PATH="$STUB_DIR:$PATH" STUB_STATE="$STATE_DIR" \
    FAULT_PROPAGATION_SECONDS=0 RECOVERY_INTERVAL=0 \
    bash "$ROOT/scripts/resilience-fault-injection.sh" all > "$OUT" 2>&1
  local status=$?
  local text; text="$(output)"
  local logs; logs="$(calls)"
  if [ "$status" -eq 0 ] \
    && contains "$text" "PASS: 3/3 borrow attempts degraded gracefully" \
    && contains "$text" "delay - borrow completed in 2.100s" \
    && contains "$text" "PASS: abort recovery" \
    && contains "$text" "PASS: delay recovery" \
    && contains "$text" "observed Fines HTTP 500 traffic" \
    && contains "$text" "all requested scenarios passed" \
    && contains "$logs" "apply -f" \
    && contains "$logs" "fault-fines-abort.yaml" \
    && contains "$logs" "fault-fines-delay.yaml" \
    && contains "$logs" "delete -f"; then
    return 0
  fi
  diagnose
  return 1
}

test_fault_injection_fails_when_degradation_missing() {
  new_case
  env PATH="$STUB_DIR:$PATH" STUB_STATE="$STATE_DIR" \
    FAULT_PROPAGATION_SECONDS=0 RECOVERY_INTERVAL=0 STUB_FAULT_BROKEN=1 \
    bash "$ROOT/scripts/resilience-fault-injection.sh" abort > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "expected graceful HTTP 503"; then
    return 0
  fi
  diagnose
  return 1
}

test_pod_kill_reroutes_with_zero_failures() {
  new_case
  env PATH="$STUB_DIR:$PATH" STUB_STATE="$STATE_DIR" \
    POD_KILL_DURATION=1 POD_KILL_DELAY=0.2 POD_KILL_INTERVAL=0.1 \
    bash "$ROOT/scripts/resilience-pod-kill.sh" catalog > "$OUT" 2>&1
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "PASS: pod-kill - 0 failures" \
    && contains "$(calls)" "delete pod catalog-old"; then
    return 0
  fi
  diagnose
  return 1
}

test_pod_kill_fails_on_request_errors() {
  new_case
  env PATH="$STUB_DIR:$PATH" STUB_STATE="$STATE_DIR" STUB_CURL_CODE=500 \
    POD_KILL_DURATION=1 POD_KILL_DELAY=0.2 POD_KILL_INTERVAL=0.1 \
    bash "$ROOT/scripts/resilience-pod-kill.sh" catalog > "$OUT" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "requests failed while killing pod"; then
    return 0
  fi
  diagnose
  return 1
}

PASS=0
FAIL=0
run_test_case() {
  local name="$1" test_fn="$2"
  if "$test_fn"; then
    echo "PASS: $name"
    PASS=$((PASS + 1))
  else
    echo "FAIL: $name"
    FAIL=$((FAIL + 1))
  fi
}

run_test_case "fault-injection manifests define abort/delay and destination policies" test_manifests_have_expected_fields
run_test_case "fault-injection script proves abort/delay degradation, compensation and recovery" test_fault_injection_abort_and_delay_graceful
run_test_case "fault-injection script fails when borrow does not degrade" test_fault_injection_fails_when_degradation_missing
run_test_case "pod-kill script proves zero failed requests during replacement" test_pod_kill_reroutes_with_zero_failures
run_test_case "pod-kill script fails when requests fail" test_pod_kill_fails_on_request_errors

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
