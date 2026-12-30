#!/usr/bin/env bash
# Installs the Backstage host-process app: creates it with @backstage/create-app
# when missing, overlays this repository's minimal Catalog + Scaffolder +
# TechDocs configuration, catalog entities and golden-path templates, and
# installs dependencies with yarn.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BS_ROOT="${BACKSTAGE_ROOT:-$ROOT/platform/backstage}"
APP_DIR="${BACKSTAGE_APP_DIR:-$BS_ROOT/app}"
SKIP_INSTALL=0

usage() {
  cat <<'EOF'
Usage: scripts/backstage-install.sh [--skip-install]

Creates platform/backstage/app via @backstage/create-app (if missing), syncs the
repository-owned configuration/catalog/templates and runs yarn install.

Options:
  --skip-install   Do not run yarn install (apps/catalog sync only)
  -h, --help       Show this help
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --skip-install) SKIP_INSTALL=1 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "backstage-install: unknown argument '$1'" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

require_cmd() {
  if ! command -v "$1" >/dev/null 2>&1; then
    echo "backstage-install: '$1' not found on PATH. $2" >&2
    exit 1
  fi
}

require_cmd node "Install Node.js 20+ on the Windows host (outside WSL)."
require_cmd npx "npx ships with Node.js; install Node.js 20+ on the host."
require_cmd yarn "Install Yarn (for example: corepack enable) before installing Backstage."

NODE_VERSION="$(node -v 2>/dev/null || true)"
NODE_MAJOR="$(printf '%s' "$NODE_VERSION" | sed -E 's/^v?([0-9]+).*/\1/')"
if ! printf '%s' "$NODE_MAJOR" | grep -Eq '^[0-9]+$' || [ "$NODE_MAJOR" -lt 20 ]; then
  echo "backstage-install: Node.js 20+ is required (found '${NODE_VERSION:-none}')." >&2
  exit 1
fi

if [ ! -f "$APP_DIR/packages/backend/package.json" ]; then
  APP_PARENT="$(dirname "$APP_DIR")"
  APP_NAME="$(basename "$APP_DIR")"
  mkdir -p "$APP_PARENT"
  echo "backstage-install: creating Backstage app '$APP_NAME' in $APP_PARENT with @backstage/create-app"
  (
    cd "$APP_PARENT"
    BACKSTAGE_APP_NAME="$APP_NAME" \
      npx --yes @backstage/create-app@latest --path "$APP_NAME" --skip-install
  )
  if [ ! -f "$APP_DIR/package.json" ] && [ ! -f "$APP_DIR/packages/backend/package.json" ]; then
    echo "backstage-install: @backstage/create-app did not produce an app in $APP_DIR" >&2
    exit 1
  fi
else
  echo "backstage-install: Backstage app already exists in $APP_DIR; refreshing config, catalog and templates"
fi

bash "$ROOT/scripts/backstage-sync.sh"

if [ "$SKIP_INSTALL" -eq 0 ]; then
  echo "backstage-install: installing Backstage dependencies with yarn (host Node process, outside WSL)"
  ( cd "$APP_DIR" && yarn install )
else
  echo "backstage-install: skipped yarn install (--skip-install)"
fi

if command -v mkdocs >/dev/null 2>&1; then
  echo "backstage-install: mkdocs found on PATH; TechDocs local generator is ready"
else
  echo "backstage-install: warning: mkdocs not found. Install TechDocs dependencies with: python3 -m pip install mkdocs-techdocs-core" >&2
fi

echo "backstage-install: done. Start the portal with: bash scripts/backstage-up.sh"
