#!/usr/bin/env bash
# Lightweight tests for ticket 23 (Argo Rollouts + Istio canary). No cluster:
# manifest/YAML assertions plus stubbed canary-up install/build/convert path.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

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

write_stub() {
  local dir="$1" tool="$2"
  cat > "$dir/$tool"
  chmod +x "$dir/$tool"
}

STUB_DIR="$(make_temp_dir)"

write_stub "$STUB_DIR" kubectl <<'STUB'
#!/bin/sh
echo "kubectl $*" >> "$STUB_STATE/calls.log"
args="$*"
case "$args" in
  *"get crd rollouts.argoproj.io"*)
    [ -f "$STUB_STATE/rollouts" ] && exit 0 || exit 1 ;;
  *"get deployment argo-rollouts"*)
    [ -f "$STUB_STATE/rollouts" ] && exit 0 || exit 1 ;;
  *"apply --server-side --force-conflicts -n argo-rollouts"*)
    touch "$STUB_STATE/rollouts"; exit 0 ;;
  *"get deployment catalog"*"jsonpath"*)
    [ -f "$STUB_STATE/deployment" ] || exit 1
    echo "localhost:5001/micro-demo/catalog:dev"
    ;;
  *"get deployment catalog"*)
    [ -f "$STUB_STATE/deployment" ] && exit 0 || exit 1 ;;
  *"delete deployment catalog"*)
    rm -f "$STUB_STATE/deployment" ;;
  *"get rollout catalog"*"status.phase"*)
    [ -f "$STUB_STATE/rollout" ] || exit 1
    cat "$STUB_STATE/phase" 2>/dev/null || echo Healthy ;;
  *"get rollout catalog"*"status.readyReplicas"*)
    [ -f "$STUB_STATE/rollout" ] && echo 1 || exit 1 ;;
  *"get rollout catalog"*"spec.replicas"*)
    echo 1 ;;
  *"get rollout catalog"*"spec.template.spec.containers[0].image"*)
    [ -f "$STUB_STATE/rollout" ] || exit 1
    cat "$STUB_STATE/image" 2>/dev/null || echo "localhost:5001/micro-demo/catalog:v1" ;;
  *"get rollout catalog"*"status.abort"*)
    [ -f "$STUB_STATE/rollout" ] && echo false || exit 1 ;;
  *"get rollout catalog"*"status.currentPodHash"*)
    [ -f "$STUB_STATE/rollout" ] && echo hash1 || exit 1 ;;
  *"get rollout catalog"*"status.stableRS"*)
    [ -f "$STUB_STATE/rollout" ] && echo hash1 || exit 1 ;;
  *"apply -k platform/delivery/canary"*)
    touch "$STUB_STATE/rollout"
    echo "localhost:5001/micro-demo/catalog:v1" > "$STUB_STATE/image"
    echo Healthy > "$STUB_STATE/phase"
    ;;
  *"apply -f platform/delivery/canary/rollout.yaml"*)
    touch "$STUB_STATE/rollout" ;;
esac
exit 0
STUB

write_stub "$STUB_DIR" podman <<'STUB'
#!/bin/sh
echo "podman $*" >> "$STUB_STATE/calls.log"
exit 0
STUB

new_case() {
  STATE_DIR="$(make_temp_dir)"
  TEST_HOME="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

run_script() {
  local script="$1"
  shift
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/$script" "$@" > "$OUT" 2>&1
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

test_manifests() {
  python - <<'PY'
import yaml

def load(path):
    with open(path, encoding='utf-8') as fh:
        return yaml.safe_load(fh)

rollout = load('platform/delivery/canary/rollout.yaml')
assert rollout['apiVersion'] == 'argoproj.io/v1alpha1'
assert rollout['kind'] == 'Rollout'
assert rollout['metadata']['name'] == 'catalog'
assert rollout['metadata']['namespace'] == 'dev'
spec = rollout['spec']
assert spec['replicas'] == 1
assert spec['selector']['matchLabels']['app'] == 'catalog'
assert spec['progressDeadlineAbort'] is True
assert spec['progressDeadlineSeconds'] > 0
container = spec['template']['spec']['containers'][0]
assert container['name'] == 'catalog'
assert container['image'].endswith('/micro-demo/catalog:v1')
assert container['readinessProbe']['httpGet']['path'] == '/api/catalog/actuator/health/readiness'
env_names = {e['name'] for e in container['env']}
assert {'DB_URL', 'CATALOG_JWK_SET_URI', 'KAFKA_BOOTSTRAP_SERVERS', 'S3_ENDPOINT'} <= env_names
canary = spec['strategy']['canary']
assert canary['stableMetadata']['labels']['version'] == 'v1'
assert canary['canaryMetadata']['labels']['version'] == 'v2'
istio = canary['trafficRouting']['istio']
assert istio['virtualService']['name'] == 'catalog-canary'
assert 'primary' in istio['virtualService']['routes']
assert istio['destinationRule']['name'] == 'catalog-canary'
assert istio['destinationRule']['canarySubsetName'] == 'canary'
assert istio['destinationRule']['stableSubsetName'] == 'stable'
steps = canary['steps']
assert steps[0] == {'setWeight': 10} and 'pause' in steps[1]
assert steps[2] == {'setWeight': 50} and 'pause' in steps[3]
assert steps[4] == {'setWeight': 100}
analysis = canary['analysis']
assert analysis['templates'][0]['templateName'] == 'catalog-canary-health'
assert any(a['name'] == 'service' for a in analysis['args'])

vs = load('platform/delivery/canary/virtual-service.yaml')
assert vs['apiVersion'] == 'networking.istio.io/v1'
assert vs['kind'] == 'VirtualService'
assert 'catalog' in vs['spec']['hosts']
routes = vs['spec']['http']
assert routes[0]['name'] == 'canary-probe'
assert routes[0]['match'][0]['queryParams']['canary-probe']['exact'] == '1'
assert routes[0]['route'][0]['destination']['subset'] == 'canary'
assert routes[0]['route'][0]['weight'] == 100
primary = next(r for r in routes if r['name'] == 'primary')
by_subset = {d['destination']['subset']: d['weight'] for d in primary['route']}
assert by_subset == {'stable': 100, 'canary': 0}, by_subset

dr = load('platform/delivery/canary/destination-rule.yaml')
assert dr['apiVersion'] == 'networking.istio.io/v1'
assert dr['spec']['host'] == 'catalog'
subsets = {s['name']: s['labels'] for s in dr['spec']['subsets']}
assert subsets == {'stable': {'app': 'catalog'}, 'canary': {'app': 'catalog'}}, subsets

at = load('platform/delivery/canary/analysis-template.yaml')
assert at['kind'] == 'AnalysisTemplate'
assert at['metadata']['namespace'] == 'dev'
metric = at['spec']['metrics'][0]
assert metric['name'] == 'canary-health'
assert metric['failureLimit'] == 0
job = metric['provider']['job']['spec']['template']['spec']
cmd = ' '.join(job['containers'][0]['command'])
assert 'canary-probe=1' in cmd
assert '/api/catalog/actuator/health/readiness' in cmd
assert '"status":"UP"' in cmd

kust = load('platform/delivery/canary/kustomization.yaml')
assert set(kust['resources']) == {
    'analysis-template.yaml', 'destination-rule.yaml', 'virtual-service.yaml', 'rollout.yaml'
}
PY
}

test_canary_up_fresh_cluster() {
  new_case
  touch "$STATE_DIR/deployment"
  run_script canary-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "installing Argo Rollouts" \
    && contains "$(output)" "replacing dev Deployment/catalog with Rollout/catalog" \
    && contains "$(output)" "Catalog is now an Argo Rollout" \
    && contains "$(calls)" "kubectl apply --server-side --force-conflicts -n argo-rollouts -f https://github.com/argoproj/argo-rollouts/releases/download/" \
    && contains "$(calls)" "kubectl -n argo-rollouts rollout status deployment/argo-rollouts" \
    && contains "$(calls)" "podman build -q -t localhost:5001/micro-demo/catalog:v1" \
    && contains "$(calls)" "podman build -q -t localhost:5001/micro-demo/catalog:v2" \
    && contains "$(calls)" "podman push -q --tls-verify=false localhost:5001/micro-demo/catalog:v2" \
    && contains "$(calls)" "kubectl -n dev delete deployment catalog" \
    && contains "$(calls)" "kubectl apply -k platform/delivery/canary" \
    && [ -f "$STATE_DIR/rollout" ] \
    && [ ! -f "$STATE_DIR/deployment" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_canary_up_keeps_healthy_v1() {
  new_case
  touch "$STATE_DIR/rollouts" "$STATE_DIR/rollout"
  echo "localhost:5001/micro-demo/catalog:v1" > "$STATE_DIR/image"
  echo Healthy > "$STATE_DIR/phase"
  run_script canary-up.sh --no-build
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "already Healthy" \
    && ! contains "$(calls)" "podman build" \
    && ! contains "$(calls)" "apply -k" \
    && contains "$(calls)" "kubectl apply -f platform/delivery/canary/rollout.yaml"; then
    return 0
  fi
  diagnose
  return 1
}

test_canary_up_resets_non_v1_rollout() {
  new_case
  touch "$STATE_DIR/rollouts" "$STATE_DIR/rollout"
  echo "localhost:5001/micro-demo/catalog:v2" > "$STATE_DIR/image"
  echo Healthy > "$STATE_DIR/phase"
  run_script canary-up.sh --no-build
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "resetting rollout/catalog" \
    && contains "$(calls)" "kubectl -n dev delete rollout catalog" \
    && contains "$(calls)" "kubectl apply -k platform/delivery/canary"; then
    return 0
  fi
  diagnose
  return 1
}

test_scenario_script_static() {
  bash -n scripts/canary-up.sh || return 1
  bash -n scripts/canary-scenario.sh || return 1
  [ -x scripts/canary-up.sh ] && [ -x scripts/canary-scenario.sh ] || return 1
  grep -q 'wait_weight_and_ready 10' scripts/canary-scenario.sh || return 1
  grep -q 'wait_weight_and_ready 50' scripts/canary-scenario.sh || return 1
  grep -q 'check_mix 100' scripts/canary-scenario.sh || return 1
  grep -q 'wait_aborted_with_stable_traffic' scripts/canary-scenario.sh || return 1
  grep -q 'actuator/info' scripts/canary-scenario.sh || return 1
  grep -q 'CANARY_SAMPLES' scripts/canary-scenario.sh || return 1
  return 0
}

test_docs_runbook() {
  grep -q '10% -> 50% -> 100%' docs/delivery-canary.md || return 1
  grep -q 'canary-scenario.sh' docs/delivery-canary.md || return 1
  grep -q 'canary-up.sh' docs/delivery-canary.md || return 1
  grep -q 'Guided tour snippet' docs/delivery-canary.md || return 1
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

run_test_case "Rollout, VirtualService, DestinationRule and AnalysisTemplate match the canary spec" test_manifests
run_test_case "canary-up installs Argo Rollouts, builds v1/v2 images and converts Deployment to Rollout" test_canary_up_fresh_cluster
run_test_case "canary-up keeps an already Healthy v1 Rollout" test_canary_up_keeps_healthy_v1
run_test_case "canary-up resets a non-v1 Rollout to clean v1" test_canary_up_resets_non_v1_rollout
run_test_case "canary scenario script covers 10/50/100 sampling and auto-abort proof" test_scenario_script_static
run_test_case "canary runbook documents runnable scenario and guided tour" test_docs_runbook

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
