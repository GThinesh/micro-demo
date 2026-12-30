#!/usr/bin/env bash
# Verifies ticket 02 platform behavior on the Windows host with local Podman.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

for ns in dev staging prod; do
  kubectl get namespace "$ns" >/dev/null 2>&1 || fail "namespace $ns missing"
done

kubectl -n dev get deployment probe >/dev/null 2>&1 || fail "probe deployment missing"
kubectl -n kong get deployment kong >/dev/null 2>&1 || fail "kong deployment missing"
kubectl -n istio-system get deployment istiod >/dev/null 2>&1 || fail "istiod deployment missing"
kubectl -n istio-system get daemonset ztunnel >/dev/null 2>&1 || fail "ztunnel daemonset missing"
kubectl -n istio-system get daemonset istio-cni-node >/dev/null 2>&1 || fail "istio-cni daemonset missing"
kubectl -n dev get gateway waypoint >/dev/null 2>&1 || fail "dev waypoint gateway missing"
kubectl -n dev rollout status deployment/waypoint --timeout=120s >/dev/null 2>&1 \
  || fail "dev waypoint is not ready"
kubectl -n dev get statefulset meilisearch >/dev/null 2>&1 || fail "meilisearch statefulset missing"
kubectl -n dev rollout status statefulset/meilisearch --timeout=120s >/dev/null 2>&1 \
  || fail "meilisearch is not ready"
kubectl -n dev get deployment redis >/dev/null 2>&1 || fail "redis deployment missing"
kubectl -n dev rollout status deployment/redis --timeout=120s >/dev/null 2>&1 \
  || fail "redis is not ready"
kubectl -n dev get deployment vault >/dev/null 2>&1 || fail "vault deployment missing"
kubectl -n dev rollout status deployment/vault --timeout=120s >/dev/null 2>&1 \
  || fail "vault is not ready"
kubectl -n dev get statefulset minio >/dev/null 2>&1 || fail "minio statefulset missing"
kubectl -n dev rollout status statefulset/minio --timeout=120s >/dev/null 2>&1 \
  || fail "minio is not ready"
kubectl -n dev get deployment circulation >/dev/null 2>&1 || fail "circulation deployment missing"
kubectl -n dev rollout status deployment/circulation --timeout=120s >/dev/null 2>&1 \
  || fail "circulation is not ready"
kubectl -n dev get deployment fines >/dev/null 2>&1 || fail "fines deployment missing"
kubectl -n dev rollout status deployment/fines --timeout=120s >/dev/null 2>&1 \
  || fail "fines is not ready"
kubectl -n dev get deployment notifications >/dev/null 2>&1 || fail "notifications deployment missing"
kubectl -n dev rollout status deployment/notifications --timeout=120s >/dev/null 2>&1 \
  || fail "notifications is not ready"
kubectl -n mailpit get deployment mailpit >/dev/null 2>&1 || fail "mailpit deployment missing"
kubectl -n mailpit rollout status deployment/mailpit --timeout=120s >/dev/null 2>&1 \
  || fail "mailpit is not ready"

code="$(curl -s -o /dev/null -w '%{http_code}' "http://localhost:${KONG_HOST_PORT}/probe")"
[ "$code" = "200" ] || fail "probe route through Kong returned HTTP $code (expected 200)"

podman tag registry:3 "localhost:${REGISTRY_HOST_PORT}/demo/registry-test:1"
podman push --quiet --tls-verify=false "localhost:${REGISTRY_HOST_PORT}/demo/registry-test:1" \
  || fail "push to local registry failed"
catalog="$(curl -fsS "http://localhost:${REGISTRY_HOST_PORT}/v2/_catalog")"
grep -q 'demo/registry-test' <<< "$catalog" \
  || fail "pushed image not listed in local registry catalog"

kubectl -n dev delete pod registry-pull-test --ignore-not-found >/dev/null 2>&1 || true
kubectl -n dev run registry-pull-test \
  --image="localhost:${REGISTRY_HOST_PORT}/demo/registry-test:1" \
  --restart=Never \
  --labels=app=registry-pull-test >/dev/null
if ! kubectl -n dev wait --for=condition=Ready pod/registry-pull-test --timeout=120s >/dev/null 2>&1; then
  kubectl -n dev describe pod registry-pull-test >&2 || true
  fail "pod could not pull image localhost:${REGISTRY_HOST_PORT}/demo/registry-test:1 inside the cluster"
fi
kubectl -n dev delete pod registry-pull-test --ignore-not-found >/dev/null 2>&1 || true

echo "smoke: namespaces, Kong probe route, registry push and in-cluster pull all OK"
