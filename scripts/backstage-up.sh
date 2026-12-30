#!/usr/bin/env bash
# Starts Backstage (Catalog + Scaffolder + TechDocs) as a memory-capped host
# Node process, outside the 10 GB Podman/WSL machine. Frontend on :3000 and
# backend on :7007; both are reached through port-forward-free localhost URLs.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BS_ROOT="${BACKSTAGE_ROOT:-$ROOT/platform/backstage}"
APP_DIR="${BACKSTAGE_APP_DIR:-$BS_ROOT/app}"
HEAP_MB="${BACKSTAGE_NODE_HEAP_MB:-2048}"
DETACH=0
INSTALL=0

usage() {
  cat <<'EOF'
Usage: scripts/backstage-up.sh [--detach] [--install] [--heap-mb N]

Starts the Backstage host Node process (NODE_OPTIONS=--max-old-space-size=N)
from platform/backstage/app. The catalog is re-synced from the repository first.

Options:
  --detach       Run in the background and write logs/pid under platform/backstage/.run
  --install      Create/install the app first if missing
  --heap-mb N    Node heap cap in MiB (default 2048; env BACKSTAGE_NODE_HEAP_MB)
  -h, --help     Show this help
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --detach|-d) DETACH=1 ;;
    --install) INSTALL=1 ;;
    --heap-mb)
      shift
      if [ "$#" -eq 0 ]; then echo "backstage-up: --heap-mb requires a value" >&2; exit 2; fi
      HEAP_MB="$1"
      ;;
    -h|--help) usage; exit 0 ;;
    *) echo "backstage-up: unknown argument '$1'" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

if ! printf '%s' "$HEAP_MB" | grep -Eq '^[0-9]+$'; then
  echo "backstage-up: heap size must be a number of MiB (got '$HEAP_MB')" >&2
  exit 2
fi

if ! command -v node >/dev/null 2>&1; then
  echo "backstage-up: 'node' not found on PATH. Install Node.js 20+ on the Windows host." >&2
  exit 1
fi
if ! command -v yarn >/dev/null 2>&1; then
  echo "backstage-up: 'yarn' not found on PATH. Install Yarn (for example: corepack enable)." >&2
  exit 1
fi

if [ ! -f "$APP_DIR/packages/backend/package.json" ]; then
  if [ "$INSTALL" -eq 1 ]; then
    bash "$ROOT/scripts/backstage-install.sh"
  else
    echo "backstage-up: Backstage app is not installed at $APP_DIR" >&2
    echo "backstage-up: run 'bash scripts/backstage-install.sh' (or make backstage-install) first, or pass --install" >&2
    exit 1
  fi
fi

bash "$ROOT/scripts/backstage-sync.sh"

if [ -n "${NODE_OPTIONS:-}" ]; then
  export NODE_OPTIONS="${NODE_OPTIONS} --max-old-space-size=${HEAP_MB}"
else
  export NODE_OPTIONS="--max-old-space-size=${HEAP_MB}"
fi
export BACKSTAGE_NODE_HEAP_MB="$HEAP_MB"

if ! command -v mkdocs >/dev/null 2>&1; then
  echo "backstage-up: warning: mkdocs not found; TechDocs rendering needs: python3 -m pip install mkdocs-techdocs-core" >&2
fi

echo "backstage-up: starting Backstage on http://localhost:3000 (backend http://localhost:7007)"
echo "backstage-up: NODE_OPTIONS='${NODE_OPTIONS}' (host process outside WSL memory cap)"

if [ "$DETACH" -eq 1 ]; then
  LOG_DIR="${BACKSTAGE_LOG_DIR:-$BS_ROOT/.run}"
  mkdir -p "$LOG_DIR"
  (
    cd "$APP_DIR"
    nohup yarn dev > "$LOG_DIR/backstage.log" 2>&1 &
    echo $! > "$LOG_DIR/backstage.pid"
  )
  echo "backstage-up: detached (pid $(cat "$LOG_DIR/backstage.pid"), log $LOG_DIR/backstage.log)"
  echo "backstage-up: check readiness with: bash scripts/backstage-status.sh"
else
  cd "$APP_DIR"
  exec yarn dev
fi
