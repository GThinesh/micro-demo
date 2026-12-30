#!/usr/bin/env bash
# Behavior and static tests for ticket 27: Alertmanager rules + Mailpit sink.
# Runs without a cluster using stubbed kubectl/curl and `kubectl kustomize`.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REAL_KUBECTL="$(command -v kubectl 2>/dev/null || true)"
ORIG_PATH="$PATH"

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
#!/bin/sh
printf 'kubectl %s\n' "$*" >> "$STUB_STATE/calls.log"
case "$*" in
  "get namespace observability")
    if [ "${STUB_MISSING_NS:-0}" = 1 ]; then exit 1; fi
    exit 0
    ;;
  *"get deployment prometheus"*)
    if [ "${STUB_MISSING_PROM:-0}" = 1 ]; then exit 1; fi
    exit 0
    ;;
  *"get deployment mailpit"*)
    if [ "${STUB_MISSING_MAILPIT:-0}" = 1 ]; then exit 1; fi
    exit 0
    ;;
  *"apply -f platform/observability/alerts/scenarios/fines-fault-500.yaml"*)
    touch "$STUB_STATE/fault"
    exit 0
    ;;
  *"delete -f platform/observability/alerts/scenarios/fines-fault-500.yaml"*)
    rm -f "$STUB_STATE/fault"
    touch "$STUB_STATE/cleared"
    exit 0
    ;;
  *"delete -k platform/observability/alerts"*)
    if [ "${STUB_DELETE_FAIL:-0}" = 1 ]; then exit 1; fi
    exit 0
    ;;
esac
exit 0
EOF
chmod +x "$STUB_DIR/kubectl"

cat > "$STUB_DIR/curl" <<'EOF'
#!/bin/sh
printf 'curl %s\n' "$*" >> "$STUB_STATE/calls.log"
args="$*"
case "$args" in
  *"/auth/realms/library/protocol/openid-connect/token"*)
    echo '{"access_token":"stub-member-token","token_type":"Bearer","expires_in":300}'
    ;;
  *"/api/bff/catalog/books"*)
    if [ "${STUB_NO_BOOKS:-0}" = 1 ]; then
      echo '[]'
    else
      echo '[{"id":"11111111-1111-1111-1111-111111111111","title":"Stub Book"}]'
    fi
    ;;
  *"/api/bff/circulation/loans"*)
    exit 0
    ;;
  *"/api/v2/alerts"*)
    if [ -f "$STUB_STATE/cleared" ] && [ ! -f "$STUB_STATE/fault" ]; then
      echo '[]'
    else
      echo '[{"labels":{"alertname":"BorrowSagaFailureRateHigh","severity":"critical","service":"circulation"},"status":{"state":"active"}},{"labels":{"alertname":"CircuitBreakerOpen","severity":"critical","service":"circulation"},"status":{"state":"active"}},{"labels":{"alertname":"BorrowSagaErrorBudgetBurn","severity":"critical","service":"circulation"},"status":{"state":"active"}}]'
    fi
    ;;
  *"/mailpit/api/v1/search"*)
    if [ -f "$STUB_STATE/cleared" ] && [ ! -f "$STUB_STATE/fault" ]; then
      echo '{"messages":[{"Subject":"[FIRING] BorrowSagaFailureRateHigh (critical)"},{"Subject":"[FIRING] CircuitBreakerOpen (critical)"},{"Subject":"[FIRING] BorrowSagaErrorBudgetBurn (critical)"},{"Subject":"[RESOLVED] BorrowSagaFailureRateHigh (critical)"},{"Subject":"[RESOLVED] CircuitBreakerOpen (critical)"},{"Subject":"[RESOLVED] BorrowSagaErrorBudgetBurn (critical)"}]}'
    else
      echo '{"messages":[{"Subject":"[FIRING] BorrowSagaFailureRateHigh (critical)"},{"Subject":"[FIRING] CircuitBreakerOpen (critical)"},{"Subject":"[FIRING] BorrowSagaErrorBudgetBurn (critical)"}]}'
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

run_script() {
  local script="$1"
  shift
  local env_args=()
  while [ $# -gt 0 ] && [ "$1" != "--" ]; do
    env_args+=("$1")
    shift
  done
  if [ "${1:-}" = "--" ]; then shift; fi
  env PATH="$STUB_DIR:$ORIG_PATH" STUB_STATE="$STATE_DIR" \
    ALERTS_ALERTMANAGER_URL=http://alertmanager.test \
    ALERTS_PROMETHEUS_URL=http://prometheus.test \
    ALERTS_MAILPIT_URL=http://mailpit.test/mailpit \
    ALERTS_POLL_INTERVAL_SECONDS=0 \
    ALERTS_ALERT_TIMEOUT_SECONDS=5 \
    ALERTS_TRAFFIC_INTERVAL_SECONDS=0.2 \
    ALERTS_FAULT_SETTLE_SECONDS=0 \
    "${env_args[@]}" bash "$ROOT/scripts/$script" "$@" > "$OUT" 2>&1
}

calls() {
  cat "$STATE_DIR/calls.log" 2>/dev/null || true
}

output() {
  cat "$OUT" 2>/dev/null || true
}

contains() {
  printf '%s\n' "$1" | grep -qF -- "$2"
}

contains_i() {
  printf '%s\n' "$1" | grep -qi -- "$2"
}

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT" 2>/dev/null || true
  echo "  calls (tail):"
  calls | tail -40 | sed 's/^/    /'
}

render() {
  local path="$1" out="$2"
  "$REAL_KUBECTL" kustomize "$ROOT/$path" > "$out" 2>"$out.err"
}

test_alerts_up_applies_and_restarts() {
  new_case
  run_script alerts-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "Alertmanager ready" \
    && contains "$(calls)" "kubectl apply -k platform/observability/alerts" \
    && contains "$(calls)" "kubectl -n observability rollout restart deployment/alertmanager" \
    && contains "$(calls)" "kubectl -n observability rollout restart deployment/prometheus" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/alertmanager" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/prometheus" \
    && contains "$(output)" "alerts@library.test"; then
    return 0
  fi
  diagnose
  return 1
}

test_alerts_up_requires_namespace() {
  new_case
  run_script alerts-up.sh STUB_MISSING_NS=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "observability-up.sh first"; then
    return 0
  fi
  diagnose
  return 1
}

test_alerts_up_requires_prometheus() {
  new_case
  run_script alerts-up.sh STUB_MISSING_PROM=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "Prometheus is not deployed"; then
    return 0
  fi
  diagnose
  return 1
}

test_alerts_up_requires_mailpit() {
  new_case
  run_script alerts-up.sh STUB_MISSING_MAILPIT=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "Mailpit sink is not deployed"; then
    return 0
  fi
  diagnose
  return 1
}

test_alerts_down_deletes_and_restarts_prometheus() {
  new_case
  run_script alerts-down.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "kubectl delete -k platform/observability/alerts --ignore-not-found" \
    && contains "$(calls)" "kubectl -n observability rollout restart deployment/prometheus" \
    && contains "$(output)" "alerting layer removed"; then
    return 0
  fi
  diagnose
  return 1
}

test_alerts_down_reports_failure() {
  new_case
  run_script alerts-down.sh STUB_DELETE_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "failed to delete alerts kustomization"; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_borrow_saga_fires_observes_and_clears() {
  new_case
  run_script alerts-scenario.sh -- borrow-saga
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "/auth/realms/library/protocol/openid-connect/token" \
    && contains "$(calls)" "/api/bff/catalog/books" \
    && contains "$(calls)" "kubectl apply -f platform/observability/alerts/scenarios/fines-fault-500.yaml" \
    && contains "$(calls)" "/api/bff/circulation/loans" \
    && contains "$(calls)" "/api/v2/alerts" \
    && contains "$(calls)" "/mailpit/api/v1/search" \
    && contains "$(calls)" "kubectl delete -f platform/observability/alerts/scenarios/fines-fault-500.yaml" \
    && contains "$(output)" "BorrowSagaFailureRateHigh is firing" \
    && contains "$(output)" "FIRING email is visible in Mailpit" \
    && contains "$(output)" "cleared in Alertmanager" \
    && contains "$(output)" "RESOLVED email is visible in Mailpit" \
    && [ ! -f "$STATE_DIR/fault" ] \
    && [ -f "$STATE_DIR/cleared" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_all_exercises_three_required_alerts() {
  new_case
  run_script alerts-scenario.sh -- all
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "BorrowSagaFailureRateHigh is firing" \
    && contains "$(output)" "CircuitBreakerOpen is firing" \
    && contains "$(output)" "BorrowSagaErrorBudgetBurn is firing" \
    && contains "$(output)" "fired, appeared in Mailpit" \
    && contains "$(output)" "cleared after removing the fault"; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_fails_cleanly_without_book() {
  new_case
  run_script alerts-scenario.sh STUB_NO_BOOKS=1 -- borrow-saga
  local status=$?
  if [ "$status" -ne 0 ] \
    && contains "$(output)" "could not resolve a catalog book id" \
    && ! contains "$(calls)" "kubectl apply -f platform/observability/alerts/scenarios/fines-fault-500.yaml"; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_cleanup_removes_fault() {
  new_case
  touch "$STATE_DIR/fault"
  run_script alerts-scenario.sh -- cleanup
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "kubectl delete -f platform/observability/alerts/scenarios/fines-fault-500.yaml" \
    && contains "$(output)" "scenario fault removed" \
    && [ ! -f "$STATE_DIR/fault" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_status_lists_alerts_and_sink() {
  new_case
  run_script alerts-scenario.sh -- status
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "curl -sS http://alertmanager.test/api/v2/alerts" \
    && contains "$(calls)" "http://mailpit.test/mailpit/api/v1/search" \
    && contains "$(output)" "active alerts from Alertmanager" \
    && contains "$(output)" "Mailpit messages"; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_rejects_unknown_command() {
  new_case
  run_script alerts-scenario.sh -- nonsense
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "unknown command 'nonsense'"; then
    return 0
  fi
  diagnose
  return 1
}

test_static_alerts_manifests_and_rules() {
  new_case
  local alerts="$STATE_DIR/alerts.yaml" full="$STATE_DIR/full.yaml"
  render platform/observability/alerts "$alerts" || { diagnose; return 1; }
  render platform/observability/profiles/full "$full" || { diagnose; return 1; }
  if ! python3 - "$ROOT" "$alerts" "$full" <<'PY'
import os
import sys
import yaml

root, alerts_path, full_path = sys.argv[1:4]

def load(path):
    with open(path, encoding="utf-8") as handle:
        return [d for d in yaml.safe_load_all(handle) if d]

alerts = load(alerts_path)
full = load(full_path)

def by_kind(docs, kind):
    return {d["metadata"]["name"]: d for d in docs if d.get("kind") == kind}

deployments = by_kind(alerts, "Deployment")
assert "alertmanager" in deployments
am = deployments["alertmanager"]
am_resources = am["spec"]["template"]["spec"]["containers"][0]["resources"]
assert am_resources["requests"]["memory"] == "32Mi"
assert am_resources["limits"]["memory"] == "96Mi"
assert "alertmanager" in by_kind(alerts, "Service")
configmaps = by_kind(alerts, "ConfigMap")
assert "alertmanager-config" in configmaps
assert "prometheus-alert-rules" in configmaps

# Alertmanager routes to Mailpit SMTP with resolved notifications.
am_cfg = yaml.safe_load(configmaps["alertmanager-config"]["data"]["alertmanager.yml"])
assert am_cfg["global"]["smtp_smarthost"] == "mailpit.mailpit.svc.cluster.local:1025"
assert am_cfg["global"]["smtp_require_tls"] is False
route = am_cfg["route"]
assert route["receiver"] == "mailpit"
assert set(route["group_by"]) == {"alertname", "service", "severity"}
receivers = {r["name"]: r for r in am_cfg["receivers"]}
email = receivers["mailpit"]["email_configs"][0]
assert email["to"] == "alerts@library.test"
assert email["smarthost"] == "mailpit.mailpit.svc.cluster.local:1025"
assert email["require_tls"] is False
assert email["send_resolved"] is True
assert "{{ .Status | toUpper }}" in email["subject"]
assert "{{ .GroupLabels.alertname }}" in email["subject"]
assert ".Annotations.summary" in email["text"]

# Rules: required three plus supporting alerts, all with severity and runbook.
rules_doc = yaml.safe_load(configmaps["prometheus-alert-rules"]["data"]["alerts.yml"])
rules = {}
for group in rules_doc["groups"]:
    for rule in group["rules"]:
        rules[rule["alert"]] = rule

required = {
    "BorrowSagaFailureRateHigh",
    "CircuitBreakerOpen",
    "BorrowSagaErrorBudgetBurn",
}
supporting = {
    "ServiceDown",
    "HighHttpErrorRate",
    "HighRequestLatencyP95",
    "DlqMessagesDetected",
    "ConsumerLagHigh",
}
missing = (required | supporting) - set(rules)
assert not missing, f"missing alert rules: {missing}"

for name, rule in rules.items():
    expr = rule.get("expr")
    assert isinstance(expr, str) and expr.strip(), f"{name} has no expr"
    assert expr.count("(") == expr.count(")"), f"{name} has unbalanced parentheses"
    assert rule.get("labels", {}).get("severity") in {"critical", "warning"}, f"{name} severity missing"
    annotations = rule.get("annotations", {})
    assert annotations.get("summary"), f"{name} missing summary"
    assert annotations.get("runbook"), f"{name} missing runbook"

assert "0.10" in rules["BorrowSagaFailureRateHigh"]["expr"]
assert 'method="POST"' in rules["BorrowSagaFailureRateHigh"]["expr"]
assert 'status=~"5.."' in rules["BorrowSagaFailureRateHigh"]["expr"]
assert "resilience4j_circuitbreaker_state" in rules["CircuitBreakerOpen"]["expr"]
assert 'state="open"' in rules["CircuitBreakerOpen"]["expr"]
assert "0.01" in rules["BorrowSagaErrorBudgetBurn"]["expr"]
assert "14.4" in rules["BorrowSagaErrorBudgetBurn"]["expr"]
assert "kafka_topic_partition_current_offset" in rules["DlqMessagesDetected"]["expr"]
assert ".*[.]dlq" in rules["DlqMessagesDetected"]["expr"]
assert "up{job=~" in rules["ServiceDown"]["expr"]
assert "0.05" in rules["HighHttpErrorRate"]["expr"]
assert "histogram_quantile(0.95" in rules["HighRequestLatencyP95"]["expr"]
assert "kafka_consumergroup_lag" in rules["ConsumerLagHigh"]["expr"]

# Runbook anchors referenced by every rule exist in the tour doc.
with open(os.path.join(root, "docs/observability-alerts-tour.md"), encoding="utf-8") as handle:
    tour = handle.read()
for name, rule in rules.items():
    runbook = rule["annotations"]["runbook"]
    assert runbook.startswith("docs/observability-alerts-tour.md#"), f"{name} runbook path: {runbook}"
    anchor = runbook.split("#", 1)[1]
    assert f'id="{anchor}"' in tour, f"{name} runbook anchor #{anchor} missing from tour doc"

# Prometheus (full profile) mounts the optional rules ConfigMap and alerts to Alertmanager.
full_docs = full
full_cms = by_kind(full_docs, "ConfigMap")
prom_cfg = full_cms["prometheus-config"]["data"]["prometheus.yml"]
assert "rule_files:" in prom_cfg
assert "/etc/prometheus/rules/*.yml" in prom_cfg
assert "alertmanager:9093" in prom_cfg
prom_dep = by_kind(full_docs, "Deployment")["prometheus"]
volumes = {v["name"]: v for v in prom_dep["spec"]["template"]["spec"]["volumes"]}
assert volumes["rules"]["configMap"]["name"] == "prometheus-alert-rules"
assert volumes["rules"]["configMap"].get("optional") is True

# Base observability layer does not embed the alerts layer (toggle separately).
with open(os.path.join(root, "platform/observability/base/kustomization.yaml"), encoding="utf-8") as handle:
    base_kustomization = handle.read()
assert "alerts" not in base_kustomization

# Budget: full + alerts <= 1.25 GiB.
def mem_mib(value):
    value = str(value)
    if value.endswith("Mi"):
        return int(value[:-2])
    raise AssertionError(f"unexpected memory unit: {value}")

def total_limits(docs):
    total = 0
    for deployment in by_kind(docs, "Deployment").values():
        for container in deployment["spec"]["template"]["spec"]["containers"]:
            total += mem_mib(container["resources"]["limits"]["memory"])
    return total

total = total_limits(full_docs) + total_limits(alerts)
assert total <= 1280, f"full + alerts memory limit {total}Mi exceeds 1280Mi budget"

# Fault-injection scenario manifest.
fault_path = os.path.join(root, "platform/observability/alerts/scenarios/fines-fault-500.yaml")
with open(fault_path, encoding="utf-8") as handle:
    fault = yaml.safe_load(handle)
assert fault["kind"] == "VirtualService"
assert fault["metadata"]["namespace"] == "dev"
assert "fines" in fault["spec"]["hosts"]
assert "waypoint" in fault["spec"]["gateways"]
http = fault["spec"]["http"][0]
assert http["fault"]["abort"]["percentage"]["value"] == 100
assert http["fault"]["abort"]["httpStatus"] == 500

print("STATIC RULES=%d REQUIRED=%d FULL+ALERTS=%dMi BUDGET=1280Mi" % (len(rules), len(required), total))
PY
  then
    diagnose
    return 1
  fi
  return 0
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

if [ -z "$REAL_KUBECTL" ]; then
  echo "alerts_test: kubectl not found on PATH (client is enough; no cluster needed)" >&2
  exit 1
fi

run_test_case "alerts-up applies Alertmanager/rules and restarts Prometheus + Alertmanager" test_alerts_up_applies_and_restarts
run_test_case "alerts-up fails clearly when observability namespace is missing" test_alerts_up_requires_namespace
run_test_case "alerts-up fails clearly when Prometheus is missing" test_alerts_up_requires_prometheus
run_test_case "alerts-up fails clearly when Mailpit sink is missing" test_alerts_up_requires_mailpit
run_test_case "alerts-down deletes the layer and restarts Prometheus" test_alerts_down_deletes_and_restarts_prometheus
run_test_case "alerts-down reports deletion failure" test_alerts_down_reports_failure
run_test_case "scenario borrow-saga fires, appears in Mailpit, and clears after fault removal" test_scenario_borrow_saga_fires_observes_and_clears
run_test_case "scenario all exercises the three required alerts" test_scenario_all_exercises_three_required_alerts
run_test_case "scenario fails cleanly when no book is available" test_scenario_fails_cleanly_without_book
run_test_case "scenario cleanup removes the fault" test_scenario_cleanup_removes_fault
run_test_case "scenario status lists Alertmanager alerts and Mailpit messages" test_scenario_status_lists_alerts_and_sink
run_test_case "scenario rejects an unknown command" test_scenario_rejects_unknown_command
run_test_case "static rules, Alertmanager routing, Prometheus wiring, fault manifest, budget and anchors" test_static_alerts_manifests_and_rules

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
