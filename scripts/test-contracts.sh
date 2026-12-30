#!/usr/bin/env bash
# Runs the consumer-driven Pact contract tests (BFF -> services REST and
# Circulation -> Catalog gRPC) on the Windows host.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"

if [ -z "${DOCKER_HOST:-}" ]; then
  if command -v podman >/dev/null 2>&1 && podman machine inspect >/dev/null 2>&1; then
    export DOCKER_HOST="npipe:////./pipe/podman-machine-default"
  fi
fi
export TESTCONTAINERS_RYUK_DISABLED=true

mvn -B -f services/pom.xml -pl bff,circulation -am test \
  -Dtest='BffPactContractTest,CatalogGrpcPactContractTest' \
  -Dsurefire.failIfNoSpecifiedTests=false "$@"
