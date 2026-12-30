#!/usr/bin/env bash
# Proves the Kyverno verifyImages admission policy behavior: a signed image is
# admitted (Pod becomes Ready) and an unsigned image is rejected at admission.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SIGNED_IMAGE="${SIGNED_IMAGE:-localhost:5001/micro-demo/signed-demo:latest}"
UNSIGNED_IMAGE="${UNSIGNED_IMAGE:-localhost:5001/micro-demo/unsigned-demo:latest}"
NS="${SUPPLY_CHAIN_NAMESPACE:-supply-chain}"
TIMEOUT="${KYVERNO_VERIFY_TIMEOUT:-120}"
SKIP_POLICY_CHECK=0

while [ $# -gt 0 ]; do
  case "$1" in
    --signed-image) shift; SIGNED_IMAGE="${1:?--signed-image needs a value}" ;;
    --unsigned-image) shift; UNSIGNED_IMAGE="${1:?--unsigned-image needs a value}" ;;
    --namespace) shift; NS="${1:?--namespace needs a value}" ;;
    --timeout) shift; TIMEOUT="${1:?--timeout needs a value}" ;;
    --skip-policy-check) SKIP_POLICY_CHECK=1 ;;
    -h|--help)
      echo "usage: kyverno-verify.sh [--signed-image IMAGE] [--unsigned-image IMAGE] [--namespace NS] [--timeout SECONDS]"
      exit 0
      ;;
    *) echo "kyverno-verify: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v kubectl >/dev/null 2>&1 || { echo "kyverno-verify: kubectl not found" >&2; exit 1; }
fail() { echo "FAIL: $*" >&2; exit 1; }

if [ "$SKIP_POLICY_CHECK" != 1 ]; then
  kubectl get clusterpolicy verify-micro-demo-images >/dev/null 2>&1 \
    || fail "ClusterPolicy verify-micro-demo-images not found; run scripts/kyverno-install.sh first"
fi
if ! kubectl get namespace "$NS" >/dev/null 2>&1; then
  kubectl create namespace "$NS" >/dev/null
fi

SIGNED_POD="signed-check-$$"
UNSIGNED_POD="unsigned-check-$$"
cleanup() {
  kubectl -n "$NS" delete pod "$SIGNED_POD" "$UNSIGNED_POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true
}
trap cleanup EXIT

kubectl -n "$NS" delete pod "$SIGNED_POD" --ignore-not-found >/dev/null 2>&1 || true
signed_out=""
if ! signed_out="$(kubectl -n "$NS" run "$SIGNED_POD" --image="$SIGNED_IMAGE" --restart=Never \
    --labels=app=supply-chain-check --command -- sleep 300 2>&1)"; then
  fail "signed image was rejected at admission: ${signed_out}"
fi
kubectl -n "$NS" wait --for=condition=Ready pod/"$SIGNED_POD" --timeout="${TIMEOUT}s" >/dev/null \
  || fail "admitted signed pod did not become Ready within ${TIMEOUT}s"
resolved="$(kubectl -n "$NS" get pod "$SIGNED_POD" -o jsonpath='{.spec.containers[0].image}')"
echo "PASS: signed image admitted: ${SIGNED_IMAGE} -> ${resolved}"

kubectl -n "$NS" delete pod "$UNSIGNED_POD" --ignore-not-found >/dev/null 2>&1 || true
set +e
unsigned_out="$(kubectl -n "$NS" run "$UNSIGNED_POD" --image="$UNSIGNED_IMAGE" --restart=Never \
  --labels=app=supply-chain-check --command -- sleep 300 2>&1)"
unsigned_rc=$?
set -e
if [ "$unsigned_rc" -eq 0 ]; then
  kubectl -n "$NS" delete pod "$UNSIGNED_POD" --ignore-not-found >/dev/null 2>&1 || true
  fail "unsigned image ${UNSIGNED_IMAGE} was admitted but must be rejected"
fi
if ! grep -qiE 'verify|signature|denied|kyverno' <<< "$unsigned_out"; then
  fail "unsigned image rejection did not look like a Kyverno signature denial: ${unsigned_out}"
fi
if kubectl -n "$NS" get pod "$UNSIGNED_POD" >/dev/null 2>&1; then
  kubectl -n "$NS" delete pod "$UNSIGNED_POD" --ignore-not-found >/dev/null 2>&1 || true
  fail "unsigned pod exists despite admission rejection"
fi
echo "PASS: unsigned image rejected at admission: $(head -n 1 <<< "$unsigned_out")"
