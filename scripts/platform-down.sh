#!/usr/bin/env bash
# Tears down the local platform created by platform-up.sh.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
source "$ROOT/platform/config.sh"

export KIND_EXPERIMENTAL_PROVIDER=podman
export PATH="$HOME/.local/bin:$PATH"

status=0
if command -v kind >/dev/null 2>&1; then
  kind delete cluster --name "$CLUSTER_NAME" || status=1
fi
if command -v podman >/dev/null 2>&1; then
  if podman container exists "$REGISTRY_CONTAINER" >/dev/null 2>&1; then
    podman rm -f -v "$REGISTRY_CONTAINER" >/dev/null || status=1
  fi
fi

if [ "$status" -ne 0 ]; then
  echo "platform-down: teardown failed" >&2
  exit 1
fi
echo "platform-down: cluster and registry removed"
