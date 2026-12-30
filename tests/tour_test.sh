#!/usr/bin/env bash
# Behavior tests for the guided tour runner (scripts/tour.sh). Uses stubbed
# kubectl/curl/make/scripts so no cluster is required and nothing is mutated.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PYTHON_DIR="$(dirname "$(command -v python3 2>/dev/null || echo /usr/bin/python3)")"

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
STATE_DIR="$(make_temp_dir)"
OUT=""
ERR=""

write_stub "$STUB_DIR" kubectl <<'EOF'
#!/bin/sh
echo "kubectl $*" >> "$STUB_STATE/calls.log"
case "$*" in
  *"get namespace dev"*) exit 0 ;;
  *"get crd"*) exit 1 ;;
  *"get rollout"*) exit 1 ;;
  *"get hpa"*) exit 1 ;;
  *"-n observability get deployment prometheus"*) exit 1 ;;
  *"-n argocd get deployment argocd-server"*) exit 1 ;;
  *"get secret partner-api"*) echo "dGVzdA==" ;;
  *"SELECT count(*) FROM audit_record"*) echo "1" ;;
  *"psql"*) echo "UPDATE 1" ;;
  *"get deployment"*) exit 1 ;;
esac
exit 0
EOF

write_stub "$STUB_DIR" curl <<'EOF'
#!/usr/bin/env bash
printf 'curl' >> "$STUB_STATE/calls.log"
for a in "$@"; do printf ' %s' "$a" >> "$STUB_STATE/calls.log"; done
printf '\n' >> "$STUB_STATE/calls.log"

url=""; method="GET"; auth=""; want_code=0; data=""
prev=""
for a in "$@"; do
  case "$prev" in
    -X) method="$a" ;;
    -H)
      case "$a" in Authorization:*) auth="$a" ;; esac ;;
    -o) ;;
    --max-time) ;;
    --data-urlencode) data="$data $a" ;;
  esac
  case "$a" in
    %\{http_code\}) want_code=1 ;;
    http://*|https://*) url="$a" ;;
  esac
  prev="$a"
done

case "$url" in
  *"/protocol/openid-connect/token")
    user="unknown"
    for tok in $data; do
      case "$tok" in username=*) user="${tok#username=}" ;; esac
    done
    printf '{"access_token":"token-%s","token_type":"Bearer"}\n' "$user"
    exit 0 ;;
  *"/api/health")
    exit 22 ;;
  *"/api/circulation/audit/verify")
    if [ "$want_code" = 1 ]; then echo 200; exit 0; fi
    count=0
    [ -f "$STUB_STATE/audit.count" ] && count="$(cat "$STUB_STATE/audit.count")"
    count=$((count + 1))
    printf '%s' "$count" > "$STUB_STATE/audit.count"
    case "$count" in
      1|3) echo '{"valid":true,"recordsChecked":3}' ;;
      *) echo '{"valid":false,"recordsChecked":3,"tamperedPosition":3,"tamperedRecordId":"rec-3","message":"Hash mismatch at position 3"}' ;;
    esac
    exit 0 ;;
  *"/api/search/actuator/metrics/search.index.lag")
    echo '{"name":"search.index.lag","measurements":[{"statistic":"VALUE","value":0}]}'
    exit 0 ;;
  *"/api/catalog/books")
    if [ "$want_code" = 1 ]; then
      if [ "$method" = "POST" ] && [ -z "$auth" ]; then echo 401; else echo 200; fi
    else
      echo '[]'
    fi
    exit 0 ;;
  *"/api/fines")
    if [ "$want_code" = 1 ]; then
      case "$auth" in
        *"token-member1"*) echo 403 ;;
        *"token-librarian1"*) echo 200 ;;
        *) echo 401 ;;
      esac
    else
      echo '{}'
    fi
    exit 0 ;;
esac
if [ "$want_code" = 1 ]; then echo 200; else echo '{}'; fi
exit 0
EOF

write_stub "$STUB_DIR" make <<'EOF'
#!/bin/sh
echo "make $*" >> "$STUB_STATE/calls.log"
exit 0
EOF

write_stub "$STUB_DIR" pnpm <<'EOF'
#!/bin/sh
echo "pnpm $*" >> "$STUB_STATE/calls.log"
exit 0
EOF

for tool in k6 cosign syft sops; do
  write_stub "$STUB_DIR" "$tool" <<'EOF'
#!/bin/sh
exit 0
EOF
done

SCRIPT_STUB="$(make_temp_dir)/script-stub.sh"
cat > "$SCRIPT_STUB" <<'EOF'
#!/usr/bin/env bash
echo "$(basename "$0") $*" >> "$STUB_STATE/scripts.log"
case "${STUB_SCRIPT_FAIL:-}" in
  *"$(basename "$0")"*) echo "stub script failed" >&2; exit 1 ;;
esac
exit 0
EOF
chmod +x "$SCRIPT_STUB"

E2E_STUB="$(make_temp_dir)/e2e-stub.sh"
cat > "$E2E_STUB" <<'EOF'
#!/usr/bin/env bash
echo "e2e $*" >> "$STUB_STATE/scripts.log"
if [ "${STUB_E2E_FAIL:-0}" = "1" ]; then echo "stub e2e failure" >&2; exit 1; fi
exit 0
EOF
chmod +x "$E2E_STUB"

new_case() {
  STATE_DIR="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
  ERR="$STATE_DIR/err.txt"
  unset TOUR_LAYER_OBSERVABILITY TOUR_LAYER_GITOPS TOUR_LAYER_IDP TOUR_LAYER_CANARY \
    TOUR_LAYER_KYVERNO TOUR_LAYER_AUTOSCALING TOUR_E2E_SCRIPT TOUR_MESH_PROOF_SCRIPT \
    TOUR_CANARY_SCRIPT TOUR_FAULT_INJECTION_SCRIPT TOUR_POD_KILL_SCRIPT \
    TOUR_AUTOSCALING_SCRIPT TOUR_GITOPS_SCRIPT TOUR_IDP_SCRIPT TOUR_SUPPLY_CHAIN_SCRIPT \
    TOUR_VAULT_PROOF_SCRIPT TOUR_SKIP_K6_CHECK TOUR_SKIP_TOOL_CHECK STUB_E2E_FAIL STUB_SCRIPT_FAIL
}

run_tour() {
  env PATH="$STUB_DIR:/usr/bin:/bin:${PYTHON_DIR:-}" STUB_STATE="$STATE_DIR" \
    TOUR_E2E_SCRIPT="${TOUR_E2E_SCRIPT:-$E2E_STUB}" \
    TOUR_MESH_PROOF_SCRIPT="${TOUR_MESH_PROOF_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_LAYER_OBSERVABILITY="${TOUR_LAYER_OBSERVABILITY:-0}" \
    TOUR_LAYER_GITOPS="${TOUR_LAYER_GITOPS:-0}" \
    TOUR_LAYER_IDP="${TOUR_LAYER_IDP:-0}" \
    TOUR_LAYER_CANARY="${TOUR_LAYER_CANARY:-0}" \
    TOUR_LAYER_KYVERNO="${TOUR_LAYER_KYVERNO:-0}" \
    TOUR_LAYER_AUTOSCALING="${TOUR_LAYER_AUTOSCALING:-0}" \
    TOUR_CANARY_SCRIPT="${TOUR_CANARY_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_FAULT_INJECTION_SCRIPT="${TOUR_FAULT_INJECTION_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_POD_KILL_SCRIPT="${TOUR_POD_KILL_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_AUTOSCALING_SCRIPT="${TOUR_AUTOSCALING_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_GITOPS_SCRIPT="${TOUR_GITOPS_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_IDP_SCRIPT="${TOUR_IDP_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_SUPPLY_CHAIN_SCRIPT="${TOUR_SUPPLY_CHAIN_SCRIPT:-$SCRIPT_STUB}" \
    TOUR_VAULT_PROOF_SCRIPT="${TOUR_VAULT_PROOF_SCRIPT:-}" \
    TOUR_SKIP_K6_CHECK="${TOUR_SKIP_K6_CHECK:-0}" \
    TOUR_SKIP_TOOL_CHECK="${TOUR_SKIP_TOOL_CHECK:-0}" \
    STUB_E2E_FAIL="${STUB_E2E_FAIL:-0}" \
    STUB_SCRIPT_FAIL="${STUB_SCRIPT_FAIL:-}" \
    bash "$ROOT/scripts/tour.sh" "$@" > "$OUT" 2> "$ERR"
}

output() { cat "$OUT" 2>/dev/null || true; }
errors() { cat "$ERR" 2>/dev/null || true; }
all_output() { cat "$OUT" "$ERR" 2>/dev/null || true; }
calls() { cat "$STATE_DIR/calls.log" 2>/dev/null || true; }
script_calls() { cat "$STATE_DIR/scripts.log" 2>/dev/null || true; }

contains() { grep -qF -- "$2" <<< "$1"; }
contains_i() { grep -qi -- "$2" <<< "$1"; }

diagnose() {
  echo "  stdout:"
  sed 's/^/    /' "$OUT" 2>/dev/null || true
  echo "  stderr:"
  sed 's/^/    /' "$ERR" 2>/dev/null || true
  echo "  calls:"
  sed 's/^/    /' "$STATE_DIR/calls.log" 2>/dev/null || true
  echo "  scripts:"
  sed 's/^/    /' "$STATE_DIR/scripts.log" 2>/dev/null || true
}

# --- tests ------------------------------------------------------------------
test_list_shows_eleven_scenarios() {
  new_case
  run_tour list
  local status=$? out; out="$(output)"
  local n i ok=1
  if [ "$status" -ne 0 ] || ! contains "$out" "Guided tour scenarios (11)"; then ok=0; fi
  for i in $(seq 1 11); do
    contains "$out" "run: scripts/tour.sh $i" || ok=0
  done
  if [ "$ok" = 1 ]; then return 0; fi
  diagnose; return 1
}

test_demo_dry_run_prints_setup_and_all_scenarios() {
  new_case
  run_tour demo --dry-run
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] \
    && contains "$out" "make doctor" && contains "$out" "make up" \
    && contains "$out" "make smoke" && contains "$out" "make build" \
    && contains "$out" "make deploy" && contains "$out" "Scenario  1:" \
    && contains "$out" "Scenario 11:" && contains "$out" "scripts/e2e.sh e2e/loans.spec.ts"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario1_runs_borrow_fines_e2e() {
  new_case
  run_tour 1
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 1" \
    && contains "$(script_calls)" "e2e/loans.spec.ts e2e/fines.spec.ts"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario2_runs_notifications_e2e() {
  new_case
  run_tour 2
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 2" \
    && contains "$(script_calls)" "e2e/notifications.spec.ts"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario5_vault_proof_and_audit_tamper_restore() {
  new_case
  run_tour 5
  local status=$? out; out="$(output)"
  local c; c="$(calls)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 5" \
    && contains "$c" "make -C" && contains "$c" "test-vault-pii" \
    && contains "$out" "Verifier detects tampered row" \
    && contains "$out" "Audit chain verifies clean again after restore" \
    && [ "$(grep -c 'UPDATE audit_record SET payload' "$STATE_DIR/calls.log")" -eq 2 ] \
    && [ "$(cat "$STATE_DIR/audit.count")" = "3" ]; then
    return 0
  fi
  diagnose; return 1
}

test_scenario6_direct_auth_and_role_checks() {
  new_case
  run_tour 6
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 6" \
    && contains "$out" "Anonymous catalog write rejected 401" \
    && contains "$out" "Member token rejected 403" \
    && contains "$out" "Librarian token accepted 200" \
    && contains "$(script_calls)" "e2e/catalog.spec.ts e2e/members.spec.ts"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario7_skips_canary_when_layer_absent() {
  new_case
  TOUR_LAYER_CANARY=0
  run_tour 7
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[skip] Catalog v2 canary" \
    && contains "$out" "scripts/canary-up.sh" \
    && contains "$out" "[SKIP] Scenario 7" \
    && contains "$(script_calls)" "script-stub.sh"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario7_runs_canary_when_layer_present() {
  new_case
  TOUR_LAYER_CANARY=1
  run_tour 7
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 7" \
    && ! contains "$out" "[skip] Catalog v2 canary" \
    && [ "$(grep -c 'script-stub.sh' "$STATE_DIR/scripts.log")" -ge 2 ]; then
    return 0
  fi
  diagnose; return 1
}

test_scenario8_skips_hpa_when_layer_absent() {
  new_case
  TOUR_LAYER_AUTOSCALING=0
  run_tour 8
  local status=$? out; out="$(output)"
  local sc; sc="$(script_calls)"
  if [ "$status" -eq 0 ] && contains "$out" "[SKIP] Scenario 8" \
    && contains "$out" "[skip] k6 load -> HPA" \
    && contains "$out" "scripts/autoscaling-install.sh" \
    && contains "$sc" "all" && contains "$sc" "catalog"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario8_runs_hpa_when_layer_present() {
  new_case
  TOUR_LAYER_AUTOSCALING=1
  TOUR_SKIP_K6_CHECK=1
  run_tour 8
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[PASS] Scenario 8" \
    && ! contains "$out" "[skip] k6 load -> HPA"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario10_skips_when_gitops_layer_absent() {
  new_case
  TOUR_LAYER_GITOPS=0
  run_tour 10
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[SKIP] Scenario 10" \
    && contains "$out" "scripts/gitops-up.sh"; then
    return 0
  fi
  diagnose; return 1
}

test_scenario11_skips_when_idp_layer_absent() {
  new_case
  TOUR_LAYER_IDP=0
  run_tour 11
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] && contains "$out" "[SKIP] Scenario 11" \
    && contains "$out" "scripts/backstage-up.sh"; then
    return 0
  fi
  diagnose; return 1
}

test_failing_substep_makes_scenario_fail_nonzero() {
  new_case
  STUB_E2E_FAIL=1
  run_tour 1
  local status=$? out; out="$(output)"
  if [ "$status" -ne 0 ] && contains "$out" "[FAIL] Scenario 1" \
    && contains "$(errors)" "[failed]"; then
    return 0
  fi
  diagnose; return 1
}

test_check_reports_layer_matrix() {
  new_case
  run_tour check
  local status=$? out; out="$(output)"
  if [ "$status" -eq 0 ] \
    && contains "$out" "Optional layers:" \
    && contains "$out" "observability" && contains "$out" "not deployed" \
    && contains "$out" "gitops" && contains "$out" "idp" \
    && contains "$out" "cluster" && contains "$out" "reachable" \
    && contains "$out" "kong" && contains "$out" "ready"; then
    return 0
  fi
  diagnose; return 1
}

test_demo_skip_setup_runs_range_and_summarises() {
  new_case
  run_tour demo --skip-setup --from 9 --to 10
  local status=$? out; out="$(output)"
  local c; c="$(calls)"
  if [ "$status" -eq 0 ] \
    && contains "$out" "Tour summary (scenarios 9..10)" \
    && contains "$out" "2 skipped" && contains "$out" "0 failed" \
    && contains "$c" "doctor" && contains "$c" "smoke" \
    && ! contains "$c" "make -C $ROOT up" && ! contains "$c" "make -C $ROOT deploy"; then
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

run_test_case "list shows all eleven scenarios with run commands" test_list_shows_eleven_scenarios
run_test_case "demo --dry-run prints setup and all scenarios" test_demo_dry_run_prints_setup_and_all_scenarios
run_test_case "scenario 1 runs the loans and fines Playwright journeys" test_scenario1_runs_borrow_fines_e2e
run_test_case "scenario 2 runs the notifications Playwright journey" test_scenario2_runs_notifications_e2e
run_test_case "scenario 5 runs vault-pii proof and live audit tamper/restore" test_scenario5_vault_proof_and_audit_tamper_restore
run_test_case "scenario 6 runs direct gateway auth and role checks" test_scenario6_direct_auth_and_role_checks
run_test_case "scenario 7 skips the canary cleanly when the layer is absent" test_scenario7_skips_canary_when_layer_absent
run_test_case "scenario 7 runs the canary script when the layer is present" test_scenario7_runs_canary_when_layer_present
run_test_case "scenario 8 skips HPA cleanly when the layer is absent" test_scenario8_skips_hpa_when_layer_absent
run_test_case "scenario 8 runs HPA scenario when installed" test_scenario8_runs_hpa_when_layer_present
run_test_case "scenario 10 skips cleanly when ArgoCD is not deployed" test_scenario10_skips_when_gitops_layer_absent
run_test_case "scenario 11 skips cleanly when Backstage is not running" test_scenario11_skips_when_idp_layer_absent
run_test_case "a failing sub-step yields FAIL and nonzero exit" test_failing_substep_makes_scenario_fail_nonzero
run_test_case "check reports toolchain and optional layer matrix" test_check_reports_layer_matrix
run_test_case "demo --skip-setup runs a scenario range and summarises" test_demo_skip_setup_runs_range_and_summarises

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
