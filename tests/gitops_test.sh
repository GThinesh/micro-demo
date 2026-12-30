#!/usr/bin/env bash
# Lightweight tests for ticket 22 (GitOps). No cluster required: YAML assertions,
# local kustomize renders and stubbed kubectl behavior for scripts.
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
  "get namespace argocd")
    [ -f "$STUB_STATE/argocd-ns" ] && exit 0 || exit 1
    ;;
  "create namespace argocd")
    touch "$STUB_STATE/argocd-ns"
    ;;
  *"get deployment argocd-server"*)
    [ -f "$STUB_STATE/argocd-installed" ] && exit 0 || exit 1
    ;;
  *"apply --server-side --force-conflicts -n argocd"*)
    touch "$STUB_STATE/argocd-installed"
    ;;
  *"get application micro-demo-dev"*"status.sync.status"*)
    if [ -f "$STUB_STATE/drifted" ]; then echo OutOfSync; else echo Synced; fi
    ;;
  *"get application micro-demo-dev"*"status.health.status"*)
    echo Healthy
    ;;
  *"get application micro-demo-dev"*"status.sync.revision"*)
    cat "$STUB_STATE/revision" 2>/dev/null || true
    ;;
  *"get application micro-demo-dev"*"status.operationState.phase"*)
    echo Succeeded
    ;;
  *"get application micro-demo-dev"*"spec.syncPolicy.automated"*)
    cat "$STUB_STATE/automated" 2>/dev/null || true
    ;;
  *"get application micro-demo-dev"*"status.history[1].revision"*)
    echo prevsha
    ;;
  *"get application"*"jsonpath"*)
    # status subcommand: return plausible per-field values
    case "$args" in
      *"status.sync.status"*) echo Synced ;;
      *"status.health.status"*) echo Healthy ;;
      *"status.sync.revision"*) echo abc123 ;;
    esac
    ;;
  *"get applications"*)
    echo "micro-demo-apps Synced Healthy abc123"
    ;;
  *"scale deployment/frontend"*)
    echo "${args##*--replicas=}" > "$STUB_STATE/replicas"
    touch "$STUB_STATE/drifted"
    ;;
  *"get deployment frontend"*"spec.replicas"*)
    cat "$STUB_STATE/replicas" 2>/dev/null || echo 1
    ;;
  *"patch application micro-demo-dev"*)
    case "$args" in
      *'"automated":null'*) echo off > "$STUB_STATE/automated" ;;
      *'"revision":"prevsha"'*)
        echo prevsha > "$STUB_STATE/revision"
        rm -f "$STUB_STATE/drifted"
        ;;
      *'"automated":{"prune"'*) echo on > "$STUB_STATE/automated" ;;
      *"operation"*)
        rm -f "$STUB_STATE/drifted"
        echo 1 > "$STUB_STATE/replicas"
        ;;
    esac
    ;;
esac
exit 0
STUB

new_case() {
  STATE_DIR="$(make_temp_dir)"
  TEST_HOME="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
  echo abc123 > "$STATE_DIR/revision"
  echo 1 > "$STATE_DIR/replicas"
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

render_kustomize() {
  kubectl kustomize --load-restrictor=LoadRestrictionsNone "$1"
}

test_app_of_apps_manifests() {
  local origin
  origin="$(git remote get-url origin 2>/dev/null || echo https://github.com/GThinesh/micro-demo.git)"
  python - "$origin" <<'PY'
import sys, yaml

origin = sys.argv[1].strip()

def load(path):
    with open(path, encoding='utf-8') as fh:
        return yaml.safe_load(fh)

root = load('platform/gitops/argocd/app-of-apps.yaml')
assert root['kind'] == 'Application'
assert root['metadata']['name'] == 'micro-demo-apps'
assert root['spec']['project'] == 'micro-demo'
src = root['spec']['source']
assert src['path'] == 'platform/gitops/apps', src
assert src['repoURL'] == origin, (src['repoURL'], origin)
assert src['targetRevision'] == 'main'
assert root['spec']['destination']['namespace'] == 'argocd'
auto = root['spec']['syncPolicy']['automated']
assert auto['selfHeal'] is True and auto['prune'] is True

project = load('platform/gitops/argocd/appproject.yaml')
assert project['kind'] == 'AppProject'
assert origin in project['spec']['sourceRepos']
dests = {(d['namespace'], d['server']) for d in project['spec']['destinations']}
for ns in ('argocd', 'dev', 'staging', 'prod'):
    assert (ns, 'https://kubernetes.default.svc') in dests, dests
kinds = {(r['group'], r['kind']) for r in project['spec']['namespaceResourceWhitelist']}
for want in [('', 'ConfigMap'), ('', 'Service'), ('apps', 'Deployment'), ('argoproj.io', 'Application')]:
    assert want in kinds, kinds

cm = load('platform/gitops/argocd/argocd-cm.yaml')
assert cm['metadata']['namespace'] == 'argocd'
assert 'LoadRestrictionsNone' in cm['data']['kustomize.buildOptions']

for env in ('dev', 'staging', 'prod'):
    app = load(f'platform/gitops/apps/{env}.yaml')
    assert app['kind'] == 'Application'
    assert app['metadata']['name'] == f'micro-demo-{env}'
    assert app['spec']['project'] == 'micro-demo'
    assert app['spec']['source']['path'] == f'platform/gitops/overlays/{env}'
    assert app['spec']['source']['repoURL'] == origin
    assert app['spec']['destination']['namespace'] == env
    sp = app['spec'].get('syncPolicy', {})
    if env == 'dev':
        assert sp['automated']['selfHeal'] is True and sp['automated']['prune'] is True
    else:
        assert 'automated' not in sp, f'{env} should be manual sync'
PY
}

test_base_reuses_existing_manifests() {
  python - <<'PY'
import os, yaml
base = yaml.safe_load(open('platform/gitops/base/kustomization.yaml', encoding='utf-8'))
resources = base['resources']
assert len(resources) == 8, resources
resolved = [os.path.normpath(os.path.join('platform/gitops/base', r)).replace('\\', '/') for r in resources]
for path in resolved:
    assert os.path.isfile(path), path
    assert path.startswith(('services/', 'frontend/')), path
want = {
    'services/catalog/k8s/catalog.yaml',
    'services/search/k8s/search.yaml',
    'services/members/k8s/members.yaml',
    'services/circulation/k8s/circulation.yaml',
    'services/fines/k8s/fines.yaml',
    'services/notifications/k8s/notifications.yaml',
    'services/bff/k8s/bff.yaml',
    'frontend/k8s/frontend.yaml',
}
assert set(resolved) == want, resolved
PY
}

test_overlays_render_per_environment() {
  local env tmp
  for env in dev staging prod; do
    tmp="$(make_temp_dir)"
    if ! render_kustomize "platform/gitops/overlays/$env" > "$tmp/out.yaml" 2> "$tmp/err.txt"; then
      echo "  kustomize failed for $env: $(cat "$tmp/err.txt")"
      return 1
    fi
    if ! python - "$env" "$tmp/out.yaml" <<'PY'
import sys, yaml
env, path = sys.argv[1], sys.argv[2]
docs = [d for d in yaml.safe_load_all(open(path, encoding='utf-8')) if d]
deployments = {d['metadata']['name']: d for d in docs if d['kind'] == 'Deployment'}
services = {d['metadata']['name']: d for d in docs if d['kind'] == 'Service'}
configmaps = [d for d in docs if d['kind'] == 'ConfigMap']
assert len(deployments) == 8, deployments.keys()
assert len(services) == 8, services.keys()
for name, d in deployments.items():
    assert d['metadata']['namespace'] == env, (name, d['metadata']['namespace'])
    assert d['metadata']['annotations']['micro-demo.io/environment'] == env
    image = d['spec']['template']['spec']['containers'][0]['image']
    assert image == f'localhost:5001/micro-demo/{name}:{env}', image
for name, s in services.items():
    assert s['metadata']['namespace'] == env, (name, s['metadata']['namespace'])
assert any(c['metadata']['name'].startswith('micro-demo-env-') for c in configmaps), configmaps
env_cm = next(c for c in configmaps if c['metadata']['name'].startswith('micro-demo-env-'))
assert env_cm['data']['ENVIRONMENT'] == env
expected_replicas = {
    'dev': {'catalog': 1, 'bff': 1, 'frontend': 1},
    'staging': {'catalog': 2, 'bff': 1, 'frontend': 2},
    'prod': {'catalog': 2, 'bff': 2, 'frontend': 3},
}[env]
for name, count in expected_replicas.items():
    assert deployments[name]['spec']['replicas'] == count, (env, name, deployments[name]['spec']['replicas'])
PY
    then
      return 1
    fi
  done
  return 0
}

test_profiles_toggle_optional_layers() {
  local profile tmp
  for profile in core observability gitops idp full; do
    tmp="$(make_temp_dir)"
    if ! render_kustomize "platform/gitops/profiles/$profile" > "$tmp/out.yaml" 2> "$tmp/err.txt"; then
      echo "  kustomize failed for profile $profile: $(cat "$tmp/err.txt")"
      return 1
    fi
    if ! python - "$profile" "$tmp/out.yaml" <<'PY'
import sys, yaml
profile, path = sys.argv[1], sys.argv[2]
docs = [d for d in yaml.safe_load_all(open(path, encoding='utf-8')) if d]
cms = {d['metadata']['name'] for d in docs if d['kind'] == 'ConfigMap'}
deployments = [d for d in docs if d['kind'] == 'Deployment']
layers = {
    'observability': 'micro-demo.io/layer-observability',
    'gitops': 'micro-demo.io/layer-gitops',
}
enabled = {
    'core': set(),
    'observability': {'observability'},
    'gitops': {'gitops'},
    'idp': {'idp'},
    'full': {'observability', 'gitops', 'idp'},
}[profile]
for layer in ('observability', 'gitops'):
    cm_name = f'layer-{layer}'
    has_cm = any(n.startswith(cm_name) for n in cms)
    assert has_cm == (layer in enabled), (profile, layer, cms)
    label = layers[layer]
    if layer in enabled:
        assert all(d['spec']['template']['metadata']['labels'].get(label) == 'enabled' for d in deployments), (profile, layer)
    else:
        assert all(label not in d['spec']['template']['metadata']['labels'] for d in deployments), (profile, layer)
idp_cm = any(n.startswith('layer-idp') for n in cms)
assert idp_cm == ('idp' in enabled), (profile, cms)
for d in deployments:
    labels = d['spec']['template']['metadata']['labels']
    if 'idp' in enabled:
        assert labels.get('backstage.io/kubernetes-id') == 'micro-demo', labels
    else:
        assert 'backstage.io/kubernetes-id' not in labels
    assert d['metadata']['namespace'] == 'dev'
PY
    then
      return 1
    fi
  done
  return 0
}

test_core_profile_memory_budget() {
  local tmp
  tmp="$(make_temp_dir)"
  render_kustomize platform/gitops/profiles/core > "$tmp/core.yaml"
  python - "$tmp/core.yaml" <<'PY'
import sys, yaml
docs = [d for d in yaml.safe_load_all(open(sys.argv[1], encoding='utf-8')) if d]
def mem(v):
    if v is None:
        return 0
    v = str(v)
    if v.endswith('Mi'):
        return int(v[:-2])
    if v.endswith('Gi'):
        return int(float(v[:-2]) * 1024)
    raise AssertionError(v)
req = lim = 0
for d in docs:
    if d.get('kind') != 'Deployment':
        continue
    for c in d['spec']['template']['spec']['containers']:
        res = c.get('resources', {})
        req += mem(res.get('requests', {}).get('memory'))
        lim += mem(res.get('limits', {}).get('memory'))
print(f'core profile requests={req}Mi limits={lim}Mi')
assert req <= 2048, f'core requests {req}Mi exceed 2 GiB budget'
assert lim <= 4608, f'core limits {lim}Mi exceed 4.5 GiB budget'
PY
  local rc=$?
  [ "$rc" -eq 0 ] || return 1
  grep -q '4.5 GiB' docs/gitops.md || { echo "  docs/gitops.md does not document the 4.5 GiB budget"; return 1; }
  return 0
}

test_gitops_up_installs_argocd() {
  new_case
  run_script gitops-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "installing Argo CD" \
    && contains "$(output)" "Argo CD" \
    && contains "$(calls)" "kubectl create namespace argocd" \
    && contains "$(calls)" "kubectl apply --server-side --force-conflicts -n argocd -f https://raw.githubusercontent.com/argoproj/argo-cd/" \
    && contains "$(calls)" "kubectl -n argocd rollout status deployment/argocd-server" \
    && contains "$(calls)" "kubectl apply -f platform/gitops/argocd/argocd-cm.yaml" \
    && contains "$(calls)" "kubectl -n argocd rollout restart deployment/argocd-repo-server" \
    && contains "$(calls)" "kubectl apply -f platform/gitops/argocd/appproject.yaml" \
    && contains "$(calls)" "kubectl apply -f platform/gitops/argocd/app-of-apps.yaml" \
    && [ -f "$STATE_DIR/argocd-installed" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_gitops_up_is_idempotent() {
  new_case
  touch "$STATE_DIR/argocd-ns" "$STATE_DIR/argocd-installed"
  run_script gitops-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "already installed" \
    && ! contains "$(calls)" "apply --server-side"; then
    return 0
  fi
  diagnose
  return 1
}

test_gitops_sync_helpers() {
  new_case
  run_script gitops-sync.sh status dev
  local status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(output)" "micro-demo-dev" \
    || ! contains "$(output)" "sync=Synced" \
    || ! contains "$(output)" "health=Healthy" \
    || ! contains "$(output)" "revision=abc123"; then
    diagnose
    return 1
  fi

  new_case
  run_script gitops-sync.sh sync dev --revision abc123
  status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(calls)" 'patch application micro-demo-dev --type=merge -p {"operation":{"sync":{"prune":true,"revision":"abc123"}}}'; then
    diagnose
    return 1
  fi

  new_case
  run_script gitops-sync.sh rollback dev prevsha
  status=$?
  if [ "$status" -ne 0 ] \
    || ! contains "$(output)" "rollback requested for micro-demo-dev to revision prevsha" \
    || ! contains "$(calls)" '"revision":"prevsha"'; then
    diagnose
    return 1
  fi

  new_case
  run_script gitops-sync.sh wait dev --timeout 5
  status=$?
  if [ "$status" -ne 0 ] || ! contains "$(output)" "Synced/Healthy"; then
    diagnose
    return 1
  fi
  return 0
}

test_gitops_drift_and_rollback_proof() {
  new_case
  echo on > "$STATE_DIR/automated"
  run_script gitops-drift-proof.sh --app dev --deployment frontend --expected-replicas 1 --revision prevsha
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "detected as OutOfSync" \
    && contains "$(output)" "reverted drift" \
    && contains "$(output)" "rollback restored previous revision prevsha" \
    && contains "$(calls)" "kubectl -n dev scale deployment/frontend --replicas=2" \
    && contains "$(calls)" 'patch application micro-demo-dev --type=merge -p {"spec":{"syncPolicy":{"automated":null}}}'; then
    return 0
  fi
  diagnose
  return 1
}

test_gitops_scripts_syntax_and_docs() {
  local f
  for f in scripts/gitops-up.sh scripts/gitops-sync.sh scripts/gitops-drift-proof.sh; do
    bash -n "$f" || return 1
    [ -x "$f" ] || { echo "  $f is not executable"; return 1; }
  done
  grep -q 'LoadRestrictionsNone' docs/gitops.md || return 1
  grep -q 'gitops-drift-proof.sh' docs/gitops.md || return 1
  grep -q 'gitops-sync.sh rollback' docs/gitops.md || return 1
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

run_test_case "app-of-apps, AppProject and child Applications are wired to dev/staging/prod" test_app_of_apps_manifests
run_test_case "base references the existing service and frontend manifests in place" test_base_reuses_existing_manifests
run_test_case "dev/staging/prod overlays render with per-env namespace, tags, replicas and config" test_overlays_render_per_environment
run_test_case "profiles toggle observability, gitops and IDP components" test_profiles_toggle_optional_layers
run_test_case "core profile fits the documented memory budget" test_core_profile_memory_budget
run_test_case "gitops-up installs Argo CD and app-of-apps when missing" test_gitops_up_installs_argocd
run_test_case "gitops-up is idempotent when Argo CD already exists" test_gitops_up_is_idempotent
run_test_case "gitops-sync status/sync/rollback/wait use Argo CD Applications" test_gitops_sync_helpers
run_test_case "drift proof detects OutOfSync, reverts drift and proves rollback" test_gitops_drift_and_rollback_proof
run_test_case "gitops scripts are executable, valid bash and documented" test_gitops_scripts_syntax_and_docs

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
