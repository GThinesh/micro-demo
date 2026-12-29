#!/usr/bin/env bash
# Builds images from host-built artifacts, pushes to the local registry, and rolls
# the catalog slice (Postgres, catalog, frontend, Kong routes) into the dev namespace.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"
export PATH="$HOME/.local/bin:$PATH"

if ! command -v kubectl >/dev/null 2>&1; then
  echo "deploy: kubectl not found; run make up first" >&2
  exit 1
fi
if [ ! -f services/catalog/target/catalog.jar ]; then
  echo "deploy: services/catalog/target/catalog.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f frontend/dist/index.html ]; then
  echo "deploy: frontend/dist/index.html missing; run make build first" >&2
  exit 1
fi

TAG="${TAG:-$(git rev-parse --short HEAD 2>/dev/null || echo dev)-$(date -u +%Y%m%d%H%M%S)}"
IMAGE_BASE="localhost:${REGISTRY_HOST_PORT}/micro-demo"

ensure_secret() {
  local name="$1"
  shift
  if ! kubectl -n dev get secret "$name" >/dev/null 2>&1; then
    kubectl -n dev create secret generic "$name" "$@" >/dev/null
    echo "deploy: created generated dev secret '$name'"
  fi
}

random_password() {
  openssl rand -hex 16
}

ensure_secret postgres-admin --from-literal=POSTGRES_PASSWORD="$(random_password)"
ensure_secret catalog-db \
  --from-literal=DB_USERNAME=catalog \
  --from-literal=DB_PASSWORD="$(random_password)"

echo "deploy: building and pushing images (tag ${TAG})"
podman build -q -t "${IMAGE_BASE}/catalog:${TAG}" -f services/catalog/Dockerfile services/catalog
podman push -q --tls-verify=false "${IMAGE_BASE}/catalog:${TAG}"
podman build -q -t "${IMAGE_BASE}/frontend:${TAG}" -f frontend/Dockerfile frontend
podman push -q --tls-verify=false "${IMAGE_BASE}/frontend:${TAG}"

kubectl apply -f platform/postgres.yaml
kubectl -n dev rollout status statefulset/postgres --timeout=180s

kubectl apply -f services/catalog/k8s/catalog.yaml
kubectl -n dev set image deployment/catalog catalog="${IMAGE_BASE}/catalog:${TAG}" >/dev/null
kubectl apply -f frontend/k8s/frontend.yaml
kubectl -n dev set image deployment/frontend frontend="${IMAGE_BASE}/frontend:${TAG}" >/dev/null

kubectl apply -f platform/kong.yaml
kubectl -n kong rollout restart deployment/kong >/dev/null

kubectl -n dev rollout status deployment/catalog --timeout=240s
kubectl -n dev rollout status deployment/frontend --timeout=120s
kubectl -n kong rollout status deployment/kong --timeout=120s
echo "deploy: catalog slice is live behind Kong on http://localhost:${KONG_HOST_PORT}"
