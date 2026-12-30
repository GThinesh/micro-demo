#!/usr/bin/env bash
# Guided tour / demo runner for the Library Microservices Showcase.
#
#   scripts/tour.sh list                 list the eleven acceptance scenarios
#   scripts/tour.sh check                capability preflight (tools, cluster, optional layers)
#   scripts/tour.sh <number|slug|all>    run scenarios against the live stack
#   scripts/tour.sh demo [options]       presenter walk: cluster up -> deploy -> all scenarios
#
# Optional layers that are not deployed are skipped with a clear reason and the
# command that enables them; skips do not fail the run (missing core cluster/Kong
# or a failing sub-step does).
set -uo pipefail

for arg in "$@"; do
  if [ "$arg" = "--no-color" ]; then
    export TOUR_NO_COLOR=1
  fi
done

ROOT="${TOUR_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
# shellcheck disable=SC1091
source "$ROOT/scripts/tour-lib.sh"
# shellcheck disable=SC1091
source "$ROOT/scripts/tour-scenarios.sh"

usage() {
  sed -n '2,18p' "${BASH_SOURCE[0]}" | sed 's/^# \{0,1\}//'
  cat <<'EOF'

Options:
  --from N|slug     first scenario for demo/all (default 1)
  --to N|slug       last scenario for demo/all (default 11)
  --skip-up         do not run `make up` (use an existing cluster)
  --skip-build      do not run `make build`
  --skip-deploy     do not run `make deploy` (use already deployed services)
  --skip-setup      shorthand for --skip-up --skip-build --skip-deploy
  --dry-run         print the planned setup commands and scenarios without running them
  --no-color        disable ANSI colors (also honours NO_COLOR)
  -h, --help        show this help

Examples:
  scripts/tour.sh check
  scripts/tour.sh 1                 # borrow saga + compensation
  scripts/tour.sh pii-audit         # scenario 5 by slug
  scripts/tour.sh all               # scenarios 1..11 against the live stack
  scripts/tour.sh demo --skip-setup # full presenter walk with an already deployed stack
EOF
}

report_capabilities() {
  local tool layer present
  say "Toolchain:"
  for tool in kubectl curl python3 make pnpm k6 sops cosign syft argocd istioctl; do
    if command -v "$tool" >/dev/null 2>&1; then
      printf '  %-10s available\n' "$tool"
    else
      printf '  %-10s missing\n' "$tool"
    fi
  done

  say "Core:"
  if cluster_reachable; then
    printf '  %-14s reachable (%s)\n' cluster "${CLUSTER_NAME:-micro-demo}"
  else
    printf '  %-14s unreachable (run: make up)\n' cluster
  fi
  if kong_reachable; then
    printf '  %-14s ready at %s\n' kong "$KONG"
  else
    printf '  %-14s unreachable at %s (run: make up && make deploy)\n' kong "$KONG"
  fi

  say "Optional layers:"
  for layer in observability gitops idp canary kyverno autoscaling; do
    if layer_present "$layer"; then present="deployed/available"; else present="not deployed"; fi
    printf '  %-14s %s\n' "$layer" "$present"
  done

  say "Scenario helpers:"
  for helper in scripts/e2e.sh scripts/mesh-proof.sh scripts/vault-pii-proof.sh \
    scripts/resilience-fault-injection.sh scripts/resilience-pod-kill.sh \
    scripts/autoscaling-demo.sh scripts/alerts-scenario.sh scripts/backstage-up.sh; do
    if [ -f "$ROOT/$helper" ]; then
      printf '  %-44s present\n' "$helper"
    else
      printf '  %-44s missing\n' "$helper"
    fi
  done
}

cmd_list() {
  local i
  say "Guided tour scenarios (${SCENARIO_COUNT}):"
  for i in $(seq 1 "$SCENARIO_COUNT"); do
    printf ' %2d  %-18s %s\n' "$i" "${SCENARIO_SLUGS[$((i - 1))]}" "${SCENARIO_TITLES[$((i - 1))]}"
    printf '     run: scripts/tour.sh %s | status: %s\n' "$i" "${SCENARIO_STATUS[$((i - 1))]}"
    printf '     needs: %s\n' "${SCENARIO_PREREQS[$((i - 1))]}"
  done
}

setup_step() {
  local desc="$1"
  shift
  step_line "$desc"
  printf '%s     $ %s%s\n' "$C_DIM" "$(format_cmd "$@")" "$C_OFF"
  local status=0
  "$@" || status=$?
  if [ "$status" -ne 0 ]; then
    printf '%s[FAILED]%s %s (exit %s)\n' "$C_FAIL" "$C_OFF" "$desc" "$status" >&2
    return 1
  fi
  printf '  %s[ok]%s %s\n' "$C_PASS" "$C_OFF" "$desc"
  return 0
}

report_layers_compact() {
  local layer note
  say "Optional layers:"
  for layer in observability gitops idp canary kyverno autoscaling; do
    case "$layer" in
      observability) note="scripts/observability-up.sh [--profile full|lean]" ;;
      gitops) note="ArgoCD + platform/gitops (ticket 22)" ;;
      idp) note="scripts/backstage-up.sh --detach (tickets 28/29)" ;;
      canary) note="Argo Rollouts + Istio VirtualService (ticket 23)" ;;
      kyverno) note="Kyverno verifyImages policy (ticket 24)" ;;
      autoscaling) note="scripts/autoscaling-install.sh (ticket 26)" ;;
      *) note="" ;;
    esac
    if layer_present "$layer"; then
      printf '  %-14s deployed/available\n' "$layer"
    else
      printf '  %-14s not deployed (enable: %s)\n' "$layer" "$note"
    fi
  done
}

print_summary() {
  local from="$1" to="$2" passed="$3" skipped="$4" failed="$5" i
  section "Tour summary (scenarios $from..$to)"
  for i in $(seq "$from" "$to"); do
    printf ' %2d  %-6s %s\n' "$i" "${SCENARIO_RESULTS[$i]:-?}" "${SCENARIO_TITLES[$((i - 1))]}"
  done
  printf '\n%d passed, %d skipped (optional layer not deployed), %d failed\n' "$passed" "$skipped" "$failed"
  if [ "$skipped" -gt 0 ]; then
    say "Skipped scenarios can be re-run after enabling the optional layer shown in their [skip] messages."
  fi
  if [ "$failed" -gt 0 ]; then
    say "Failed scenarios need attention; see the [failed] lines above and docs/tour-scenarios.md."
  fi
}

run_range() {
  local from="$1" to="$2" n passed=0 skipped=0 failed=0
  SCENARIO_RESULTS=()
  section "Guided scenarios $from..$to"
  for n in $(seq "$from" "$to"); do
    run_scenario_by_number "$n"
    SCENARIO_RESULTS[$n]="$SCENARIO_RESULT"
    case "$SCENARIO_RESULT" in
      PASS) passed=$((passed + 1)) ;;
      SKIP) skipped=$((skipped + 1)) ;;
      *) failed=$((failed + 1)) ;;
    esac
  done
  print_summary "$from" "$to" "$passed" "$skipped" "$failed"
  [ "$failed" -eq 0 ]
}

cmd_demo() {
  local from=1 to=11 skip_up=0 skip_build=0 skip_deploy=0 dry_run=0
  local arg idx
  while [ $# -gt 0 ]; do
    case "$1" in
      --from)
        [ $# -ge 2 ] || { echo "tour: --from requires a scenario number or slug" >&2; exit 2; }
        idx="$(scenario_index_from_name "$2")" || { echo "tour: unknown scenario '$2'" >&2; exit 2; }
        from="$idx"; shift 2 ;;
      --from=*)
        idx="$(scenario_index_from_name "${1#--from=}")" || { echo "tour: unknown scenario '${1#--from=}'" >&2; exit 2; }
        from="$idx"; shift ;;
      --to)
        [ $# -ge 2 ] || { echo "tour: --to requires a scenario number or slug" >&2; exit 2; }
        idx="$(scenario_index_from_name "$2")" || { echo "tour: unknown scenario '$2'" >&2; exit 2; }
        to="$idx"; shift 2 ;;
      --to=*)
        idx="$(scenario_index_from_name "${1#--to=}")" || { echo "tour: unknown scenario '${1#--to=}'" >&2; exit 2; }
        to="$idx"; shift ;;
      --skip-up) skip_up=1; shift ;;
      --skip-build) skip_build=1; shift ;;
      --skip-deploy) skip_deploy=1; shift ;;
      --skip-setup) skip_up=1; skip_build=1; skip_deploy=1; shift ;;
      --dry-run) dry_run=1; shift ;;
      --no-color) shift ;;
      -h|--help) usage; return 0 ;;
      *) echo "tour: unknown demo argument '$1'" >&2; usage >&2; return 2 ;;
    esac
  done
  if [ "$from" -gt "$to" ]; then
    echo "tour: --from ($from) must not be greater than --to ($to)" >&2
    exit 2
  fi

  if [ "$dry_run" = 1 ]; then
    section "Guided demo plan (dry run)"
    say "Setup:"
    say "  - make doctor"
    if [ "$skip_up" = 0 ]; then say "  - make up"; fi
    say "  - make smoke"
    if [ "$skip_build" = 0 ]; then say "  - make build"; fi
    if [ "$skip_deploy" = 0 ]; then say "  - make deploy"; fi
    say "Optional layers: reported (never auto-applied) - skip cleanly when absent."
    say "Scenarios $from..$to:"
    for n in $(seq "$from" "$to"); do
      printf '  Scenario %2d: %s\n' "$n" "${SCENARIO_TITLES[$((n - 1))]}"
      printf '     run: scripts/tour.sh %s\n' "$n"
      printf '     steps: %s\n' "${SCENARIO_DRY_RUN_HINTS[$((n - 1))]}"
    done
    return 0
  fi

  section "Setup: cluster up -> deploy"
  setup_step "Toolchain check (make doctor)" make -C "$ROOT" doctor || { echo "tour: setup failed at doctor; run make doctor to see missing tools" >&2; return 1; }
  if [ "$skip_up" = 0 ]; then
    setup_step "Create kind cluster, local registry, platform layer and Kong (make up)" make -C "$ROOT" up \
      || { echo "tour: setup failed at make up" >&2; return 1; }
  fi
  setup_step "Platform smoke checks (make smoke)" make -C "$ROOT" smoke \
    || { echo "tour: setup failed at make smoke; run make smoke for details" >&2; return 1; }
  if [ "$skip_build" = 0 ]; then
    setup_step "Build service jars and SPA (make build)" make -C "$ROOT" build \
      || { echo "tour: setup failed at make build" >&2; return 1; }
  fi
  if [ "$skip_deploy" = 0 ]; then
    setup_step "Build/push images and deploy dev services, data stores and Kong routes (make deploy)" make -C "$ROOT" deploy \
      || { echo "tour: setup failed at make deploy" >&2; return 1; }
  fi

  section "Optional layers"
  report_layers_compact

  run_range "$from" "$to"
}

cmd_scenario() {
  local name="" dry_run=0 arg idx
  while [ $# -gt 0 ]; do
    case "$1" in
      --dry-run) dry_run=1; shift ;;
      --no-color) shift ;;
      -h|--help) usage; return 0 ;;
      -*) echo "tour: unknown scenario argument '$1'" >&2; return 2 ;;
      *)
        [ -z "$name" ] || { echo "tour: only one scenario may be given" >&2; return 2; }
        name="$1"; shift ;;
    esac
  done
  [ -n "$name" ] || { echo "tour: scenario number or slug required" >&2; usage >&2; return 2; }

  if [ "$name" = "all" ] || [ "$name" = "scenarios" ]; then
    run_range 1 "$SCENARIO_COUNT"
    return $?
  fi

  idx="$(scenario_index_from_name "$name")" || { echo "tour: unknown scenario '$name' (try: scripts/tour.sh list)" >&2; return 2; }

  if [ "$dry_run" = 1 ]; then
    say "Scenario $idx: ${SCENARIO_TITLES[$((idx - 1))]}"
    say "  run: scripts/tour.sh $idx"
    say "  steps: ${SCENARIO_DRY_RUN_HINTS[$((idx - 1))]}"
    say "  needs: ${SCENARIO_PREREQS[$((idx - 1))]}"
    say "  status: ${SCENARIO_STATUS[$((idx - 1))]}"
    return 0
  fi

  SCENARIO_RESULTS=()
  run_scenario_by_number "$idx"
  SCENARIO_RESULTS[$idx]="$SCENARIO_RESULT"
  case "$SCENARIO_RESULT" in
    PASS) return 0 ;;
    SKIP) return 0 ;;
    *) return 1 ;;
  esac
}

case "${1:-}" in
  list|scenarios)
    cmd_list ;;
  check|preflight)
    report_capabilities ;;
  demo)
    shift
    cmd_demo "$@" ;;
  -h|--help|help|"")
    usage ;;
  *)
    cmd_scenario "$@" ;;
esac
