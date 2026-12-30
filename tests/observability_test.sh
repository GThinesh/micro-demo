#!/usr/bin/env bash
# Behavior and static manifest tests for ticket 21 observability baseline.
# Runs without a cluster: scripts use stubbed kubectl, manifests are rendered
# with `kubectl kustomize` and asserted with Python.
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
  *"get secret grafana-admin"*)
    [ -f "$STUB_STATE/grafana-secret" ] && exit 0 || exit 1
    ;;
  *"create secret generic grafana-admin"*)
    touch "$STUB_STATE/grafana-secret"
    exit 0
    ;;
  *"delete namespace"*)
    if [ "${STUB_DELETE_NS_FAIL:-0}" = 1 ]; then exit 1; fi
    exit 0
    ;;
esac
exit 0
EOF
chmod +x "$STUB_DIR/kubectl"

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
  env PATH="$STUB_DIR:$ORIG_PATH" STUB_STATE="$STATE_DIR" "${env_args[@]}" \
    bash "$ROOT/scripts/$script" "$@" > "$OUT" 2>&1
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
  echo "  calls:"
  calls | sed 's/^/    /'
}

render() {
  local path="$1" out="$2"
  "$REAL_KUBECTL" kustomize "$ROOT/$path" > "$out" 2>"$out.err"
}

test_up_full_creates_secret_applies_and_waits() {
  new_case
  run_script observability-up.sh GRAFANA_ADMIN_PASSWORD=test-admin-pass
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "full profile ready" \
    && contains "$(calls)" "kubectl create namespace observability --dry-run=client -o yaml" \
    && contains "$(calls)" "kubectl -n observability create secret generic grafana-admin --from-literal=admin-password=test-admin-pass" \
    && contains "$(calls)" "kubectl apply -k platform/observability/profiles/full" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/otel-collector" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/prometheus" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/grafana" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/kafka-exporter" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/loki" \
    && contains "$(calls)" "kubectl -n observability rollout status deployment/tempo" \
    && [ -f "$STATE_DIR/grafana-secret" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_up_lean_omits_loki_tempo_and_is_memory_lean() {
  new_case
  run_script observability-up.sh GRAFANA_ADMIN_PASSWORD=test-admin-pass -- --profile lean
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "lean profile ready" \
    && contains "$(output)" "metrics only" \
    && contains "$(calls)" "kubectl apply -k platform/observability/profiles/lean" \
    && contains "$(calls)" "rollout status deployment/grafana" \
    && ! contains "$(calls)" "rollout status deployment/loki" \
    && ! contains "$(calls)" "rollout status deployment/tempo"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_reuses_existing_grafana_secret() {
  new_case
  touch "$STATE_DIR/grafana-secret"
  run_script observability-up.sh GRAFANA_ADMIN_PASSWORD=test-admin-pass
  local status=$?
  if [ "$status" -eq 0 ] && ! contains "$(calls)" "create secret generic grafana-admin"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_rejects_unknown_profile() {
  new_case
  run_script observability-up.sh -- --profile tiny
  local status=$?
  if [ "$status" -ne 0 ] && contains_i "$(output)" "unknown profile 'tiny'"; then
    return 0
  fi
  diagnose
  return 1
}

test_down_deletes_observability_namespace() {
  new_case
  run_script observability-down.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "kubectl delete namespace observability --ignore-not-found" \
    && contains "$(output)" "observability layer removed"; then
    return 0
  fi
  diagnose
  return 1
}

test_down_reports_failure() {
  new_case
  run_script observability-down.sh STUB_DELETE_NS_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "failed to delete namespace"; then
    return 0
  fi
  diagnose
  return 1
}

test_instrument_patches_all_services_additively() {
  new_case
  run_script observability-instrument.sh
  local status=$?
  local ok=1 service
  if [ "$status" -ne 0 ]; then ok=0; fi
  for service in catalog search members circulation fines notifications bff; do
    if ! contains "$(calls)" "kubectl -n dev patch deployment/${service} --type=strategic --patch"; then
      ok=0
    fi
  done
  if [ "$ok" -eq 1 ] \
    && contains "$(calls)" "OTEL_SERVICE_NAME" \
    && contains "$(calls)" "OTEL_PROPAGATORS" \
    && contains "$(calls)" "tracecontext,baggage" \
    && contains "$(calls)" "http://otel-collector.observability.svc.cluster.local:4318" \
    && contains "$(calls)" "/api/bff/actuator/prometheus" \
    && contains "$(calls)" "LOGGING_STRUCTURED_FORMAT_CONSOLE" \
    && contains "$(output)" "instrumented 7 dev deployments"; then
    return 0
  fi
  diagnose
  return 1
}

test_instrument_undo_removes_env_and_annotations() {
  new_case
  run_script observability-instrument.sh -- --undo
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "kubectl -n dev set env deployment/catalog POD_NAME-" \
    && contains "$(calls)" "OTEL_SERVICE_NAME-" \
    && contains "$(calls)" "prometheus.io/scrape" \
    && contains "$(output)" "removed instrumentation env and annotations"; then
    return 0
  fi
  diagnose
  return 1
}

test_instrument_dry_run_executes_no_kubectl() {
  new_case
  run_script observability-instrument.sh -- --dry-run
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "dry-run complete (apply)" \
    && contains "$(output)" "deployment/bff" \
    && ! contains "$(calls)" "kubectl "; then
    return 0
  fi
  diagnose
  return 1
}

test_rendered_manifests_and_budget() {
  new_case
  local full="$STATE_DIR/full.yaml" lean="$STATE_DIR/lean.yaml" alerts="$STATE_DIR/alerts.yaml" root="$STATE_DIR/root.yaml"
  render platform/observability/profiles/full "$full" || { diagnose; return 1; }
  render platform/observability/profiles/lean "$lean" || { diagnose; return 1; }
  render platform/observability "$root" || { diagnose; return 1; }
  if ! python3 - "$ROOT" "$full" "$lean" "$root" <<'PY'
import json
import os
import sys
import yaml

root, full_path, lean_path, root_path = sys.argv[1:5]

def load(path):
    with open(path, encoding="utf-8") as handle:
        return [d for d in yaml.safe_load_all(handle) if d]

full = load(full_path)
lean = load(lean_path)
root_docs = load(root_path)
assert len(full) == len(root_docs), "root kustomization must equal full profile"

def by_kind(docs, kind):
    return {d["metadata"]["name"]: d for d in docs if d.get("kind") == kind}

def mem_mib(value):
    value = str(value)
    if value.endswith("Mi"):
        return int(value[:-2])
    if value.endswith("Gi"):
        return int(float(value[:-2]) * 1024)
    if value.endswith("Ki"):
        return int(value[:-2]) / 1024
    raise AssertionError(f"unexpected memory unit: {value}")

deployments = by_kind(full, "Deployment")
for name in ["otel-collector", "prometheus", "grafana", "loki", "tempo", "kafka-exporter"]:
    assert name in deployments, f"missing deployment {name}"
    containers = deployments[name]["spec"]["template"]["spec"]["containers"]
    for container in containers:
        resources = container.get("resources", {})
        assert "memory" in resources.get("requests", {}), f"{name} missing memory request"
        assert "memory" in resources.get("limits", {}), f"{name} missing memory limit"

def total_limits(docs):
    total = 0
    names = []
    for name, deployment in by_kind(docs, "Deployment").items():
        for container in deployment["spec"]["template"]["spec"]["containers"]:
            mib = mem_mib(container["resources"]["limits"]["memory"])
            total += mib
            names.append((name, mib))
    return total, names

full_total, full_items = total_limits(full)
lean_total, lean_items = total_limits(lean)
assert full_total == 1024, f"full limit total {full_total} != 1024: {full_items}"
assert lean_total == 640, f"lean limit total {lean_total} != 640: {lean_items}"
assert full_total <= 1280, "full profile exceeds 1.25 GiB budget"

for kind in ("Deployment", "Service", "ConfigMap"):
    names = by_kind(lean, kind)
    assert "loki" not in names, f"lean must omit {kind} loki"
    assert "tempo" not in names, f"lean must omit {kind} tempo"
assert "loki-config" not in by_kind(lean, "ConfigMap")
assert "tempo-config" not in by_kind(lean, "ConfigMap")

# Collector full config: all three signal pipelines and exporters.
collector_cm = by_kind(full, "ConfigMap")["otel-collector-config"]
cfg = collector_cm["data"]["collector.yaml"]
for needle in ["otlp/tempo", "prometheus:", "loki:", "filelog:", "k8sattributes:", "memory_limiter:", "traces:", "metrics:", "logs:"]:
    assert needle in cfg, f"collector config missing {needle}"
assert "limit_mib: 96" in cfg

lean_collector = by_kind(lean, "ConfigMap")["otel-collector-config"]["data"]["collector.yaml"]
assert "prometheus:" in lean_collector
assert "otlp/tempo" not in lean_collector
assert "loki" not in lean_collector
assert "filelog" not in lean_collector

# Prometheus: scrape jobs, rules mount, alerting target, retention caps.
prom_cfg = by_kind(full, "ConfigMap")["prometheus-config"]["data"]["prometheus.yml"]
for needle in [
    "otel-collector:8889",
    "otel-collector:8888",
    "kafka-exporter:9308",
    "istiod.istio-system.svc.cluster.local:15014",
    "job_name: ztunnel",
    "job_name: waypoint",
    "job_name: services",
    "rule_files:",
    "/etc/prometheus/rules/*.yml",
    "alertmanager:9093",
    "__meta_kubernetes_pod_annotation_prometheus_io_scrape",
]:
    assert needle in prom_cfg, f"prometheus config missing {needle}"

prom_dep = deployments["prometheus"]
args = " ".join(prom_dep["spec"]["template"]["spec"]["containers"][0].get("args", []))
assert "--storage.tsdb.retention.time=6h" in args
assert "--storage.tsdb.retention.size=128MB" in args
volumes = {v["name"]: v for v in prom_dep["spec"]["template"]["spec"]["volumes"]}
assert volumes["rules"]["configMap"]["name"] == "prometheus-alert-rules"
assert volumes["rules"]["configMap"].get("optional") is True

# RBAC exists for Prometheus and collector.
cluster_roles = by_kind(full, "ClusterRole")
assert "prometheus" in cluster_roles and "otel-collector" in cluster_roles

# Grafana: datasources with Loki -> Tempo trace_id links and Tempo -> Loki.
ds = yaml.safe_load(by_kind(full, "ConfigMap")["grafana-datasources"]["data"]["datasources.yaml"])
by_uid = {d["uid"]: d for d in ds["datasources"]}
assert set(by_uid) == {"prometheus", "loki", "tempo"}
loki_derived = by_uid["loki"]["jsonData"]["derivedFields"][0]
assert loki_derived["datasourceUid"] == "tempo"
assert "trace" in loki_derived["matcherRegex"]
assert by_uid["tempo"]["jsonData"]["tracesToLogsV2"]["datasourceUid"] == "loki"
assert "traceId" in by_uid["tempo"]["jsonData"]["tracesToLogsV2"]["query"]

lean_ds = yaml.safe_load(by_kind(lean, "ConfigMap")["grafana-datasources"]["data"]["datasources.yaml"])
assert [d["uid"] for d in lean_ds["datasources"]] == ["prometheus"]

# Dashboards are valid JSON and cover RED per service + mesh topology/mTLS.
dashboards = by_kind(full, "ConfigMap")["grafana-dashboards"]["data"]
assert set(dashboards) == {"library-red-mesh.json", "library-trace-logs.json"}
red_exprs = " ".join(
    str(target.get("expr", ""))
    for panel in json.loads(dashboards["library-red-mesh.json"])["panels"]
    for target in panel.get("targets", [])
)
for needle in [
    "http_server_requests_seconds_count",
    "http_server_requests_seconds_bucket",
    "istio_requests_total",
    "connection_security_policy",
    "mutual_tls",
    "istio_tcp_connections_opened_total",
]:
    assert needle in red_exprs, f"RED/mesh dashboard missing {needle}"

trace_dash = json.loads(dashboards["library-trace-logs.json"])
panel_types = " ".join(panel.get("type", "") for panel in trace_dash["panels"])
assert "logs" in panel_types and "table" in panel_types
assert "traceql" in json.dumps(trace_dash)

# Instrumentation component patches all seven services with traceparent propagation.
inst_path = os.path.join(root, "platform/observability/instrumentation/patches/service-instrumentation-patch.yaml")
with open(inst_path, encoding="utf-8") as handle:
    patch_docs = [d for d in yaml.safe_load_all(handle) if d]
patched = {d["metadata"]["name"]: d for d in patch_docs}
expected = {"catalog", "search", "members", "circulation", "fines", "notifications", "bff"}
assert set(patched) == expected, f"instrumentation patch services: {set(patched)}"
for service, doc in patched.items():
    template = doc["spec"]["template"]
    annotations = template["metadata"]["annotations"]
    assert annotations["prometheus.io/scrape"] == "true"
    assert annotations["prometheus.io/path"] == f"/api/{service}/actuator/prometheus"
    container = template["spec"]["containers"][0]
    env = {item["name"]: item for item in container["env"]}
    assert env["OTEL_SERVICE_NAME"]["value"] == service
    assert env["OTEL_PROPAGATORS"]["value"] == "tracecontext,baggage"
    assert env["OTEL_EXPORTER_OTLP_ENDPOINT"]["value"].startswith("http://otel-collector.observability")
    assert env["LOGGING_STRUCTURED_FORMAT_CONSOLE"]["value"] == "ecs"
    assert "prometheus" in env["MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE"]["value"]
    assert env["POD_NAME"]["valueFrom"]["fieldRef"]["fieldPath"] == "metadata.name"

# Optional Grafana Cloud pipeline config: not in base, secret-driven, memory capped.
base_path = os.path.join(root, "platform/observability/base/kustomization.yaml")
with open(base_path, encoding="utf-8") as handle:
    base_kustomization = handle.read()
assert "grafana-cloud" not in base_kustomization
cloud_path = os.path.join(root, "platform/observability/grafana-cloud/otel-collector-grafana-cloud.yaml")
with open(cloud_path, encoding="utf-8") as handle:
    cloud_docs = [d for d in yaml.safe_load_all(handle) if d]
cloud_dep = by_kind(cloud_docs, "Deployment")["otel-collector-grafana-cloud"]
cloud_limits = sum(
    mem_mib(c["resources"]["limits"]["memory"])
    for c in cloud_dep["spec"]["template"]["spec"]["containers"]
)
assert full_total + 96 + cloud_limits <= 1280, "full + alerts + Grafana Cloud pipeline exceeds budget"
cloud_cfg = by_kind(cloud_docs, "ConfigMap")["grafana-cloud-otel-config"]["data"]["collector.yaml"]
assert "basicauth/grafana_cloud" in cloud_cfg
assert "otlphttp/grafana_cloud" in cloud_cfg
assert "${env:GRAFANA_CLOUD_OTLP_ENDPOINT}" in cloud_cfg
print("STATIC FULL=1024Mi LEAN=640Mi FULL+ALERTS+CLOUD=%dMi BUDGET=1280Mi" % (full_total + 96 + cloud_limits))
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
  echo "observability_test: kubectl not found on PATH (client is enough; no cluster needed)" >&2
  exit 1
fi

run_test_case "observability-up applies full profile, creates secret and waits for all rollouts" test_up_full_creates_secret_applies_and_waits
run_test_case "observability-up lean profile omits Loki/Tempo" test_up_lean_omits_loki_tempo_and_is_memory_lean
run_test_case "observability-up reuses an existing Grafana secret" test_up_reuses_existing_grafana_secret
run_test_case "observability-up rejects an unknown profile" test_up_rejects_unknown_profile
run_test_case "observability-down deletes the observability namespace" test_down_deletes_observability_namespace
run_test_case "observability-down reports deletion failure" test_down_reports_failure
run_test_case "observability-instrument patches all seven dev services" test_instrument_patches_all_services_additively
run_test_case "observability-instrument --undo removes env and annotations" test_instrument_undo_removes_env_and_annotations
run_test_case "observability-instrument --dry-run executes no kubectl commands" test_instrument_dry_run_executes_no_kubectl
run_test_case "rendered manifests cover stack, dashboards, datasources, instrumentation and memory budget" test_rendered_manifests_and_budget

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
