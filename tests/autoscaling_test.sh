#!/usr/bin/env bash
# Behavior tests for the autoscaling artifacts (ticket 26): HPA/metrics-server
# manifests, k6 load script validation, and scripts/autoscaling-*.sh and
# scripts/k6-load.sh exercised with stubbed kubectl/k6. No cluster required.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REAL_K6="$(command -v k6 || true)"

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
  *"wait "*)
    if [ "${STUB_WAIT_FAIL:-0}" = "1" ]; then exit 1; fi
    ;;
  *"top pods"*)
    if [ "${STUB_TOP_FAIL:-0}" = "1" ]; then exit 1; fi
    printf 'bff-abc 10m 280Mi\ncatalog-abc 12m 300Mi\n'
    ;;
  *"get hpa"*"spec.minReplicas"*)
    echo "2 4 2"
    ;;
  *"get hpa"*"currentReplicas"*)
    if [ "${STUB_HPA_MISSING:-0}" = "1" ]; then exit 1; fi
    if [ "${STUB_NO_SCALE:-0}" = "1" ]; then
      echo 2
    elif [ -f "$STUB_STATE/load" ]; then
      echo 4
    else
      echo 2
    fi
    ;;
  *"get hpa"*"spec.metrics"*)
    if [ "${STUB_HPA_MISSING:-0}" = "1" ]; then exit 1; fi
    echo "cpu=50 memory=95 "
    ;;
  *"get hpa"*)
    if [ "${STUB_HPA_MISSING:-0}" = "1" ]; then exit 1; fi
    ;;
  *"get apiservice"*)
    if [ "${STUB_METRICS_UNAVAILABLE:-0}" = "1" ]; then echo "False"; else echo "True"; fi
    ;;
  *"get deployment metrics-server"*)
    if [ "${STUB_METRICS_MISSING:-0}" = "1" ]; then exit 1; fi
    ;;
  *"resources.requests.cpu"*)
    if [ "${STUB_RESOURCES_MISSING:-0}" = "1" ]; then
      echo "100m  1000m "
    elif [[ "$*" == *"deployment catalog"* ]]; then
      echo "100m 768Mi 1000m 768Mi"
    else
      echo "100m 512Mi 1000m 768Mi"
    fi
    ;;
  *"get deployment"*)
    ;;
esac
exit 0
EOF
chmod +x "$STUB_DIR/kubectl"

cat > "$STUB_DIR/k6" <<'EOF'
#!/usr/bin/env bash
echo "k6 K6_BASE_URL=${K6_BASE_URL:-} K6_HOLD=${K6_HOLD:-} $*" >> "$STUB_STATE/calls.log"
touch "$STUB_STATE/load"
sleep "${STUB_K6_SLEEP:-0}"
rm -f "$STUB_STATE/load"
if [ "${STUB_K6_FAIL:-0}" = "1" ]; then
  echo "k6 stub failing" >&2
  exit 1
fi
exit 0
EOF
chmod +x "$STUB_DIR/k6"

new_case() {
  STATE_DIR="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

run_stub() {
  local script="$1"
  shift
  env PATH="$STUB_DIR:$PATH" STUB_STATE="$STATE_DIR" "$@" \
    bash "$ROOT/scripts/$script" > "$OUT" 2>&1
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

def docs(path):
    return [doc for doc in yaml.safe_load_all((root / path).read_text(encoding="utf-8")) if doc]

ms = docs("platform/resilience/autoscaling/metrics-server.yaml")
kinds = {doc["kind"] for doc in ms}
for needed in {"ServiceAccount", "ClusterRole", "ClusterRoleBinding", "Service", "Deployment", "APIService"}:
    assert needed in kinds, f"metrics-server missing {needed}"
deployment = next(doc for doc in ms if doc["kind"] == "Deployment")
assert deployment["metadata"]["namespace"] == "kube-system"
container = deployment["spec"]["template"]["spec"]["containers"][0]
assert "--kubelet-insecure-tls" in container["args"]
assert "metrics-server" in container["image"]
apiservice = next(doc for doc in ms if doc["kind"] == "APIService")
assert apiservice["metadata"]["name"] == "v1beta1.metrics.k8s.io"
assert apiservice["spec"]["group"] == "metrics.k8s.io"

for service in ("catalog", "bff"):
    hpa = docs(f"platform/resilience/autoscaling/hpa-{service}.yaml")[0]
    assert hpa["apiVersion"] == "autoscaling/v2"
    assert hpa["kind"] == "HorizontalPodAutoscaler"
    assert hpa["metadata"]["namespace"] == "dev"
    assert hpa["spec"]["scaleTargetRef"]["kind"] == "Deployment"
    assert hpa["spec"]["scaleTargetRef"]["name"] == service
    assert hpa["spec"]["minReplicas"] >= 2
    assert hpa["spec"]["maxReplicas"] >= 3
    metrics = {m["resource"]["name"]: m for m in hpa["spec"]["metrics"] if m["type"] == "Resource"}
    assert "cpu" in metrics and "memory" in metrics, f"hpa {service} needs cpu+memory targets"
    assert metrics["cpu"]["resource"]["target"]["averageUtilization"] > 0
    assert metrics["memory"]["resource"]["target"]["averageUtilization"] > 0
    behavior = hpa["spec"]["behavior"]
    assert "scaleUp" in behavior and "scaleDown" in behavior
    assert "stabilizationWindowSeconds" in behavior["scaleDown"]

load_js = (root / "tests/k6/load.js").read_text(encoding="utf-8")
for needle in (
    "bff_home", "catalog_read", "search_read", "borrow_return",
    "/api/bff/home", "/api/catalog/books", "/api/search/books",
    "/api/circulation/loans", "/return", "thresholds",
):
    assert needle in load_js, f"load.js missing {needle}"
PY
  local status=$?
  if [ "$status" -ne 0 ]; then
    return 1
  fi
  if [ -n "$REAL_K6" ]; then
    local inspected
    inspected="$("$REAL_K6" inspect "$ROOT/tests/k6/load.js" 2>&1)" || {
      printf '%s\n' "$inspected"
      return 1
    }
    if ! python3 -c '
import json, sys
options = json.loads(sys.argv[1])
scenarios = options["scenarios"]
for name in ("bff_home", "catalog_read", "search_read", "borrow_return", "catalog_create"):
    assert name in scenarios, name
assert scenarios["catalog_read"]["rate"] > 0
' "$inspected"; then
      return 1
    fi
  fi
  return 0
}

test_install_applies_metrics_hpas_and_resources() {
  new_case
  run_stub autoscaling-install.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "autoscaling: metrics-server, resource requests/limits and HPAs are ready" \
    && contains "$(calls)" "apply -f" \
    && contains "$(calls)" "metrics-server.yaml" \
    && contains "$(calls)" "rollout status deployment/metrics-server" \
    && contains "$(calls)" "wait --for=condition=Available apiservice/v1beta1.metrics.k8s.io" \
    && contains "$(calls)" "patch deployment catalog" \
    && contains "$(calls)" "patch deployment bff" \
    && contains "$(calls)" "hpa-catalog.yaml" \
    && contains "$(calls)" "hpa-bff.yaml" \
    && contains "$(calls)" "top pods"; then
    return 0
  fi
  diagnose
  return 1
}

test_install_fails_when_metrics_api_unavailable() {
  new_case
  run_stub autoscaling-install.sh STUB_WAIT_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ]; then
    return 0
  fi
  diagnose
  return 1
}

test_install_fails_when_top_never_reports() {
  new_case
  run_stub autoscaling-install.sh STUB_TOP_FAIL=1 METRICS_READY_ATTEMPTS=1 METRICS_READY_INTERVAL=0
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "not reporting pod metrics"; then
    return 0
  fi
  diagnose
  return 1
}

test_verify_passes_when_configuration_present() {
  new_case
  run_stub autoscaling-verify.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "autoscaling verify: OK" \
    && contains "$(output)" "cpu=50 memory=95" \
    && contains "$(output)" "resources: catalog requests cpu=100m memory=768Mi limits cpu=1000m memory=768Mi" \
    && contains "$(output)" "resources: bff requests cpu=100m memory=512Mi limits cpu=1000m memory=768Mi" \
    && contains "$(output)" "metrics: kubectl top pods is reporting bff and catalog"; then
    return 0
  fi
  diagnose
  return 1
}

test_verify_fails_without_top_metrics() {
  new_case
  run_stub autoscaling-verify.sh STUB_TOP_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "kubectl top pods does not report"; then
    return 0
  fi
  diagnose
  return 1
}

test_verify_fails_when_resources_missing() {
  new_case
  run_stub autoscaling-verify.sh STUB_RESOURCES_MISSING=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "missing a CPU/memory request or limit"; then
    return 0
  fi
  diagnose
  return 1
}

test_k6_wrapper_invokes_load_script() {
  new_case
  run_stub k6-load.sh STUB_K6_SLEEP=0
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" " run " \
    && contains "$(calls)" "tests/k6/load.js" \
    && contains "$(calls)" "K6_BASE_URL=http://localhost:8000" \
    && contains "$(calls)" "K6_HOLD=2m"; then
    return 0
  fi
  diagnose
  return 1
}

test_demo_scales_up_then_settles() {
  new_case
  run_stub autoscaling-demo.sh \
    POLL_INTERVAL=0.05 STUB_K6_SLEEP=0.8 K6_HOLD=1s \
    SCALE_UP_TIMEOUT=5 SCALE_DOWN_TIMEOUT=5
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "scale-up observed" \
    && contains "$(output)" "autoscaling-demo: PASS - replicas scaled from 2 to >=3" \
    && contains "$(calls)" " run " \
    && contains "$(calls)" "tests/k6/load.js"; then
    return 0
  fi
  diagnose
  return 1
}

test_demo_fails_when_hpa_never_scales() {
  new_case
  run_stub autoscaling-demo.sh \
    STUB_NO_SCALE=1 STUB_K6_SLEEP=2 SCALE_UP_TIMEOUT=0 POLL_INTERVAL=0.05
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "no HPA scaled to 3 replicas"; then
    return 0
  fi
  diagnose
  return 1
}

test_demo_fails_when_load_exits_early() {
  new_case
  run_stub autoscaling-demo.sh STUB_K6_FAIL=1 STUB_K6_SLEEP=0 SCALE_UP_TIMEOUT=5 POLL_INTERVAL=0.05
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "k6 load finished before any HPA reached 3 replicas"; then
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

run_test_case "HPA, metrics-server and k6 load definitions have expected fields" test_manifests_have_expected_fields
run_test_case "install applies metrics-server, resource requests/limits and both HPAs" test_install_applies_metrics_hpas_and_resources
run_test_case "install fails when the metrics APIService is not available" test_install_fails_when_metrics_api_unavailable
run_test_case "install fails when kubectl top never reports" test_install_fails_when_top_never_reports
run_test_case "verify passes when metrics, HPAs and resources are configured" test_verify_passes_when_configuration_present
run_test_case "verify fails without kubectl top metrics" test_verify_fails_without_top_metrics
run_test_case "verify fails when deployment resources are missing" test_verify_fails_when_resources_missing
run_test_case "k6-load wrapper runs tests/k6/load.js against Kong" test_k6_wrapper_invokes_load_script
run_test_case "autoscaling demo observes scale-up and scale-down" test_demo_scales_up_then_settles
run_test_case "autoscaling demo fails when the HPA never scales" test_demo_fails_when_hpa_never_scales
run_test_case "autoscaling demo fails when k6 exits before scale-up" test_demo_fails_when_load_exits_early

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
