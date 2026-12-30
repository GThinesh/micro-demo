#!/usr/bin/env bash
# Brings up the local platform on the Windows host with local Podman: kind
# cluster (Podman provider, through the running podman machine), local container
# registry, namespaces, Kong DB-less gateway, and probe route.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

export KIND_EXPERIMENTAL_PROVIDER=podman
export PATH="$HOME/.local/bin:$PATH"

is_windows() {
  case "$(uname -s)" in
    MINGW*|MSYS*|CYGWIN*) return 0 ;;
    *) return 1 ;;
  esac
}

if ! command -v podman >/dev/null 2>&1; then
  echo "platform-up: podman is not installed." >&2
  if is_windows; then
    echo "platform-up: install Podman Desktop / Podman CLI, then run: podman machine init && podman machine start" >&2
  else
    echo "platform-up: run: sudo apt-get update && sudo apt-get install -y podman uidmap slirp4netns fuse-overlayfs" >&2
  fi
  exit 1
fi

ensure_tool() {
  local name="$1" expected="$2" version_cmd="$3" url="$4" installed
  if command -v "$name" >/dev/null 2>&1; then
    installed="$(bash -c "$version_cmd" 2>/dev/null || true)"
    if [[ "$installed" == *"$expected"* ]]; then
      return 0
    fi
  fi
  if is_windows; then
    echo "platform-up: $name $expected is required; install it on Windows (e.g. winget install Kubernetes.$name) and retry" >&2
    return 1
  fi
  echo "platform-up: installing $name $expected into $HOME/.local/bin"
  mkdir -p "$HOME/.local/bin"
  curl -fsSL -o "$HOME/.local/bin/$name" "$url"
  chmod +x "$HOME/.local/bin/$name"
}

ensure_tool kubectl "v${KUBECTL_VERSION}" "kubectl version --client" \
  "https://dl.k8s.io/release/v${KUBECTL_VERSION}/bin/linux/amd64/kubectl"
ensure_tool kind "$KIND_VERSION" "kind --version" \
  "https://kind.sigs.k8s.io/dl/v${KIND_VERSION}/kind-linux-amd64"

ensure_istioctl() {
  local installed tmp
  if command -v istioctl >/dev/null 2>&1; then
    installed="$(istioctl version --remote=false 2>/dev/null || true)"
    if [[ "$installed" == *"${ISTIO_VERSION}"* ]]; then
      return 0
    fi
  fi
  if is_windows; then
    echo "platform-up: istioctl ${ISTIO_VERSION} is required; install it on Windows (e.g. winget install Istio.Istio) and retry" >&2
    return 1
  fi
  echo "platform-up: installing istioctl ${ISTIO_VERSION} into $HOME/.local/bin"
  mkdir -p "$HOME/.local/bin"
  tmp="$(mktemp -d)"
  curl -fsSL -o "$tmp/istioctl.tar.gz" \
    "https://github.com/istio/istio/releases/download/${ISTIO_VERSION}/istioctl-${ISTIO_VERSION}-linux-amd64.tar.gz"
  tar -xzf "$tmp/istioctl.tar.gz" -C "$tmp"
  install -m 0755 "$tmp/istioctl" "$HOME/.local/bin/istioctl"
  rm -rf "$tmp"
}

clusters="$(kind get clusters 2>/dev/null || true)"
if ! grep -qx "$CLUSTER_NAME" <<< "$clusters"; then
  echo "platform-up: creating kind cluster '$CLUSTER_NAME'"
  kind create cluster --name "$CLUSTER_NAME" --config platform/kind/kind-config.yaml
else
  echo "platform-up: kind cluster '$CLUSTER_NAME' already exists"
fi

if podman container exists "$REGISTRY_CONTAINER" 2>/dev/null; then
  podman start "$REGISTRY_CONTAINER" >/dev/null 2>&1 || true
else
  echo "platform-up: starting local registry on 127.0.0.1:${REGISTRY_HOST_PORT}"
  podman run -d --restart=always --name "$REGISTRY_CONTAINER" \
    -p "127.0.0.1:${REGISTRY_HOST_PORT}:5000" \
    --network kind registry:3 >/dev/null
fi

networks="$(podman inspect "$REGISTRY_CONTAINER" \
  --format '{{range $k, $v := .NetworkSettings.Networks}}{{$k}} {{end}}')"
if ! grep -qw kind <<< "$networks"; then
  podman network connect kind "$REGISTRY_CONTAINER"
fi

for _ in $(seq 1 30); do
  if curl -fsS "http://localhost:${REGISTRY_HOST_PORT}/v2/" >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
curl -fsS "http://localhost:${REGISTRY_HOST_PORT}/v2/" >/dev/null

istio_installed_now=0
if kubectl -n istio-system get deployment istiod >/dev/null 2>&1 \
  && kubectl -n istio-system get daemonset ztunnel >/dev/null 2>&1 \
  && kubectl -n istio-system get daemonset istio-cni-node >/dev/null 2>&1; then
  echo "platform-up: Istio ambient already installed"
else
  ensure_istioctl
  if ! kubectl get crd gateways.gateway.networking.k8s.io >/dev/null 2>&1; then
    echo "platform-up: installing Gateway API CRDs v${GATEWAY_API_VERSION}"
    kubectl apply --server-side -f \
      "https://github.com/kubernetes-sigs/gateway-api/releases/download/v${GATEWAY_API_VERSION}/experimental-install.yaml"
  fi
  echo "platform-up: installing Istio ambient profile ${ISTIO_VERSION}"
  istioctl install --set profile=ambient --skip-confirmation
  istio_installed_now=1
fi

kubectl apply -f platform/namespaces.yaml
kubectl apply -f platform/istio.yaml

# Enroll pre-existing workloads when upgrading a running cluster into the mesh.
# Namespace ambient labels must exist before the restarted pods are created.
if [ "$istio_installed_now" = 1 ]; then
  for deployment in probe catalog frontend keycloak search members circulation fines notifications; do
    if kubectl -n dev get deployment "$deployment" >/dev/null 2>&1; then
      kubectl -n dev rollout restart "deployment/$deployment" >/dev/null
      kubectl -n dev rollout status "deployment/$deployment" --timeout=300s
    fi
  done
  if kubectl -n dev get statefulset postgres >/dev/null 2>&1; then
    kubectl -n dev rollout restart statefulset/postgres >/dev/null
    kubectl -n dev rollout status statefulset/postgres --timeout=180s
  fi
  if kubectl -n kong get deployment kong >/dev/null 2>&1; then
    kubectl -n kong rollout restart deployment/kong >/dev/null
    kubectl -n kong rollout status deployment/kong --timeout=120s
  fi
fi

kubectl apply -f platform/redpanda.yaml
if ! kubectl -n dev get secret meilisearch-master-key >/dev/null 2>&1; then
  kubectl -n dev create secret generic meilisearch-master-key \
    --from-literal=MEILI_MASTER_KEY="$(openssl rand -hex 16)" >/dev/null
  echo "platform-up: created generated dev secret 'meilisearch-master-key'"
fi
kubectl apply -f platform/meilisearch.yaml
kubectl apply -f platform/redis.yaml
if ! kubectl -n dev get secret minio-credentials >/dev/null 2>&1; then
  kubectl -n dev create secret generic minio-credentials \
    --from-literal=MINIO_ROOT_USER=minio \
    --from-literal=MINIO_ROOT_PASSWORD="$(openssl rand -hex 16)" >/dev/null
  echo "platform-up: created generated dev secret 'minio-credentials'"
fi
kubectl apply -f platform/minio.yaml
if ! kubectl -n dev get secret vault-dev-root-token >/dev/null 2>&1; then
  kubectl -n dev create secret generic vault-dev-root-token \
    --from-literal=VAULT_DEV_ROOT_TOKEN_ID="$(openssl rand -hex 16)" >/dev/null
  echo "platform-up: created generated dev secret 'vault-dev-root-token'"
fi
kubectl apply -f platform/vault.yaml
kubectl apply -f platform/mailpit.yaml
kubectl apply -f platform/probe.yaml
kubectl apply -f platform/kong.yaml

for _ in $(seq 1 60); do
  if kubectl -n dev get deployment waypoint >/dev/null 2>&1; then
    break
  fi
  sleep 1
done
kubectl -n dev rollout status deployment/waypoint --timeout=180s
kubectl -n redpanda rollout status statefulset/redpanda --timeout=240s
kubectl -n dev rollout status statefulset/meilisearch --timeout=240s
kubectl -n dev rollout status deployment/redis --timeout=120s
kubectl -n dev rollout status statefulset/minio --timeout=240s
kubectl -n dev rollout status deployment/vault --timeout=180s
kubectl -n mailpit rollout status deployment/mailpit --timeout=180s
kubectl -n dev rollout status deployment/probe --timeout=180s
kubectl -n kong rollout status deployment/kong --timeout=180s
echo "platform-up: platform ready"
