#!/usr/bin/env bash
# Installs Argo Rollouts and puts dev Catalog under progressive delivery:
# builds v1/v2 derived catalog images (tagging /actuator/info with the version),
# replaces the dev catalog Deployment with the Rollout, and applies the Istio
# VirtualService/DestinationRule and health AnalysisTemplate.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

ROLLOUTS_VERSION="${ARGO_ROLLOUTS_VERSION:-v1.11.0}"
ROLLOUTS_INSTALL_URL="${ARGO_ROLLOUTS_INSTALL_URL:-https://github.com/argoproj/argo-rollouts/releases/download/${ROLLOUTS_VERSION}/install.yaml}"
IMAGE_V1="${CATALOG_V1_IMAGE:-localhost:5001/micro-demo/catalog:v1}"
IMAGE_V2="${CATALOG_V2_IMAGE:-localhost:5001/micro-demo/catalog:v2}"
BUILD_IMAGES=1

while [ $# -gt 0 ]; do
  case "$1" in
    --no-build) BUILD_IMAGES=0 ;;
    -h|--help)
      echo "usage: canary-up.sh [--no-build]"
      echo "env: CATALOG_BASE_IMAGE (source image), CATALOG_V1_IMAGE, CATALOG_V2_IMAGE, ARGO_ROLLOUTS_VERSION"
      exit 0
      ;;
    *) echo "canary-up: unknown argument '$1'" >&2; exit 2 ;;
  esac
  shift
done

command -v kubectl >/dev/null 2>&1 || { echo "canary-up: kubectl not found; run make up first" >&2; exit 1; }

rollout_field() {
  kubectl -n dev get rollout catalog -o jsonpath="$1" 2>/dev/null || true
}

rollout_image() {
  rollout_field '{.spec.template.spec.containers[0].image}'
}

wait_rollout_healthy() {
  local timeout="${1:-300}"
  local deadline=$((SECONDS + timeout))
  local phase="" ready="" replicas=""
  while [ "$SECONDS" -lt "$deadline" ]; do
    phase="$(rollout_field '{.status.phase}')"
    ready="$(rollout_field '{.status.readyReplicas}')"
    replicas="$(kubectl -n dev get rollout catalog -o jsonpath='{.spec.replicas}' 2>/dev/null || true)"
    if [ "$phase" = "Healthy" ] && [ "${ready:-0}" -ge "${replicas:-1}" ]; then
      echo "canary-up: rollout/catalog is Healthy (${ready}/${replicas} replicas)"
      return 0
    fi
    sleep 3
  done
  echo "canary-up: timed out waiting for rollout/catalog (phase=${phase:-?} ready=${ready:-?}/${replicas:-?})" >&2
  return 1
}

# 1. Install Argo Rollouts when missing.
if kubectl get crd rollouts.argoproj.io >/dev/null 2>&1 \
  && kubectl -n argo-rollouts get deployment argo-rollouts >/dev/null 2>&1; then
  echo "canary-up: Argo Rollouts already installed"
else
  echo "canary-up: installing Argo Rollouts ${ROLLOUTS_VERSION}"
  kubectl create namespace argo-rollouts >/dev/null 2>&1 || true
  kubectl apply --server-side --force-conflicts -n argo-rollouts -f "$ROLLOUTS_INSTALL_URL"
  kubectl wait --for=condition=Established crd/rollouts.argoproj.io --timeout=120s >/dev/null
  kubectl -n argo-rollouts rollout status deployment/argo-rollouts --timeout=300s
fi

# 2. Build version-marked v1/v2 catalog images from the running catalog image.
if [ "$BUILD_IMAGES" = 1 ]; then
  base_image="${CATALOG_BASE_IMAGE:-}"
  if [ -z "$base_image" ] && kubectl -n dev get deployment catalog >/dev/null 2>&1; then
    base_image="$(kubectl -n dev get deployment catalog -o jsonpath='{.spec.template.spec.containers[0].image}')"
  fi
  if [ -z "$base_image" ] && kubectl -n dev get rollout catalog >/dev/null 2>&1; then
    base_image="$(rollout_image)"
  fi
  if [ -z "$base_image" ]; then
    base_image="localhost:5001/micro-demo/catalog:dev"
  fi
  echo "canary-up: building version-marked images from ${base_image}"
  command -v podman >/dev/null 2>&1 || { echo "canary-up: podman not found (or pass --no-build)" >&2; exit 1; }
  tmp="$(mktemp -d)"
  trap 'rm -rf "$tmp"' EXIT
  for version in v1 v2; do
    cat > "$tmp/Dockerfile.${version}" <<DOCKERFILE
FROM ${base_image}
ENV MANAGEMENT_INFO_ENV_ENABLED=true
ENV INFO_APP_VERSION=${version}
DOCKERFILE
  done
  podman build -q -t "$IMAGE_V1" -f "$tmp/Dockerfile.v1" "$tmp" >/dev/null
  podman push -q --tls-verify=false "$IMAGE_V1" >/dev/null
  podman build -q -t "$IMAGE_V2" -f "$tmp/Dockerfile.v2" "$tmp" >/dev/null
  podman push -q --tls-verify=false "$IMAGE_V2" >/dev/null
  rm -rf "$tmp"
  trap - EXIT
fi

# 3. Convert dev catalog Deployment -> Rollout (or reset an existing Rollout to
#    a clean, Healthy v1 state so the scenario starts from 100% stable).
existing_image="$(rollout_image)"
if kubectl -n dev get rollout catalog >/dev/null 2>&1; then
  phase="$(rollout_field '{.status.phase}')"
  abort="$(rollout_field '{.status.abort}')"
  current_hash="$(rollout_field '{.status.currentPodHash}')"
  stable_hash="$(rollout_field '{.status.stableRS}')"
  if [ "$existing_image" = "$IMAGE_V1" ] && [ "$phase" = "Healthy" ] && [ "$abort" != "true" ] \
    && [ -n "$current_hash" ] && [ "$current_hash" = "$stable_hash" ]; then
    echo "canary-up: rollout/catalog already Healthy on ${IMAGE_V1}"
    kubectl apply -f platform/delivery/canary/analysis-template.yaml \
      -f platform/delivery/canary/destination-rule.yaml \
      -f platform/delivery/canary/virtual-service.yaml >/dev/null
    kubectl apply -f platform/delivery/canary/rollout.yaml >/dev/null
    exit 0
  fi
  echo "canary-up: resetting rollout/catalog (was phase=${phase:-?} image=${existing_image:-?}) to clean v1"
  kubectl -n dev delete rollout catalog --ignore-not-found --wait=true >/dev/null
fi

if kubectl -n dev get deployment catalog >/dev/null 2>&1; then
  echo "canary-up: replacing dev Deployment/catalog with Rollout/catalog (Service stays in place)"
  kubectl -n dev delete deployment catalog --ignore-not-found --wait=true >/dev/null
fi

kubectl apply -k platform/delivery/canary >/dev/null
wait_rollout_healthy 300
echo "canary-up: Catalog is now an Argo Rollout (stable ${IMAGE_V1}, canary ${IMAGE_V2})"
