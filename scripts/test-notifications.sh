#!/usr/bin/env bash
# Runs notifications unit and Testcontainers integration tests on the Windows host using
# the local Podman machine's Docker-compatible API as the container runtime.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -z "${DOCKER_HOST:-}" ]; then
  if command -v podman >/dev/null 2>&1 && podman machine inspect >/dev/null 2>&1; then
    export DOCKER_HOST="npipe:////./pipe/podman-machine-default"
  else
    SOCK="${XDG_RUNTIME_DIR:-/run/user/$(id -u)}/podman/podman.sock"
    if [ ! -S "$SOCK" ] && command -v systemctl >/dev/null 2>&1; then
      systemctl --user start podman.socket
    fi
    export DOCKER_HOST="unix://${SOCK}"
    export TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE="${SOCK}"
  fi
fi
export TESTCONTAINERS_RYUK_DISABLED=true

mvn -B -f services/pom.xml -pl notifications -am test "$@"
