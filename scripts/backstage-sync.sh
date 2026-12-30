#!/usr/bin/env bash
# Syncs the Backstage configuration, repository-owned catalog entities and
# scaffolder templates into the generated Backstage app directory. The catalog
# is imported from these files on every start, never hand-maintained in the portal.
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
BS_ROOT="${BACKSTAGE_ROOT:-$ROOT/platform/backstage}"
APP_DIR="${BACKSTAGE_APP_DIR:-$BS_ROOT/app}"

if [ ! -f "$BS_ROOT/config/app-config.yaml" ]; then
  echo "backstage-sync: missing $BS_ROOT/config/app-config.yaml" >&2
  exit 1
fi

mkdir -p "$APP_DIR"
cp "$BS_ROOT/config/app-config.yaml" "$APP_DIR/app-config.yaml"
cp "$BS_ROOT/config/app-config.production.yaml" "$APP_DIR/app-config.production.yaml"

rm -rf "$APP_DIR/catalog" "$APP_DIR/templates"
cp -R "$BS_ROOT/catalog" "$APP_DIR/catalog"
cp -R "$BS_ROOT/templates" "$APP_DIR/templates"

# Every catalog location in app-config.yaml is a file target relative to the
# Backstage backend process directory (packages/backend), i.e. ../../<path>
# from packages/backend resolves to <app-dir>/<path>.
python3 - "$APP_DIR/app-config.yaml" "$APP_DIR" <<'PY'
import pathlib
import re
import sys

config_path = pathlib.Path(sys.argv[1])
app_dir = pathlib.Path(sys.argv[2])
text = config_path.read_text(encoding="utf-8")

targets = []
try:
    import yaml  # type: ignore

    config = yaml.safe_load(text)
    for location in config.get("catalog", {}).get("locations", []):
        if location.get("type") == "file":
            targets.append(location["target"])
except ImportError:
    targets = re.findall(r"^\s*target:\s*(\S+)\s*$", text, re.MULTILINE)

missing = []
for target in targets:
    relative = target[6:] if target.startswith("../../") else target.lstrip("./")
    if not (app_dir / relative).is_file():
        missing.append(target)

if missing:
    print("backstage-sync: catalog locations missing from app directory:", file=sys.stderr)
    for target in missing:
        print(f"  - {target}", file=sys.stderr)
    sys.exit(1)

print(f"backstage-sync: validated {len(targets)} catalog locations")
PY

if [ -n "${GITHUB_TOKEN:-}" ]; then
  printf 'integrations:\n  github:\n    - host: github.com\n      token: %s\n' "$GITHUB_TOKEN" \
    > "$APP_DIR/app-config.local.yaml"
  echo "backstage-sync: GitHub integration enabled from GITHUB_TOKEN (publish:github available)"
else
  rm -f "$APP_DIR/app-config.local.yaml"
  echo "backstage-sync: GITHUB_TOKEN not set; publish:github disabled (catalog/TechDocs/template rendering still work)"
fi

echo "backstage-sync: synced config, catalog and templates into $APP_DIR"
