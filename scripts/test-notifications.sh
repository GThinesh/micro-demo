#!/usr/bin/env bash
# Runs notifications unit and Testcontainers integration tests inside WSL using
# the rootless Podman socket as the container runtime.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

SOCK="${XDG_RUNTIME_DIR}/podman/podman.sock"
if [ ! -S "$SOCK" ]; then
  systemctl --user start podman.socket
fi

export DOCKER_HOST="unix://${SOCK}"
export TESTCONTAINERS_RYUK_DISABLED=true
export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${SOCK}"

mvn -B -f services/pom.xml -pl notifications -am test "$@"
