#!/usr/bin/env bash
# Brings up the local platform inside WSL Ubuntu: kind cluster (Podman provider),
# local container registry, namespaces, Kong DB-less gateway, and probe route.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

export KIND_EXPERIMENTAL_PROVIDER=podman
export PATH="$HOME/.local/bin:$PATH"

if ! command -v podman >/dev/null 2>&1; then
  echo "platform-up: podman is not installed in WSL." >&2
  echo "platform-up: run: sudo apt-get update && sudo apt-get install -y podman uidmap slirp4netns fuse-overlayfs" >&2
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
  echo "platform-up: installing $name $expected into $HOME/.local/bin"
  mkdir -p "$HOME/.local/bin"
  curl -fsSL -o "$HOME/.local/bin/$name" "$url"
  chmod +x "$HOME/.local/bin/$name"
}

ensure_tool kubectl "v${KUBECTL_VERSION}" "kubectl version --client" \
  "https://dl.k8s.io/release/v${KUBECTL_VERSION}/bin/linux/amd64/kubectl"
ensure_tool kind "$KIND_VERSION" "kind --version" \
  "https://kind.sigs.k8s.io/dl/v${KIND_VERSION}/kind-linux-amd64"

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

kubectl apply -f platform/namespaces.yaml
kubectl apply -f platform/probe.yaml
kubectl apply -f platform/kong.yaml

kubectl -n dev rollout status deployment/probe --timeout=180s
kubectl -n kong rollout status deployment/kong --timeout=180s
echo "platform-up: platform ready"
