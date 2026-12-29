#!/usr/bin/env bash
# Behavior tests for the platform scripts (platform-up/down/smoke, host-probe)
# at their CLI seam, using stubbed kind/podman/kubectl/curl commands.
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

write_stub() {
  local dir="$1" tool="$2"
  cat > "$dir/$tool"
  chmod +x "$dir/$tool"
}

STUB_DIR="$(make_temp_dir)"

write_stub "$STUB_DIR" kind <<'EOF'
#!/bin/sh
echo "kind $*" >> "$STUB_STATE/calls.log"
case "$1" in
  get)
    if [ -f "$STUB_STATE/cluster" ]; then echo micro-demo; fi
    ;;
  create)
    if [ "${STUB_KIND_CREATE_FAIL:-0}" = 1 ]; then echo "kind create failed" >&2; exit 1; fi
    touch "$STUB_STATE/cluster"
    ;;
  delete)
    if [ "${STUB_KIND_FAIL:-0}" = 1 ]; then echo "kind delete failed" >&2; exit 1; fi
    rm -f "$STUB_STATE/cluster"
    ;;
  --version)
    echo "kind version 0.33.0"
    ;;
esac
exit 0
EOF

write_stub "$STUB_DIR" podman <<'EOF'
#!/bin/sh
echo "podman $*" >> "$STUB_STATE/calls.log"
case "$1" in
  container)
    if [ "$2" = "exists" ]; then
      [ -f "$STUB_STATE/registry" ] && exit 0 || exit 1
    fi
    ;;
  run)
    touch "$STUB_STATE/registry"
    ;;
  inspect)
    echo "kind "
    ;;
  rm)
    if [ "${STUB_PODMAN_RM_FAIL:-0}" = 1 ]; then exit 1; fi
    rm -f "$STUB_STATE/registry"
    ;;
  push)
    if [ "${STUB_PUSH_FAIL:-0}" = 1 ]; then echo "push failed" >&2; exit 1; fi
    ;;
esac
exit 0
EOF

write_stub "$STUB_DIR" kubectl <<'EOF'
#!/bin/sh
echo "kubectl $*" >> "$STUB_STATE/calls.log"
case "$*" in
  *version*--client*) echo "Client Version: v1.38.0" ;;
  "get namespace "*)
    if [ "${STUB_MISSING_NS:-}" = "$3" ]; then exit 1; fi
    ;;
  *"get deployment istiod"*)
    if [ "${STUB_ISTIO_MISSING:-0}" = 1 ] && [ ! -f "$STUB_STATE/istio" ]; then exit 1; fi
    ;;
  *"get daemonset ztunnel"*|*"get daemonset istio-cni-node"*)
    if [ "${STUB_ISTIO_MISSING:-0}" = 1 ]; then exit 1; fi
    ;;
  *"get crd gateways.gateway.networking.k8s.io"*)
    if [ "${STUB_ISTIO_MISSING:-0}" = 1 ] && [ ! -f "$STUB_STATE/istio" ]; then exit 1; fi
    ;;
  *" wait "*) exit "${STUB_PULL_FAIL:-0}" ;;
esac
exit 0
EOF

write_stub "$STUB_DIR" istioctl <<'EOF'
#!/bin/sh
echo "istioctl $*" >> "$STUB_STATE/calls.log"
case "$1" in
  version) echo "client version: 1.32.2" ;;
  install) touch "$STUB_STATE/istio" ;;
esac
exit 0
EOF

write_stub "$STUB_DIR" curl <<'EOF'
#!/bin/sh
echo "curl $*" >> "$STUB_STATE/calls.log"
case "$*" in
  *probe*)
    printf '%s' "${STUB_PROBE_CODE:-200}"
    ;;
  *"_catalog"*)
    if [ "${STUB_CATALOG_MISSING:-0}" = 1 ]; then
      echo '{"repositories":[]}'
    else
      echo '{"repositories":["demo/registry-test"]}'
    fi
    ;;
  *"-o"*)
    prev=""
    for a in "$@"; do
      if [ "$prev" = "-o" ] && [ "$a" != "/dev/null" ]; then
        printf 'stub' > "$a"
      fi
      prev="$a"
    done
    ;;
esac
exit 0
EOF

# Fresh state and HOME per test; sets STATE_DIR, TEST_HOME, OUT.
new_case() {
  STATE_DIR="$(make_temp_dir)"
  TEST_HOME="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

run_platform() {
  local script="$1"
  shift
  env PATH="$STUB_DIR:/usr/bin:/bin" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" "$@" \
    bash "$ROOT/scripts/$script" > "$OUT" 2>&1
}

calls() {
  cat "$STATE_DIR/calls.log" 2>/dev/null || true
}

output() {
  cat "$OUT"
}

contains() {
  printf '%s\n' "$1" | grep -qF -- "$2"
}

contains_i() {
  printf '%s\n' "$1" | grep -qi -- "$2"
}

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT"
  echo "  calls:"
  calls | sed 's/^/    /'
}

test_up_creates_everything() {
  new_case
  run_platform platform-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "platform ready" \
    && contains "$(calls)" "kind create cluster" \
    && contains "$(calls)" "podman run" \
    && contains "$(calls)" "kubectl apply -f platform/namespaces.yaml" \
    && contains "$(calls)" "kubectl apply -f platform/istio.yaml" \
    && contains "$(calls)" "kubectl apply -f platform/kong.yaml" \
    && contains "$(calls)" "kubectl apply -f platform/vault.yaml" \
    && contains "$(calls)" "kubectl apply -f platform/minio.yaml" \
    && contains "$(calls)" "kubectl -n dev rollout status statefulset/minio" \
    && contains "$(calls)" "kubectl apply -f platform/mailpit.yaml" \
    && contains "$(calls)" "kubectl -n mailpit rollout status deployment/mailpit" \
    && contains "$(calls)" "kubectl -n dev rollout status deployment/vault" \
    && contains "$(calls)" "kubectl -n dev rollout status deployment/waypoint" \
    && contains "$(calls)" "rollout status deployment/kong" \
    && [ -f "$STATE_DIR/cluster" ] \
    && [ -f "$STATE_DIR/registry" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_up_is_idempotent() {
  new_case
  touch "$STATE_DIR/cluster" "$STATE_DIR/registry"
  run_platform platform-up.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "already exists" \
    && ! contains "$(calls)" "kind create cluster" \
    && ! contains "$(calls)" "podman run"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_installs_istio_ambient_when_missing() {
  new_case
  run_platform platform-up.sh STUB_ISTIO_MISSING=1
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "Gateway API CRDs v1.7.0" \
    && contains "$(output)" "Istio ambient profile 1.32.2" \
    && contains "$(calls)" "istioctl install --set profile=ambient --skip-confirmation" \
    && contains "$(calls)" "kubectl apply -f platform/istio.yaml" \
    && [ -f "$STATE_DIR/istio" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_down_removes_cluster_and_registry() {
  new_case
  touch "$STATE_DIR/cluster" "$STATE_DIR/registry"
  run_platform platform-down.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "removed" \
    && contains "$(calls)" "kind delete cluster --name micro-demo" \
    && contains "$(calls)" "podman rm -f -v kind-registry" \
    && [ ! -f "$STATE_DIR/cluster" ] \
    && [ ! -f "$STATE_DIR/registry" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_down_reports_failure() {
  new_case
  touch "$STATE_DIR/cluster" "$STATE_DIR/registry"
  run_platform platform-down.sh STUB_KIND_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ] \
    && contains "$(output)" "teardown failed" \
    && ! contains "$(output)" "removed"; then
    return 0
  fi
  diagnose
  return 1
}

test_smoke_passes_on_healthy_platform() {
  new_case
  run_platform platform-smoke.sh
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "all OK" \
    && contains "$(calls)" "kubectl -n istio-system get deployment istiod" \
    && contains "$(calls)" "kubectl -n dev get gateway waypoint" \
    && contains "$(calls)" "kubectl -n dev get deployment vault" \
    && contains "$(calls)" "kubectl -n mailpit get deployment mailpit" \
    && contains "$(calls)" "kubectl -n dev get deployment notifications" \
    && contains "$(calls)" "kubectl -n dev get statefulset minio" \
    && contains "$(calls)" "kubectl -n dev run registry-pull-test"; then
    return 0
  fi
  diagnose
  return 1
}

test_smoke_fails_on_non_200_probe() {
  new_case
  run_platform platform-smoke.sh STUB_PROBE_CODE=503
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "503"; then
    return 0
  fi
  diagnose
  return 1
}

test_smoke_fails_on_missing_namespace() {
  new_case
  run_platform platform-smoke.sh STUB_MISSING_NS=staging
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "staging"; then
    return 0
  fi
  diagnose
  return 1
}

test_smoke_fails_on_registry_pull_failure() {
  new_case
  run_platform platform-smoke.sh STUB_PULL_FAIL=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "could not pull"; then
    return 0
  fi
  diagnose
  return 1
}

test_host_probe_checks_200() {
  new_case
  run_platform host-probe.sh
  local status=$?
  if [ "$status" -eq 0 ] && contains "$(output)" "host probe: HTTP 200"; then
    return 0
  fi
  diagnose
  return 1
}

test_host_probe_fails_on_non_200() {
  new_case
  run_platform host-probe.sh STUB_PROBE_CODE=503
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "503"; then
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

run_test_case "up creates cluster, registry, manifests and waits for rollouts" test_up_creates_everything
run_test_case "up installs Istio ambient when it is missing" test_up_installs_istio_ambient_when_missing
run_test_case "up is idempotent when cluster and registry exist" test_up_is_idempotent
run_test_case "down removes cluster and registry" test_down_removes_cluster_and_registry
run_test_case "down reports failure instead of claiming success" test_down_reports_failure
run_test_case "smoke passes on a healthy platform" test_smoke_passes_on_healthy_platform
run_test_case "smoke fails when Kong probe is not 200" test_smoke_fails_on_non_200_probe
run_test_case "smoke fails when a namespace is missing" test_smoke_fails_on_missing_namespace
run_test_case "smoke fails when in-cluster registry pull fails" test_smoke_fails_on_registry_pull_failure
run_test_case "host probe passes on HTTP 200" test_host_probe_checks_200
run_test_case "host probe fails on non-200" test_host_probe_fails_on_non_200

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
