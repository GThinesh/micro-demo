#!/usr/bin/env bash
# Installs metrics-server and the BFF/Catalog HPAs, and sets resource
# requests/limits sized for the JVM containers so HPA utilization percentages
# are meaningful (memory request covers steady-state heap; CPU request is the
# scaling signal). Safe to re-run.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

NS="${AUTOSCALING_NAMESPACE:-dev}"
METRICS_WAIT_SECONDS="${METRICS_WAIT_SECONDS:-180}"
METRICS_READY_ATTEMPTS="${METRICS_READY_ATTEMPTS:-30}"
METRICS_READY_INTERVAL="${METRICS_READY_INTERVAL:-2}"
MANIFESTS="$ROOT/platform/resilience/autoscaling"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"

CATALOG_PATCH='{"spec":{"template":{"spec":{"containers":[{"name":"catalog","resources":{"requests":{"cpu":"100m","memory":"768Mi"},"limits":{"cpu":"1000m","memory":"768Mi"}}}]}}}}'
BFF_PATCH='{"spec":{"template":{"spec":{"containers":[{"name":"bff","resources":{"requests":{"cpu":"100m","memory":"512Mi"},"limits":{"cpu":"1000m","memory":"768Mi"}}}]}}}}'

echo "autoscaling: applying metrics-server"
kubectl apply -f "$MANIFESTS/metrics-server.yaml" >/dev/null
kubectl -n kube-system rollout status deployment/metrics-server --timeout="${METRICS_WAIT_SECONDS}s" >/dev/null
kubectl wait --for=condition=Available apiservice/v1beta1.metrics.k8s.io --timeout=120s >/dev/null

echo "autoscaling: sizing catalog and bff resource requests/limits"
kubectl -n "$NS" patch deployment catalog --type=strategic -p "$CATALOG_PATCH" >/dev/null
kubectl -n "$NS" patch deployment bff --type=strategic -p "$BFF_PATCH" >/dev/null

echo "autoscaling: applying HPAs for catalog and bff"
kubectl apply -f "$MANIFESTS/hpa-catalog.yaml" >/dev/null
kubectl apply -f "$MANIFESTS/hpa-bff.yaml" >/dev/null

ready=0
for _attempt in $(seq 1 "$METRICS_READY_ATTEMPTS"); do
  if kubectl -n "$NS" top pods --no-headers >/dev/null 2>&1; then
    ready=1
    break
  fi
  sleep "$METRICS_READY_INTERVAL"
done
[ "$ready" = "1" ] || fail "metrics-server is not reporting pod metrics (kubectl top pods failed)"

echo "autoscaling: metrics-server, resource requests/limits and HPAs are ready in namespace $NS"
