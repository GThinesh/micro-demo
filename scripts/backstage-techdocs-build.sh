#!/usr/bin/env bash
# Builds TechDocs for every catalog entity with MkDocs (techdocs-core plugin),
# proving each entity's mkdocs.yml + docs/ render. Requires on the host:
#   python3 -m pip install mkdocs-techdocs-core
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BS_ROOT="${BACKSTAGE_ROOT:-$ROOT/platform/backstage}"

if ! command -v mkdocs >/dev/null 2>&1; then
  echo "backstage-techdocs-build: mkdocs not found on PATH." >&2
  echo "backstage-techdocs-build: install it with: python3 -m pip install mkdocs-techdocs-core" >&2
  exit 1
fi

BUILD_ROOT="$(mktemp -d)"
trap 'rm -rf "$BUILD_ROOT"' EXIT

COUNT=0
for MKDOCS_YML in "$BS_ROOT"/catalog/components/*/mkdocs.yml "$BS_ROOT"/catalog/resources/*/mkdocs.yml; do
  [ -f "$MKDOCS_YML" ] || continue
  DIR="$(dirname "$MKDOCS_YML")"
  NAME="$(basename "$DIR")"
  SITE="$BUILD_ROOT/$NAME"
  echo "backstage-techdocs-build: rendering $NAME"
  ( cd "$DIR" && mkdocs build --strict --quiet --site-dir "$SITE" )
  if [ ! -f "$SITE/index.html" ]; then
    echo "backstage-techdocs-build: MkDocs produced no index.html for $NAME" >&2
    exit 1
  fi
  COUNT=$((COUNT + 1))
done

if [ "$COUNT" -eq 0 ]; then
  echo "backstage-techdocs-build: no TechDocs sources found under $BS_ROOT/catalog" >&2
  exit 1
fi

echo "backstage-techdocs-build: rendered TechDocs for $COUNT entities"
