#!/usr/bin/env bash
# Verifies the autoscaling baseline: metrics-server available, kubectl top
# reporting pods, HPAs targeting bff and catalog with CPU/memory targets, and
# resource requests/limits present on both deployments.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

NS="${AUTOSCALING_NAMESPACE:-dev}"

fail() {
  echo "FAIL: $*" >&2
  exit 1
}

command -v kubectl >/dev/null 2>&1 || fail "kubectl not found on PATH"

kubectl -n kube-system get deployment metrics-server >/dev/null 2>&1 \
  || fail "metrics-server deployment is missing in kube-system"
available="$(kubectl get apiservice v1beta1.metrics.k8s.io -o jsonpath='{.status.conditions[?(@.type=="Available")].status}' 2>/dev/null | tr -d '\r')"
[ "$available" = "True" ] || fail "metrics.k8s.io APIService is not Available (got '$available')"

top_output="$(kubectl -n "$NS" top pods --no-headers 2>/dev/null || true)"
printf '%s\n' "$top_output" | grep -q '^bff-' || fail "kubectl top pods does not report a bff pod"
printf '%s\n' "$top_output" | grep -q '^catalog-' || fail "kubectl top pods does not report a catalog pod"
echo "metrics: kubectl top pods is reporting bff and catalog"
printf '%s\n' "$top_output" | grep -E '^(bff|catalog)-' | sed 's/^/  /'

for svc in catalog bff; do
  kubectl -n "$NS" get hpa "$svc" >/dev/null 2>&1 || fail "HPA $svc is missing in namespace $NS"
  metrics="$(kubectl -n "$NS" get hpa "$svc" -o jsonpath='{range .spec.metrics[*]}{.resource.name}={.resource.target.averageUtilization} {end}' 2>/dev/null | tr -d '\r')"
  printf '%s' "$metrics" | grep -q 'cpu=' || fail "HPA $svc has no CPU utilization target (got '$metrics')"
  printf '%s' "$metrics" | grep -q 'memory=' || fail "HPA $svc has no memory utilization target (got '$metrics')"
  bounds="$(kubectl -n "$NS" get hpa "$svc" -o jsonpath='{.spec.minReplicas} {.spec.maxReplicas} {.status.currentReplicas}' 2>/dev/null | tr -d '\r')"
  read -r min max current <<< "$bounds"
  [ -n "${min:-}" ] && [ -n "${max:-}" ] || fail "HPA $svc min/max replicas not set (got '$bounds')"
  echo "hpa: $svc targets=[$metrics] min=$min max=$max current=${current:-unknown}"

  resources="$(kubectl -n "$NS" get deployment "$svc" -o jsonpath='{.spec.template.spec.containers[0].resources.requests.cpu} {.spec.template.spec.containers[0].resources.requests.memory} {.spec.template.spec.containers[0].resources.limits.cpu} {.spec.template.spec.containers[0].resources.limits.memory}' 2>/dev/null | tr -d '\r')"
  read -r req_cpu req_mem lim_cpu lim_mem <<< "$resources"
  for value in "$req_cpu" "$req_mem" "$lim_cpu" "$lim_mem"; do
    [ -n "${value:-}" ] || fail "deployment $svc is missing a CPU/memory request or limit (got '$resources')"
  done
  echo "resources: $svc requests cpu=$req_cpu memory=$req_mem limits cpu=$lim_cpu memory=$lim_mem"
done

echo "autoscaling verify: OK (metrics-server Available, HPAs and resources verified for bff and catalog)"
