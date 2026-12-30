#!/usr/bin/env bash
# Guided canary scenario for ticket 23:
#   success phase: v1 -> v2 through weights 10% -> 50% -> 100%, sampling the
#   version reported by /api/catalog/actuator/info for every request.
#   failure phase: an unhealthy canary image is rolled out; background analysis
#   (or progressDeadlineAbort) aborts it and traffic reverts to v1 automatically.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

SAMPLES="${CANARY_SAMPLES:-100}"
TIMEOUT="${CANARY_TIMEOUT:-300}"
IMAGE_V1="${CATALOG_V1_IMAGE:-localhost:5001/micro-demo/catalog:v1}"
IMAGE_V2="${CATALOG_V2_IMAGE:-localhost:5001/micro-demo/catalog:v2}"
BROKEN_IMAGE="${CANARY_BROKEN_IMAGE:-nginx:1.30.9-alpine}"
DO_SUCCESS=1
DO_FAILURE=1
CLIENT_POD="canary-probe-$$"
PYTHON="${PYTHON:-$(command -v python3 || command -v python || true)}"

while [ $# -gt 0 ]; do
  case "$1" in
    --samples) shift; SAMPLES="${1:?--samples needs a value}" ;;
    --timeout) shift; TIMEOUT="${1:?--timeout needs a value}" ;;
    --success-only) DO_FAILURE=0 ;;
    --failure-only) DO_SUCCESS=0 ;;
    -h|--help)
      echo "usage: canary-scenario.sh [--samples N] [--timeout SECONDS] [--success-only] [--failure-only]"
      exit 0
      ;;
    *) echo "canary-scenario: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

[ -n "$PYTHON" ] || { echo "canary-scenario: python3/python is required to read VirtualService weights" >&2; exit 1; }
command -v kubectl >/dev/null 2>&1 || { echo "canary-scenario: kubectl not found; run make up first" >&2; exit 1; }

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

cleanup() {
  kubectl -n dev delete pod "$CLIENT_POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true
}
trap cleanup EXIT

rollout_field() {
  kubectl -n dev get rollout catalog -o jsonpath="$1" 2>/dev/null || true
}

canary_weight() {
  kubectl -n dev get virtualservice catalog-canary -o json 2>/dev/null | "$PYTHON" -c '
import json, sys
try:
    vs = json.load(sys.stdin)
except Exception:
    print(-1)
    raise SystemExit(0)
for route in vs.get("spec", {}).get("http", []):
    if route.get("name") == "primary":
        for dest in route.get("route", []):
            if dest.get("destination", {}).get("subset") == "canary":
                print(int(dest.get("weight", 0)))
                raise SystemExit(0)
print(-1)
'
}

set_catalog_image() {
  local image="$1"
  kubectl -n dev patch rollout catalog --type=json \
    -p "[{\"op\":\"replace\",\"path\":\"/spec/template/spec/containers/0/image\",\"value\":\"${image}\"}]" >/dev/null
  echo "canary-scenario: rollout template image -> ${image}"
}

promote() {
  kubectl -n dev patch rollout catalog --subresource=status --type=merge \
    -p '{"status":{"pauseConditions":null,"controllerPause":false}}' >/dev/null
  echo "canary-scenario: promoted next canary step"
}

wait_weight_and_ready() {
  local target="$1"
  local deadline=$((SECONDS + TIMEOUT))
  local weight="" ready="" replicas="" phase=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    weight="$(canary_weight)"
    ready="$(rollout_field '{.status.readyReplicas}')"
    replicas="$(kubectl -n dev get rollout catalog -o jsonpath='{.spec.replicas}' 2>/dev/null || true)"
    phase="$(rollout_field '{.status.phase}')"
    if [ "$weight" = "$target" ] && [ "${ready:-0}" -ge "${replicas:-1}" ] && [ "${replicas:-0}" -gt 0 ]; then
      return 0
    fi
    sleep 2
  done
  fail "timed out waiting for VirtualService canary weight ${target}% (weight=${weight:-?} phase=${phase:-?} ready=${ready:-?}/${replicas:-?})"
}

wait_healthy_stable() {
  local want_image="$1"
  local deadline=$((SECONDS + TIMEOUT))
  local phase="" current_hash="" stable_hash="" image="" ready="" replicas=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    phase="$(rollout_field '{.status.phase}')"
    current_hash="$(rollout_field '{.status.currentPodHash}')"
    stable_hash="$(rollout_field '{.status.stableRS}')"
    image="$(rollout_field '{.spec.template.spec.containers[0].image}')"
    ready="$(rollout_field '{.status.readyReplicas}')"
    replicas="$(kubectl -n dev get rollout catalog -o jsonpath='{.spec.replicas}' 2>/dev/null || true)"
    if [ "$phase" = "Healthy" ] && [ "$image" = "$want_image" ] \
      && [ -n "$current_hash" ] && [ "$current_hash" = "$stable_hash" ] \
      && [ "${ready:-0}" -ge "${replicas:-1}" ]; then
      return 0
    fi
    sleep 2
  done
  fail "timed out waiting for Healthy rollout on ${want_image} (phase=${phase:-?} image=${image:-?})"
}

wait_aborted_with_stable_traffic() {
  local deadline=$((SECONDS + TIMEOUT))
  local abort="" weight="" phase=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    abort="$(rollout_field '{.status.abort}')"
    weight="$(canary_weight)"
    phase="$(rollout_field '{.status.phase}')"
    if [ "$abort" = "true" ] && [ "$weight" = "0" ]; then
      return 0
    fi
    sleep 3
  done
  fail "failing canary did not abort and revert traffic to v1 (abort=${abort:-?} canaryWeight=${weight:-?} phase=${phase:-?})"
}

start_client() {
  kubectl -n dev delete pod "$CLIENT_POD" --ignore-not-found --wait=true >/dev/null 2>&1 || true
  kubectl -n dev run "$CLIENT_POD" --image=nginx:1.30.9-alpine --image-pull-policy=IfNotPresent \
    --restart=Never --labels=app=canary-probe --command -- sleep 3600 >/dev/null
  kubectl -n dev wait --for=condition=Ready pod/"$CLIENT_POD" --timeout=120s >/dev/null \
    || fail "canary client pod did not become ready"
}

sample_versions() {
  local count="$1"
  kubectl -n dev exec "$CLIENT_POD" -- sh -c '
    n='"$count"'
    a=0
    b=0
    i=0
    while [ "$i" -lt "$n" ]; do
      r=$(wget -qO- "http://catalog.dev.svc.cluster.local:8080/api/catalog/actuator/info?canary-sample=1" 2>/dev/null || true)
      case "$r" in
        *v2*) b=$((b + 1)) ;;
        *v1*) a=$((a + 1)) ;;
      esac
      i=$((i + 1))
    done
    echo "$a $b"
  '
}

check_mix() {
  local label="$1" v1="$2" v2="$3"
  local total=$((v1 + v2))
  [ "$total" -ge $((SAMPLES / 2)) ] || fail "${label}: too few version-tagged responses (v1=${v1} v2=${v2} requests=${SAMPLES})"
  local pct=$((v2 * 100 / total))
  case "$label" in
    10)
      if [ "$v1" -eq 0 ] || [ "$v2" -eq 0 ] || [ "$pct" -lt 2 ] || [ "$pct" -gt 30 ]; then
        fail "expected ~10% v2 at step 10 (got v1=${v1} v2=${v2} => ${pct}%)"
      fi
      ;;
    50)
      if [ "$v1" -eq 0 ] || [ "$v2" -eq 0 ] || [ "$pct" -lt 25 ] || [ "$pct" -gt 75 ]; then
        fail "expected ~50% v2 at step 50 (got v1=${v1} v2=${v2} => ${pct}%)"
      fi
      ;;
    v1-only)
      if [ "$v2" -ne 0 ] || [ "$v1" -eq 0 ]; then
        fail "expected only v1 responses (got v1=${v1} v2=${v2})"
      fi
      ;;
    100)
      if [ "$v1" -ne 0 ] || [ "$v2" -eq 0 ]; then
        fail "expected 100% v2 after promotion (got v1=${v1} v2=${v2} => ${pct}%)"
      fi
      ;;
  esac
  echo "PASS: step ${label}: v1=${v1} v2=${v2} (${pct}% v2)"
}

run_success_phase() {
  echo "canary-scenario: ===== success phase: v1 -> v2 at 10% -> 50% -> 100% ====="
  bash scripts/canary-up.sh >/dev/null
  wait_healthy_stable "$IMAGE_V1"
  start_client

  echo "canary-scenario: starting canary update to v2"
  set_catalog_image "$IMAGE_V2"

  wait_weight_and_ready 10
  local out v1 v2
  out="$(sample_versions "$SAMPLES")"; read -r v1 v2 <<< "$out"
  check_mix 10 "$v1" "$v2"

  promote
  wait_weight_and_ready 50
  out="$(sample_versions "$SAMPLES")"; read -r v1 v2 <<< "$out"
  check_mix 50 "$v1" "$v2"

  promote
  wait_healthy_stable "$IMAGE_V2"
  out="$(sample_versions "$SAMPLES")"; read -r v1 v2 <<< "$out"
  check_mix 100 "$v1" "$v2"
  echo "PASS: Catalog v2 canary completed 10% -> 50% -> 100%"
}

run_failure_phase() {
  echo "canary-scenario: ===== failure phase: unhealthy canary must auto-abort to v1 ====="
  bash scripts/canary-up.sh >/dev/null
  wait_healthy_stable "$IMAGE_V1"
  start_client

  echo "canary-scenario: starting canary update with unhealthy image ${BROKEN_IMAGE}"
  set_catalog_image "$BROKEN_IMAGE"

  wait_aborted_with_stable_traffic
  local out v1 v2
  out="$(sample_versions "$SAMPLES")"; read -r v1 v2 <<< "$out"
  check_mix v1-only "$v1" "$v2"
  echo "PASS: failing canary was aborted automatically and traffic reverted to v1"
}

if [ "$DO_SUCCESS" = 1 ]; then
  run_success_phase
fi
if [ "$DO_FAILURE" = 1 ]; then
  run_failure_phase
fi

echo "canary-scenario: done"
