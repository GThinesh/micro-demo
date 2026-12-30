#!/usr/bin/env bash
# Shared helpers for the guided tour runner (scripts/tour.sh and
# scripts/tour-scenarios.sh). Sourced, not executed.
#
# Test hooks (all optional):
#   TOUR_ROOT, TOUR_KONG_URL, TOUR_BACKSTAGE_URL, TOUR_CURL_TIMEOUT,
#   TOUR_NO_COLOR=1, TOUR_LAYER_<LAYER>=0|1 (observability, gitops, idp, canary,
#   kyverno, autoscaling), TOUR_E2E_SCRIPT, TOUR_*_SCRIPT (see scenarios).
#   Commands are resolved from PATH, so tests can prepend stubs.

ROOT="${TOUR_ROOT:-$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)}"
if [ -f "$ROOT/platform/config.sh" ]; then
  # shellcheck disable=SC1091
  source "$ROOT/platform/config.sh"
fi
KONG="${TOUR_KONG_URL:-http://localhost:${KONG_HOST_PORT:-8000}}"
BACKSTAGE_URL="${TOUR_BACKSTAGE_URL:-http://localhost:3000}"
TOUR_CURL_TIMEOUT="${TOUR_CURL_TIMEOUT:-15}"

C_OFF=""
C_PASS=""
C_FAIL=""
C_SKIP=""
C_DIM=""
if [ "${TOUR_NO_COLOR:-0}" != "1" ] && [ -z "${NO_COLOR:-}" ] && [ -t 1 ]; then
  C_OFF=$'\033[0m'
  C_PASS=$'\033[32m'
  C_FAIL=$'\033[31m'
  C_SKIP=$'\033[33m'
  C_DIM=$'\033[2m'
fi

say() { printf '%s\n' "$*"; }
section() { printf '\n%s== %s ==%s\n' "$C_DIM" "$*" "$C_OFF"; }
hint() { printf '%s     evidence: %s%s\n' "$C_DIM" "$*" "$C_OFF"; }
step_line() { printf '  -> %s\n' "$*"; }

format_cmd() {
  local out="" arg
  for arg in "$@"; do
    out+=" $(printf '%q' "$arg")"
  done
  printf '%s' "${out# }"
}

# ---------------------------------------------------------------------------
# Result bookkeeping for a scenario's sub-steps
# ---------------------------------------------------------------------------
SUB_PASS=0
SUB_FAIL=0
SUB_SKIP=0
SCENARIO_RESULT=""

scenario_begin() {
  local number="$1" total="$2" title="$3"
  SUB_PASS=0
  SUB_FAIL=0
  SUB_SKIP=0
  SCENARIO_RESULT=""
  printf '\n%s[Scenario %s/%s]%s %s\n' "$C_DIM" "$number" "$total" "$C_OFF" "$title"
}

pass_substep() {
  SUB_PASS=$((SUB_PASS + 1))
  printf '  %s[ok]%s %s\n' "$C_PASS" "$C_OFF" "$1"
}

fail_substep() {
  local desc="$1" reason="${2:-}"
  SUB_FAIL=$((SUB_FAIL + 1))
  printf '  %s[failed]%s %s%s\n' "$C_FAIL" "$C_OFF" "$desc" "${reason:+ — $reason}" >&2
}

skip_substep() {
  local desc="$1" reason="${2:-}"
  SUB_SKIP=$((SUB_SKIP + 1))
  printf '  %s[skip]%s %s%s\n' "$C_SKIP" "$C_OFF" "$desc" "${reason:+ — $reason}"
}

# run_substep "<description>" <command...>
# Runs one command, prints the description and exact command, and records the
# outcome as a sub-step result. Returns the command's exit status.
run_substep() {
  local desc="$1"
  shift
  step_line "$desc"
  printf '%s     $ %s%s\n' "$C_DIM" "$(format_cmd "$@")" "$C_OFF"
  if [ "${TOUR_DRY_RUN:-0}" = "1" ]; then
    printf '  %s[dry-run]%s %s\n' "$C_SKIP" "$C_OFF" "$desc"
    SUB_PASS=$((SUB_PASS + 1))
    return 0
  fi
  local status=0
  "$@" || status=$?
  if [ "$status" -eq 0 ]; then
    printf '  %s[ok]%s %s\n' "$C_PASS" "$C_OFF" "$desc"
    SUB_PASS=$((SUB_PASS + 1))
    return 0
  fi
  SUB_FAIL=$((SUB_FAIL + 1))
  printf '  %s[failed]%s %s (exit %s)\n' "$C_FAIL" "$C_OFF" "$desc" "$status" >&2
  return "$status"
}

# scenario_end <number> <title>: prints the scenario verdict and sets
# SCENARIO_RESULT to PASS, FAIL or SKIP (any failed sub-step fails the
# scenario; skipped optional sub-steps make it a partial SKIP).
scenario_end() {
  local number="$1" title="$2"
  if [ "$SUB_FAIL" -gt 0 ]; then
    SCENARIO_RESULT="FAIL"
    printf '%s[FAIL]%s Scenario %s: %s (%s passed, %s failed, %s skipped)\n' \
      "$C_FAIL" "$C_OFF" "$number" "$title" "$SUB_PASS" "$SUB_FAIL" "$SUB_SKIP"
  elif [ "$SUB_SKIP" -gt 0 ]; then
    SCENARIO_RESULT="SKIP"
    printf '%s[SKIP]%s Scenario %s: %s (%s passed, %s skipped)\n' \
      "$C_SKIP" "$C_OFF" "$number" "$title" "$SUB_PASS" "$SUB_SKIP"
  else
    SCENARIO_RESULT="PASS"
    printf '%s[PASS]%s Scenario %s: %s (%s checks)\n' \
      "$C_PASS" "$C_OFF" "$number" "$title" "$SUB_PASS"
  fi
  return 0
}

# ---------------------------------------------------------------------------
# Cluster / layer probes (read-only)
# ---------------------------------------------------------------------------
cluster_reachable() {
  command -v kubectl >/dev/null 2>&1 || return 1
  kubectl get namespace dev >/dev/null 2>&1
}

kong_reachable() {
  command -v curl >/dev/null 2>&1 || return 1
  local code
  code="$(curl -s --max-time "$TOUR_CURL_TIMEOUT" -o /dev/null -w '%{http_code}' \
    "$KONG/api/catalog/books" 2>/dev/null || true)"
  [ "$code" = "200" ]
}

# tour_require_core: records failed sub-step(s) when the core cluster/Kong is
# not up; returns 1 so the scenario can end early.
tour_require_core() {
  if ! cluster_reachable; then
    fail_substep "core cluster reachable" "kubectl cannot reach cluster '${CLUSTER_NAME:-micro-demo}' (run: make up)"
    return 1
  fi
  if ! kong_reachable; then
    fail_substep "Kong edge reachable" "$KONG/api/catalog/books is not HTTP 200 (run: make deploy)"
    return 1
  fi
  return 0
}

# layer_present <layer>: checks for an optional layer. Env override
# TOUR_LAYER_<LAYER>=1 forces present, =0 forces absent.
layer_present() {
  local layer="$1" var val
  var="TOUR_LAYER_$(printf '%s' "$layer" | tr '[:lower:]-' '[:upper:]_')"
  val="${!var:-}"
  if [ "$val" = "1" ]; then return 0; fi
  if [ "$val" = "0" ]; then return 1; fi
  case "$layer" in
    observability)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl -n observability get deployment prometheus >/dev/null 2>&1 ;;
    gitops)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl -n argocd get deployment argocd-server >/dev/null 2>&1 ;;
    idp)
      command -v curl >/dev/null 2>&1 \
        && curl -fsS --max-time 2 "$BACKSTAGE_URL/api/health" >/dev/null 2>&1 ;;
    canary)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl get crd rollouts.argoproj.io >/dev/null 2>&1 \
        && kubectl -n dev get rollout catalog >/dev/null 2>&1 ;;
    kyverno)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl get crd clusterpolicies.kyverno.io >/dev/null 2>&1 ;;
    autoscaling)
      command -v kubectl >/dev/null 2>&1 \
        && kubectl -n dev get hpa catalog >/dev/null 2>&1 ;;
    *) return 1 ;;
  esac
}

# find_first_script <relative-path>...: prints the first existing script path
# under $ROOT, or nothing. Callers check the result.
find_first_script() {
  local candidate
  for candidate in "$@"; do
    if [ -f "$ROOT/$candidate" ]; then
      printf '%s' "$ROOT/$candidate"
      return 0
    fi
  done
  return 1
}

# script_override <env-var-name> <default-candidates...>: honours the env
# override (path or empty), otherwise returns the first existing candidate.
resolve_script() {
  local override_var="$1"
  shift
  local override="${!override_var:-}"
  if [ -n "$override" ]; then
    printf '%s' "$override"
    return 0
  fi
  find_first_script "$@"
}

# ---------------------------------------------------------------------------
# HTTP helpers
# ---------------------------------------------------------------------------
http_code() {
  local method="$1" url="$2" token="${3:-}" data="${4:-}"
  local args=(-s -o /dev/null -w '%{http_code}' --max-time "$TOUR_CURL_TIMEOUT" -X "$method")
  if [ -n "$token" ]; then args+=(-H "Authorization: Bearer $token"); fi
  if [ -n "$data" ]; then args+=(-H 'Content-Type: application/json' -d "$data"); fi
  curl "${args[@]}" "$url" 2>/dev/null || true
}

http_body() {
  local url="$1" token="${2:-}"
  if [ -n "$token" ]; then
    curl -fsS --max-time "$TOUR_CURL_TIMEOUT" -H "Authorization: Bearer $token" "$url" 2>/dev/null
  else
    curl -fsS --max-time "$TOUR_CURL_TIMEOUT" "$url" 2>/dev/null
  fi
}

mint_token() {
  local username="$1" password="$2" response token
  response="$(curl -fsS --max-time "$TOUR_CURL_TIMEOUT" \
    -X POST "$KONG/auth/realms/library/protocol/openid-connect/token" \
    -H 'Content-Type: application/x-www-form-urlencoded' \
    --data-urlencode grant_type=password \
    --data-urlencode client_id=library-spa \
    --data-urlencode "username=$username" \
    --data-urlencode "password=$password" 2>/dev/null)" || return 1
  token="$(printf '%s' "$response" | python3 -c \
    'import json,sys; print(json.load(sys.stdin).get("access_token",""))' 2>/dev/null)" || return 1
  [ -n "$token" ] || return 1
  printf '%s' "$token"
}

json_field() {
  local field="$1"
  python3 -c 'import json,sys
try:
    value = json.load(sys.stdin).get(sys.argv[1], "")
except Exception:
    value = ""
if isinstance(value, bool):
    print("true" if value else "false")
else:
    print(value)' "$field" 2>/dev/null || true
}
