#!/usr/bin/env bash
# Behavior tests for scripts/portability-profiles.sh and
# scripts/portability-check.sh. No cluster required: Kustomize runs offline and
# negative cases use stubbed kubectl + a temporary PORTABILITY_ROOT fixture.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REAL_KUBECTL="$(command -v kubectl 2>/dev/null || true)"
REAL_PYTHON="$(command -v python3 2>/dev/null || true)"
REAL_PYTHON_DIR=""
if [ -n "$REAL_PYTHON" ]; then REAL_PYTHON_DIR="$(dirname "$REAL_PYTHON")"; fi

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

have_real_kustomize() {
  [ -n "$REAL_KUBECTL" ] && "$REAL_KUBECTL" kustomize --help >/dev/null 2>&1
}

have_pyyaml() {
  [ -n "$REAL_PYTHON" ] && "$REAL_PYTHON" -c 'import yaml' >/dev/null 2>&1
}

# ---------------------------------------------------------------------------
# Stub kubectl: offline kustomize renderer for script-level tests.
# ---------------------------------------------------------------------------
STUB_DIR="$(make_temp_dir)"
write_stub "$STUB_DIR" kubectl <<'EOF'
#!/bin/sh
echo "kubectl $*" >> "$STUB_STATE/calls.log"
case "$1" in
  kustomize)
    if [ -n "${STUB_KUSTOMIZE_FAIL:-}" ]; then
      echo "stub kustomize failed" >&2
      exit 1
    fi
    dir=""
    for arg in "$@"; do dir="$arg"; done
    case "$dir" in
      *"/cloud/gke"*) name=gke ;;
      *"/profiles/"*) name="${dir##*/}" ;;
      *) name=unknown ;;
    esac
    if [ -n "${STUB_FAIL_PROFILE:-}" ] && [ "$STUB_FAIL_PROFILE" = "$name" ]; then
      echo "stub: cannot render $name" >&2
      exit 1
    fi
    if [ -n "${REAL_KUBECTL:-}" ] && [ -n "${REAL_REPO:-}" ]; then
      case "$name" in
        gke) real_dir="$REAL_REPO/platform/portability/cloud/gke" ;;
        *) real_dir="$REAL_REPO/platform/portability/profiles/$name" ;;
      esac
      "$REAL_KUBECTL" kustomize --load-restrictor=LoadRestrictionsNone "$real_dir"
    else
      printf 'apiVersion: v1\nkind: ConfigMap\nmetadata:\n  name: stub-%s\n' "$name"
    fi
    if [ "$name" = core ] && [ "${STUB_INJECT_CORE_MARKER:-0}" = 1 ]; then
      printf -- '---\napiVersion: v1\nkind: ConfigMap\nmetadata:\n  name: portability-layer-observability\n  namespace: dev\n'
    fi
    ;;
  -n)
    ns="$2"; verb="$3"; kind="$4"; name="$5"
    if [ -f "$STUB_STATE/layer-$ns-$name" ]; then exit 0; else exit 1; fi
    ;;
  *)
    exit 0
    ;;
esac
EOF

new_case() {
  STATE_DIR="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
  ERR="$STATE_DIR/err.txt"
}

run_profiles() {
  env PATH="$STUB_DIR:/usr/bin:/bin" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/portability-profiles.sh" "$@" > "$OUT" 2> "$ERR"
}

output() { cat "$OUT" 2>/dev/null || true; }
errors() { cat "$ERR" 2>/dev/null || true; }
all_output() { cat "$OUT" "$ERR" 2>/dev/null || true; }

contains() { grep -qF -- "$2" <<< "$1"; }
contains_i() { grep -qi -- "$2" <<< "$1"; }

diagnose() {
  echo "  stdout:"
  sed 's/^/    /' "$OUT" 2>/dev/null || true
  echo "  stderr:"
  sed 's/^/    /' "$ERR" 2>/dev/null || true
  echo "  calls:"
  sed 's/^/    /' "$STATE_DIR/calls.log" 2>/dev/null || true
}

# --- scenario helpers -------------------------------------------------------
test_list_prints_profiles() {
  new_case
  run_profiles list
  local status=$?
  local out; out="$(output)"
  if [ "$status" -eq 0 ] \
    && contains "$out" "core" && contains "$out" "observability" \
    && contains "$out" "gitops" && contains "$out" "idp" && contains "$out" "full" && contains "$out" "gke"; then
    return 0
  fi
  diagnose; return 1
}

test_render_core_outputs_yaml_to_stdout() {
  new_case
  run_profiles render core
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "kind: ConfigMap" && contains "$out" "stub-core" \
    && contains "$(cat "$STATE_DIR/calls.log")" "kustomize"; then
    return 0
  fi
  diagnose; return 1
}

test_render_tag_rewrites_ghcr_images() {
  new_case
  local tag_stub; tag_stub="$(make_temp_dir)"
  write_stub "$tag_stub" kubectl <<'EOF'
#!/bin/sh
if [ "$1" = "kustomize" ]; then
  printf 'apiVersion: apps/v1\nkind: Deployment\nmetadata:\n  name: catalog\nspec:\n  template:\n    spec:\n      containers:\n        - name: catalog\n          image: ghcr.io/gthinesh/micro-demo/catalog:latest\n'
  exit 0
fi
exit 1
EOF
  local status out
  out="$(env PATH="$tag_stub:/usr/bin:/bin" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/portability-profiles.sh" render gke --tag abc123 2>/dev/null)"
  status=$?
  if [ "$status" -eq 0 ] && contains "$out" "ghcr.io/gthinesh/micro-demo/catalog:abc123" \
    && ! contains "$out" ":latest"; then
    return 0
  fi
  echo "  out: $out"; return 1
}

test_render_rejects_unknown_profile_and_bad_tag() {
  new_case
  run_profiles render nope
  local s1=$?
  local err1; err1="$(errors)"
  run_profiles render gke --tag 'bad;tag'
  local s2=$?
  if [ "$s1" -ne 0 ] && contains "$err1" "unknown profile" \
    && [ "$s2" -ne 0 ] && contains "$(errors)" "--tag"; then
    return 0
  fi
  diagnose; return 1
}

test_render_propagates_kustomize_failure() {
  new_case
  STUB_KUSTOMIZE_FAIL=1 run_profiles render gitops
  local status=$?
  if [ "$status" -ne 0 ] && ! contains "$(output)" "kind:"; then
    return 0
  fi
  diagnose; return 1
}

test_render_output_file() {
  new_case
  local outfile="$STATE_DIR/rendered.yaml"
  run_profiles render core --output "$outfile"
  local status=$?
  if [ "$status" -eq 0 ] && [ -f "$outfile" ] && contains "$(cat "$outfile")" "stub-core" \
    && contains "$(errors)" "rendered core"; then
    return 0
  fi
  diagnose; return 1
}

test_status_reports_deployed_and_absent_layers() {
  new_case
  touch "$STATE_DIR/layer-argocd-argocd-server"
  local status out
  out="$(env PATH="$STUB_DIR:/usr/bin:/bin" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/portability-profiles.sh" status 2>&1)"
  status=$?
  if [ "$status" -eq 0 ] \
    && contains "$out" "observability" && contains_i "$out" "not deployed" \
    && contains "$out" "gitops" && contains_i "$out" "deployed" \
    && contains "$out" "idp"; then
    return 0
  fi
  echo "  out: $out"; return 1
}

test_status_requires_kubectl() {
  new_case
  local status
  status="$(env PATH="/usr/bin:/bin" STUB_STATE="$STATE_DIR" \
    bash "$ROOT/scripts/portability-profiles.sh" status > "$OUT" 2> "$ERR"; echo $?)"
  if [ "$status" -ne 0 ] && contains "$(errors)" "kubectl"; then
    return 0
  fi
  diagnose; return 1
}

# Real overlay checks (require kubectl/kustomize offline; no cluster).
test_real_overlays_render_and_toggle_layers() {
  if ! have_real_kustomize; then
    echo "SKIP-DETAIL: kubectl kustomize not available"
    return 0
  fi
  new_case
  local core_out obs_out full_out gke_out
  core_out="$(bash "$ROOT/scripts/portability-profiles.sh" render core 2>/dev/null)"
  obs_out="$(bash "$ROOT/scripts/portability-profiles.sh" render observability 2>/dev/null)"
  full_out="$(bash "$ROOT/scripts/portability-profiles.sh" render full 2>/dev/null)"
  gke_out="$(bash "$ROOT/scripts/portability-profiles.sh" render gke --tag deadbeef 2>/dev/null)"
  if contains "$core_out" "kind: Deployment" && ! contains "$core_out" "portability-layer-observability" \
    && contains "$obs_out" "portability-layer-observability" \
    && contains "$obs_out" "name: prometheus" \
    && contains "$full_out" "portability-layer-gitops" && contains "$full_out" "portability-layer-idp" \
    && contains "$gke_out" "ghcr.io/gthinesh/micro-demo/catalog:deadbeef" \
    && contains "$gke_out" "name: cloud-sql-proxy" \
    && ! contains "$gke_out" "localhost:5001"; then
    return 0
  fi
  echo "  core=$(printf '%s\n' "$core_out" | grep -c '^kind:') obs=$(printf '%s\n' "$obs_out" | grep -c '^kind:') full=$(printf '%s\n' "$full_out" | grep -c '^kind:') gke=$(printf '%s\n' "$gke_out" | grep -c '^kind:')"
  echo "  gke local registry refs: $(printf '%s\n' "$gke_out" | grep -c 'localhost:5001')"
  echo "  gke tag: $(printf '%s\n' "$gke_out" | grep -c 'catalog:deadbeef')"
  echo "  gke proxy: $(printf '%s\n' "$gke_out" | grep -c 'name: cloud-sql-proxy')"
  echo "  conds: $(contains "$core_out" "kind: Deployment" && echo 1 || echo 0)$(! contains "$core_out" "portability-layer-observability" && echo 1 || echo 0)$(contains "$obs_out" "portability-layer-observability" && echo 1 || echo 0)$(contains "$obs_out" "name: prometheus" && echo 1 || echo 0)$(contains "$full_out" "portability-layer-gitops" && echo 1 || echo 0)$(contains "$full_out" "portability-layer-idp" && echo 1 || echo 0)$(contains "$gke_out" "ghcr.io/gthinesh/micro-demo/catalog:deadbeef" && echo 1 || echo 0)$(contains "$gke_out" "name: cloud-sql-proxy" && echo 1 || echo 0)$(! contains "$gke_out" "localhost:5001" && echo 1 || echo 0)"
  return 1
}

# --- portability-check.sh tests --------------------------------------------
make_fixture_root() {
  local fix="$1"
  mkdir -p "$fix/platform/portability/profiles/core" \
    "$fix/platform/portability/profiles/observability" \
    "$fix/platform/portability/profiles/gitops" \
    "$fix/platform/portability/profiles/idp" \
    "$fix/platform/portability/profiles/full" \
    "$fix/platform/portability/cloud/gke" \
    "$fix/docs/adr"
  local p
  for p in core observability gitops idp full; do
    printf 'apiVersion: kustomize.config.k8s.io/v1beta1\nkind: Kustomization\n' \
      > "$fix/platform/portability/profiles/$p/kustomization.yaml"
  done
  printf 'apiVersion: kustomize.config.k8s.io/v1beta1\nkind: Kustomization\n' \
    > "$fix/platform/portability/cloud/gke/kustomization.yaml"
  cp "$ROOT/docs/portability.md" "$fix/docs/portability.md"
  cp "$ROOT/docs/tour.md" "$fix/docs/tour.md"
  cp "$ROOT/docs/tour-scenarios.md" "$fix/docs/tour-scenarios.md"
  cp "$ROOT/GLOSSARY.md" "$fix/GLOSSARY.md"
  cp "$ROOT/docs/adr/0001-local-first-kind-podman-profiles.md" "$fix/docs/adr/"
}

run_check() {
  local fix="$1"; shift
  env PATH="$STUB_DIR:/usr/bin:/bin:${REAL_PYTHON_DIR:-}" \
    STUB_STATE="$STATE_DIR" REAL_KUBECTL="$REAL_KUBECTL" REAL_REPO="$ROOT" \
    PORTABILITY_ROOT="$fix" "$@" \
    bash "$ROOT/scripts/portability-check.sh" > "$OUT" 2> "$ERR"
}

test_check_passes_on_valid_repo() {
  if ! have_real_kustomize || ! have_pyyaml; then
    echo "SKIP-DETAIL: real kustomize or PyYAML unavailable"
    return 0
  fi
  new_case
  bash "$ROOT/scripts/portability-check.sh" > "$OUT" 2> "$ERR"
  local status=$?
  if [ "$status" -eq 0 ] && contains "$(output)" "portability-check: " \
    && contains "$(output)" "0 failed" \
    && contains "$(output)" "PASS: profile gke renders through Kustomize"; then
    return 0
  fi
  diagnose; return 1
}

test_check_fixture_passes_with_stubbed_renderer() {
  if ! have_real_kustomize || ! have_pyyaml; then
    echo "SKIP-DETAIL: real kustomize or PyYAML unavailable"
    return 0
  fi
  new_case
  local fix; fix="$(make_temp_dir)"
  make_fixture_root "$fix"
  run_check "$fix"
  local status=$?
  if [ "$status" -eq 0 ] && contains "$(output)" "0 failed"; then
    return 0
  fi
  diagnose; return 1
}

test_check_fails_when_doc_misses_swap() {
  if ! have_real_kustomize || ! have_pyyaml; then
    echo "SKIP-DETAIL: real kustomize or PyYAML unavailable"
    return 0
  fi
  new_case
  local fix; fix="$(make_temp_dir)"
  make_fixture_root "$fix"
  grep -v -i "cloud sql" "$fix/docs/portability.md" > "$fix/docs/portability.tmp"
  mv "$fix/docs/portability.tmp" "$fix/docs/portability.md"
  run_check "$fix"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(all_output)" "cloud sql"; then
    return 0
  fi
  diagnose; return 1
}

test_check_fails_when_profile_render_fails() {
  if ! have_pyyaml; then
    echo "SKIP-DETAIL: PyYAML unavailable"
    return 0
  fi
  new_case
  local fix; fix="$(make_temp_dir)"
  make_fixture_root "$fix"
  run_check "$fix" STUB_FAIL_PROFILE=gke
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(all_output)" "profile gke failed to render"; then
    return 0
  fi
  diagnose; return 1
}

test_check_fails_when_core_gets_layer_marker() {
  if ! have_real_kustomize || ! have_pyyaml; then
    echo "SKIP-DETAIL: real kustomize or PyYAML unavailable"
    return 0
  fi
  new_case
  local fix; fix="$(make_temp_dir)"
  make_fixture_root "$fix"
  run_check "$fix" STUB_INJECT_CORE_MARKER=1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(all_output)" "core has no optional layer toggles"; then
    return 0
  fi
  diagnose; return 1
}

test_check_fails_when_glossary_missing() {
  if ! have_real_kustomize || ! have_pyyaml; then
    echo "SKIP-DETAIL: real kustomize or PyYAML unavailable"
    return 0
  fi
  new_case
  local fix; fix="$(make_temp_dir)"
  make_fixture_root "$fix"
  rm -f "$fix/GLOSSARY.md"
  run_check "$fix"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(all_output)" "GLOSSARY.md exists"; then
    return 0
  fi
  diagnose; return 1
}

test_check_requires_python_yaml() {
  new_case
  local status
  env PATH="/usr/bin:/bin" PORTABILITY_ROOT="$ROOT" \
    bash "$ROOT/scripts/portability-check.sh" > "$OUT" 2> "$ERR"
  status=$?
  if [ "$status" -ne 0 ] && contains "$(all_output)" "python3"; then
    return 0
  fi
  diagnose; return 1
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

run_test_case "list prints every profile and the GKE overlay" test_list_prints_profiles
run_test_case "render core emits YAML to stdout via Kustomize" test_render_core_outputs_yaml_to_stdout
run_test_case "render --tag rewrites GHCR image tags" test_render_tag_rewrites_ghcr_images
run_test_case "render rejects unknown profile and invalid tag" test_render_rejects_unknown_profile_and_bad_tag
run_test_case "render propagates Kustomize failure" test_render_propagates_kustomize_failure
run_test_case "render --output writes a file and reports to stderr" test_render_output_file
run_test_case "status reports deployed and absent optional layers" test_status_reports_deployed_and_absent_layers
run_test_case "status requires kubectl" test_status_requires_kubectl
run_test_case "real overlays render and toggle layer markers" test_real_overlays_render_and_toggle_layers
run_test_case "portability-check passes on the real repo overlays/docs" test_check_passes_on_valid_repo
run_test_case "portability-check passes on a fixture with stubbed Kustomize" test_check_fixture_passes_with_stubbed_renderer
run_test_case "portability-check fails when docs omit the Cloud SQL swap" test_check_fails_when_doc_misses_swap
run_test_case "portability-check fails when a profile cannot render" test_check_fails_when_profile_render_fails
run_test_case "portability-check fails when core includes a layer marker" test_check_fails_when_core_gets_layer_marker
run_test_case "portability-check fails when GLOSSARY.md is missing" test_check_fails_when_glossary_missing
run_test_case "portability-check requires python3 with PyYAML" test_check_requires_python_yaml

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
