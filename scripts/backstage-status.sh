#!/usr/bin/env bash
# Verifies the Backstage portal is reachable and its catalog API lists every
# component/resource from the repository plus the Reviews golden-path template.
set -uo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
PORTAL_URL="${BACKSTAGE_URL:-http://localhost:3000}"
BACKEND_URL="${BACKSTAGE_BACKEND_URL:-http://localhost:7007}"

if ! PORTAL_CODE="$(curl -sS -o /dev/null -w '%{http_code}' "$PORTAL_URL" 2>/dev/null)"; then
  PORTAL_CODE="000"
fi
if [ "$PORTAL_CODE" != "200" ] && [ "$PORTAL_CODE" != "302" ]; then
  echo "backstage-status: portal not reachable at $PORTAL_URL (HTTP $PORTAL_CODE)" >&2
  echo "backstage-status: start it with 'bash scripts/backstage-up.sh' (or make backstage-up)" >&2
  exit 1
fi

CATALOG_TMP="$(mktemp)"
trap 'rm -f "$CATALOG_TMP"' EXIT

if ! curl -sS -f "$BACKEND_URL/api/catalog/entities" -o "$CATALOG_TMP" 2>/dev/null; then
  echo "backstage-status: catalog API unavailable at $BACKEND_URL/api/catalog/entities" >&2
  exit 1
fi

python3 - "$ROOT" "$CATALOG_TMP" <<'PY'
import json
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
try:
    entities = json.loads(pathlib.Path(sys.argv[2]).read_text(encoding="utf-8"))
except Exception as exc:  # noqa: BLE001 - report malformed API output
    print(f"backstage-status: invalid catalog API JSON: {exc}", file=sys.stderr)
    sys.exit(1)

if not isinstance(entities, list):
    print("backstage-status: catalog API did not return an entity list", file=sys.stderr)
    sys.exit(1)

present = set()
for entity in entities:
    if isinstance(entity, dict):
        kind = str(entity.get("kind", "")).lower()
        name = str(entity.get("metadata", {}).get("name", ""))
        present.add((kind, name))

expected = []
for path in sorted((root / "platform/backstage/catalog").rglob("catalog-info.yaml")):
    text = path.read_text(encoding="utf-8")
    kind = "component" if "/components/" in path.as_posix() else "resource"
    match = re.search(r"^metadata:\n(?:  .*\n)*?  name:\s*([a-z0-9-]+)", text, re.MULTILINE)
    if not match:
        print(f"backstage-status: cannot read metadata.name from {path}", file=sys.stderr)
        sys.exit(1)
    expected.append((kind, match.group(1)))

template_path = root / "platform/backstage/templates/reviews-service/template.yaml"
template_text = template_path.read_text(encoding="utf-8")
match = re.search(r"^metadata:\n(?:  .*\n)*?  name:\s*([a-z0-9-]+)", template_text, re.MULTILINE)
if not match:
    print("backstage-status: cannot read metadata.name from reviews template", file=sys.stderr)
    sys.exit(1)
expected.append(("template", match.group(1)))

missing = [f"{kind}:{name}" for kind, name in expected if (kind, name) not in present]
if missing:
    print("backstage-status: missing catalog entities: " + ", ".join(missing), file=sys.stderr)
    sys.exit(1)

print(f"backstage-status: catalog lists {len(expected)} expected entities ({len(entities)} returned)")
PY
STATUS=$?
if [ "$STATUS" -ne 0 ]; then
  exit "$STATUS"
fi

echo "backstage-status: portal reachable at $PORTAL_URL and catalog entries present"
