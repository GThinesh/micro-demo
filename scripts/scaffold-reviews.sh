#!/usr/bin/env bash
# Local golden-path scaffolder: renders the same reviews-service skeleton that
# the Backstage Software Template publishes, then verifies the generated module
# (static checks + Maven unit/MockMvc tests with the JaCoCo >= 80% gate).
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
SKELETON="${SCAFFOLDER_SKELETON:-$ROOT/platform/backstage/templates/reviews-service/skeleton}"
OUT="$ROOT/services/reviews"
SERVICE_NAME="reviews"
OWNER="library-team"
SYSTEM="library-platform"
DESCRIPTION="Book reviews service for the library platform"
NAMESPACE="dev"
REPO_URL="https://github.com/GThinesh/reviews.git"
IMAGE_REPOSITORY="ghcr.io/gthinesh/micro-demo/reviews"
ISSUER="http://localhost:8000/auth/realms/library"
FORCE=0
SKIP_TEST=0

usage() {
  cat <<'EOF'
Usage: scripts/scaffold-reviews.sh [options]

Renders the golden-path Reviews Spring Boot skeleton into an output directory
(default services/reviews) and runs its Maven tests unless --skip-test is given.

Options:
  --out DIR                Output directory (default: services/reviews)
  --service-name NAME      Service identifier (default: reviews)
  --owner GROUP            Backstage owner group (default: library-team)
  --system SYSTEM          Backstage system (default: library-platform)
  --description TEXT       Catalog/README description
  --namespace ENV          dev | staging | prod (default: dev)
  --repo-url URL           Git clone URL for gitops/application.yaml
  --image-repository REPO  Container image repository for Kustomize overlays
  --issuer URL             OIDC issuer URL
  --force                  Render into a non-empty output directory
  --skip-test              Static rendering/checks only (do not run Maven)
  -h, --help               Show this help
EOF
}

while [ "$#" -gt 0 ]; do
  case "$1" in
    --out) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --out requires a value" >&2; exit 2; }; OUT="$1" ;;
    --service-name) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --service-name requires a value" >&2; exit 2; }; SERVICE_NAME="$1" ;;
    --owner) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --owner requires a value" >&2; exit 2; }; OWNER="$1" ;;
    --system) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --system requires a value" >&2; exit 2; }; SYSTEM="$1" ;;
    --description) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --description requires a value" >&2; exit 2; }; DESCRIPTION="$1" ;;
    --namespace) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --namespace requires a value" >&2; exit 2; }; NAMESPACE="$1" ;;
    --repo-url) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --repo-url requires a value" >&2; exit 2; }; REPO_URL="$1" ;;
    --image-repository) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --image-repository requires a value" >&2; exit 2; }; IMAGE_REPOSITORY="$1" ;;
    --issuer) shift; [ "$#" -gt 0 ] || { echo "scaffold-reviews: --issuer requires a value" >&2; exit 2; }; ISSUER="$1" ;;
    --force) FORCE=1 ;;
    --skip-test) SKIP_TEST=1 ;;
    -h|--help) usage; exit 0 ;;
    *) echo "scaffold-reviews: unknown argument '$1'" >&2; usage >&2; exit 2 ;;
  esac
  shift
done

if ! printf '%s' "$SERVICE_NAME" | grep -Eq '^[a-z][a-z0-9]*$'; then
  echo "scaffold-reviews: service name must match ^[a-z][a-z0-9]*$ (got '$SERVICE_NAME')" >&2
  exit 2
fi
case "$NAMESPACE" in
  dev|staging|prod) ;;
  *) echo "scaffold-reviews: namespace must be dev, staging or prod (got '$NAMESPACE')" >&2; exit 2 ;;
esac

case "$OUT" in
  /*|[A-Za-z]:[/\\]*) OUT_ABS="$OUT" ;;
  *) OUT_ABS="$ROOT/$OUT" ;;
esac

case "$OUT_ABS" in
  ""|"/"|"$ROOT"|"$ROOT/.git"|"$ROOT/services"|"$ROOT/platform"|"$ROOT/scripts"|"$ROOT/frontend"|"$ROOT/docs")
    echo "scaffold-reviews: refusing to use protected output path '$OUT_ABS'" >&2
    exit 1
    ;;
esac

if [ -e "$OUT_ABS" ] && [ ! -d "$OUT_ABS" ]; then
  echo "scaffold-reviews: output path exists and is not a directory: $OUT_ABS" >&2
  exit 1
fi
if [ -d "$OUT_ABS" ] && [ -n "$(ls -A "$OUT_ABS" 2>/dev/null || true)" ] && [ "$FORCE" -eq 0 ]; then
  echo "scaffold-reviews: $OUT_ABS already exists and is not empty; pass --force to overwrite" >&2
  exit 1
fi
if [ "$FORCE" -eq 1 ] && [ -d "$OUT_ABS" ]; then
  rm -rf "$OUT_ABS"
fi

echo "scaffold-reviews: rendering golden-path '$SERVICE_NAME' into $OUT_ABS"
python3 "$ROOT/scripts/scaffold-render.py" \
  --skeleton "$SKELETON" \
  --out "$OUT_ABS" \
  --set "serviceName=$SERVICE_NAME" \
  --set "owner=$OWNER" \
  --set "system=$SYSTEM" \
  --set "description=$DESCRIPTION" \
  --set "namespace=$NAMESPACE" \
  --set "imageRepository=$IMAGE_REPOSITORY" \
  --set "gitRepoUrl=$REPO_URL" \
  --set "issuer=$ISSUER"

python3 - "$OUT_ABS" <<'PY'
import json
import pathlib
import sys
import xml.etree.ElementTree as ET

out = pathlib.Path(sys.argv[1])
required = [
    "pom.xml",
    "Dockerfile",
    "catalog-info.yaml",
    "mkdocs.yml",
    "docs/index.md",
    "README.md",
    ".github/workflows/ci.yml",
    "gitops/application.yaml",
    "observability/dashboard.json",
    "src/main/java/com/microdemo/reviews/ReviewsApplication.java",
    "src/main/java/com/microdemo/reviews/api/ReviewController.java",
    "src/main/java/com/microdemo/reviews/service/ReviewService.java",
    "src/test/java/com/microdemo/reviews/ReviewsApplicationTest.java",
    "k8s/base/deployment.yaml",
    "k8s/base/peer-authentication.yaml",
    "k8s/overlays/dev/kustomization.yaml",
    "k8s/overlays/staging/kustomization.yaml",
    "k8s/overlays/prod/kustomization.yaml",
]
missing = [path for path in required if not (out / path).is_file()]
if missing:
    print("scaffold-reviews: missing generated files: " + ", ".join(missing), file=sys.stderr)
    sys.exit(1)

ET.parse(out / "pom.xml")
json.loads((out / "observability/dashboard.json").read_text(encoding="utf-8"))

for path in out.rglob("*"):
    if path.is_file():
        text = path.read_text(encoding="utf-8")
        if "${{ values." in text:
            print(f"scaffold-reviews: unresolved template value in {path}", file=sys.stderr)
            sys.exit(1)
        if "{% raw %}" in text or "{% endraw %}" in text:
            print(f"scaffold-reviews: unprocessed raw block in {path}", file=sys.stderr)
            sys.exit(1)

print(f"scaffold-reviews: verified {len(required)} required files, pom.xml, dashboard JSON and template substitution")
PY

if [ "$SKIP_TEST" -eq 0 ]; then
  if ! command -v mvn >/dev/null 2>&1; then
    echo "scaffold-reviews: mvn not found on PATH; pass --skip-test for static rendering only" >&2
    exit 1
  fi
  echo "scaffold-reviews: running Maven tests for the generated service (unit + MockMvc, JaCoCo >= 80%)"
  mvn -B -q -f "$OUT_ABS/pom.xml" test
  echo "scaffold-reviews: generated service tests passed"
else
  echo "scaffold-reviews: skipped Maven verification (--skip-test)"
fi

echo "scaffold-reviews: done — $OUT_ABS"
echo "scaffold-reviews: next: mvn -B -f \"$OUT_ABS/pom.xml\" package && podman build -t $IMAGE_REPOSITORY:latest \"$OUT_ABS\""
echo "scaffold-reviews: then apply gitops/application.yaml in ArgoCD and confirm the catalog entry in Backstage"
