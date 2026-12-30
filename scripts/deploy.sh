#!/usr/bin/env bash
# Builds images from host-built artifacts, pushes to the local registry, and rolls
# the full service slice (Postgres, Keycloak, Redpanda, Meilisearch, Redis, MinIO,
# Vault, Mailpit, catalog, search, members, circulation, fines, notifications,
# frontend and Kong routes) into dev on the local Podman-backed kind cluster.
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
if [ ! -f services/search/target/search.jar ]; then
  echo "deploy: services/search/target/search.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f services/members/target/members.jar ]; then
  echo "deploy: services/members/target/members.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f services/circulation/target/circulation.jar ]; then
  echo "deploy: services/circulation/target/circulation.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f services/fines/target/fines.jar ]; then
  echo "deploy: services/fines/target/fines.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f services/notifications/target/notifications.jar ]; then
  echo "deploy: services/notifications/target/notifications.jar missing; run make build first" >&2
  exit 1
fi
if [ ! -f services/bff/target/bff.jar ]; then
  echo "deploy: services/bff/target/bff.jar missing; run make build first" >&2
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

ensure_keycloak_database() {
  local password
  password="$(kubectl -n dev get secret keycloak-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'keycloak') THEN CREATE ROLE keycloak LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE keycloak WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'keycloak'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE keycloak OWNER keycloak;" >/dev/null
  fi
}

ensure_search_database() {
  local password
  password="$(kubectl -n dev get secret search-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'search') THEN CREATE ROLE search LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE search WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'search'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE search OWNER search;" >/dev/null
  fi
}

ensure_members_database() {
  local password
  password="$(kubectl -n dev get secret members-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'members') THEN CREATE ROLE members LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE members WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'members'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE members OWNER members;" >/dev/null
  fi
}

ensure_circulation_database() {
  local password
  password="$(kubectl -n dev get secret circulation-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'circulation') THEN CREATE ROLE circulation LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE circulation WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'circulation'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE circulation OWNER circulation;" >/dev/null
  fi
}

ensure_fines_database() {
  local password
  password="$(kubectl -n dev get secret fines-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'fines') THEN CREATE ROLE fines LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE fines WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'fines'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE fines OWNER fines;" >/dev/null
  fi
}

ensure_notifications_database() {
  local password
  password="$(kubectl -n dev get secret notifications-db -o jsonpath='{.data.DB_PASSWORD}' | base64 -d)"
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "DO \$\$ BEGIN IF NOT EXISTS (SELECT FROM pg_roles WHERE rolname = 'notifications') THEN CREATE ROLE notifications LOGIN; END IF; END \$\$;" >/dev/null
  kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
    -c "ALTER ROLE notifications WITH LOGIN PASSWORD '${password}';" >/dev/null
  if ! kubectl -n dev exec statefulset/postgres -- psql -U postgres -tAc \
      "SELECT 1 FROM pg_database WHERE datname = 'notifications'" | grep -q 1; then
    kubectl -n dev exec statefulset/postgres -- psql -U postgres -v ON_ERROR_STOP=1 \
      -c "CREATE DATABASE notifications OWNER notifications;" >/dev/null
  fi
}

ensure_secret postgres-admin --from-literal=POSTGRES_PASSWORD="$(random_password)"
ensure_secret catalog-db \
  --from-literal=DB_USERNAME=catalog \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret keycloak-db \
  --from-literal=DB_USERNAME=keycloak \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret search-db \
  --from-literal=DB_USERNAME=search \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret members-db \
  --from-literal=DB_USERNAME=members \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret circulation-db \
  --from-literal=DB_USERNAME=circulation \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret fines-db \
  --from-literal=DB_USERNAME=fines \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret notifications-db \
  --from-literal=DB_USERNAME=notifications \
  --from-literal=DB_PASSWORD="$(random_password)"
ensure_secret vault-dev-root-token \
  --from-literal=VAULT_DEV_ROOT_TOKEN_ID="$(random_password)"
ensure_secret meilisearch-master-key \
  --from-literal=MEILI_MASTER_KEY="$(random_password)"
ensure_secret partner-api \
  --from-literal=API_KEY="$(random_password)"
ensure_secret minio-credentials \
  --from-literal=MINIO_ROOT_USER=minio \
  --from-literal=MINIO_ROOT_PASSWORD="$(random_password)"

echo "deploy: building and pushing images (tag ${TAG})"
podman build -q -t "${IMAGE_BASE}/catalog:${TAG}" -f services/catalog/Dockerfile services/catalog
podman push -q --tls-verify=false "${IMAGE_BASE}/catalog:${TAG}"
podman build -q -t "${IMAGE_BASE}/search:${TAG}" -f services/search/Dockerfile services/search
podman push -q --tls-verify=false "${IMAGE_BASE}/search:${TAG}"
podman build -q -t "${IMAGE_BASE}/members:${TAG}" -f services/members/Dockerfile services/members
podman push -q --tls-verify=false "${IMAGE_BASE}/members:${TAG}"
podman build -q -t "${IMAGE_BASE}/circulation:${TAG}" -f services/circulation/Dockerfile services/circulation
podman push -q --tls-verify=false "${IMAGE_BASE}/circulation:${TAG}"
podman build -q -t "${IMAGE_BASE}/fines:${TAG}" -f services/fines/Dockerfile services/fines
podman push -q --tls-verify=false "${IMAGE_BASE}/fines:${TAG}"
podman build -q -t "${IMAGE_BASE}/notifications:${TAG}" -f services/notifications/Dockerfile services/notifications
podman push -q --tls-verify=false "${IMAGE_BASE}/notifications:${TAG}"
podman build -q -t "${IMAGE_BASE}/bff:${TAG}" -f services/bff/Dockerfile services/bff
podman push -q --tls-verify=false "${IMAGE_BASE}/bff:${TAG}"
podman build -q -t "${IMAGE_BASE}/frontend:${TAG}" -f frontend/Dockerfile frontend
podman push -q --tls-verify=false "${IMAGE_BASE}/frontend:${TAG}"

kubectl apply -f platform/postgres.yaml
kubectl -n dev rollout status statefulset/postgres --timeout=180s
ensure_keycloak_database
ensure_search_database
ensure_members_database
ensure_circulation_database
ensure_fines_database
ensure_notifications_database

echo "deploy: applying Keycloak realm and deployment"
kubectl -n dev create configmap keycloak-realm \
  --from-file=library-realm.json=platform/keycloak/realm.json \
  --dry-run=client -o yaml | kubectl apply -f - >/dev/null
kubectl apply -f platform/keycloak.yaml
kubectl -n dev rollout status deployment/keycloak --timeout=360s

KONG_TMP="$(mktemp)"
KEYCLOAK_KEY_TMP="$(mktemp)"
trap 'rm -f "$KONG_TMP" "$KEYCLOAK_KEY_TMP"' EXIT

echo "deploy: rendering Kong declarative config from Keycloak realm JWKS and partner API key"
jwks_ready=0
for _ in $(seq 1 30); do
  if MSYS_NO_PATHCONV=1 kubectl get --raw \
    "/api/v1/namespaces/dev/services/http:keycloak:8080/proxy/auth/realms/library/protocol/openid-connect/certs" \
    2>/dev/null | python3 scripts/jwks-public-key.py > "$KEYCLOAK_KEY_TMP" 2>/dev/null; then
    jwks_ready=1
    break
  fi
  sleep 2
done
if [ "$jwks_ready" != 1 ]; then
  echo "deploy: could not fetch Keycloak JWKS; Keycloak is not ready" >&2
  exit 1
fi
PARTNER_API_KEY="$(kubectl -n dev get secret partner-api -o jsonpath='{.data.API_KEY}' | base64 -d)"
python3 scripts/render-kong-config.py platform/kong.yaml "$KEYCLOAK_KEY_TMP" "$PARTNER_API_KEY" > "$KONG_TMP"

echo "deploy: applying Redpanda event backbone and schema registry"
kubectl apply -f platform/redpanda.yaml
kubectl -n redpanda rollout status statefulset/redpanda --timeout=240s

echo "deploy: applying Meilisearch search read model"
kubectl apply -f platform/meilisearch.yaml
kubectl -n dev rollout status statefulset/meilisearch --timeout=240s

echo "deploy: applying Redis cache"
kubectl apply -f platform/redis.yaml
kubectl -n dev rollout status deployment/redis --timeout=120s

echo "deploy: applying MinIO object storage"
kubectl apply -f platform/minio.yaml
kubectl -n dev rollout status statefulset/minio --timeout=240s

echo "deploy: applying Vault dev server and seeding Transit key/policy/token"
kubectl apply -f platform/vault.yaml
kubectl -n dev rollout status deployment/vault --timeout=180s
bash scripts/seed-vault.sh

echo "deploy: applying Mailpit SMTP sink"
kubectl apply -f platform/mailpit.yaml
kubectl -n mailpit rollout status deployment/mailpit --timeout=180s

kubectl apply -f services/catalog/k8s/catalog.yaml
kubectl -n dev set image deployment/catalog catalog="${IMAGE_BASE}/catalog:${TAG}" >/dev/null
kubectl apply -f services/search/k8s/search.yaml
kubectl -n dev set image deployment/search search="${IMAGE_BASE}/search:${TAG}" >/dev/null
kubectl apply -f services/members/k8s/members.yaml
kubectl -n dev set image deployment/members members="${IMAGE_BASE}/members:${TAG}" >/dev/null
kubectl apply -f services/fines/k8s/fines.yaml
kubectl -n dev set image deployment/fines fines="${IMAGE_BASE}/fines:${TAG}" >/dev/null
kubectl apply -f services/circulation/k8s/circulation.yaml
kubectl -n dev set image deployment/circulation circulation="${IMAGE_BASE}/circulation:${TAG}" >/dev/null
kubectl apply -f services/notifications/k8s/notifications.yaml
kubectl -n dev set image deployment/notifications notifications="${IMAGE_BASE}/notifications:${TAG}" >/dev/null
kubectl apply -f services/bff/k8s/bff.yaml
kubectl -n dev set image deployment/bff bff="${IMAGE_BASE}/bff:${TAG}" >/dev/null
kubectl apply -f frontend/k8s/frontend.yaml
kubectl -n dev set image deployment/frontend frontend="${IMAGE_BASE}/frontend:${TAG}" >/dev/null

kubectl apply -f "$KONG_TMP"
kubectl -n kong rollout restart deployment/kong >/dev/null

kubectl -n dev rollout status deployment/catalog --timeout=240s
kubectl -n dev rollout status deployment/search --timeout=240s
kubectl -n dev rollout status deployment/members --timeout=240s
kubectl -n dev rollout status deployment/fines --timeout=240s
kubectl -n dev rollout status deployment/circulation --timeout=240s
kubectl -n dev rollout status deployment/notifications --timeout=240s
kubectl -n dev rollout status deployment/bff --timeout=240s
kubectl -n dev rollout status deployment/frontend --timeout=120s
kubectl -n kong rollout status deployment/kong --timeout=120s
echo "deploy: catalog + search + members + fines + circulation + notifications slice is live behind Kong on http://localhost:${KONG_HOST_PORT}"
