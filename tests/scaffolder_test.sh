#!/usr/bin/env bash
# Tests for the Reviews golden-path template and local scaffolder (ticket 29).
# Validates the Backstage Software Template, renders the skeleton locally to a
# temp directory, checks the generated Spring Boot service artifacts, and runs
# the generated service's Maven test suite + JaCoCo gate.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TEMPLATE_DIR="$ROOT/platform/backstage/templates/reviews-service"

TEMP_DIRS=()
cleanup() {
  local dir
  for dir in "${TEMP_DIRS[@]:-}"; do
    [ -n "$dir" ] && rm -rf "$dir"
  done
}
trap cleanup EXIT

make_temp_dir() {
  local dir
  dir="$(mktemp -d)"
  TEMP_DIRS+=("$dir")
  printf '%s' "$dir"
}

new_case() {
  CASE_DIR="$(make_temp_dir)"
  OUT_DIR="$CASE_DIR/reviews"
  OUT_FILE="$CASE_DIR/out.txt"
}

run_scaffold() {
  bash "$ROOT/scripts/scaffold-reviews.sh" "$@" > "$OUT_FILE" 2>&1
  return $?
}

with_env() {
  # Usage: with_env KEY=VALUE ... -- command...
  local -a envs=()
  while [ "$#" -gt 0 ] && [ "$1" != "--" ]; do
    envs+=("$1")
    shift
  done
  [ "${1:-}" = "--" ] && shift
  env ${envs[@]+"${envs[@]}"} "$@"
}

output() {
  cat "$OUT_FILE"
}

contains() {
  printf '%s\n' "$1" | grep -qF -- "$2"
}

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT_FILE"
}

test_template_is_valid() {
  python3 - "$ROOT" <<'PY'
import pathlib
import re
import sys
import yaml

root = pathlib.Path(sys.argv[1])
tpl_path = root / "platform/backstage/templates/reviews-service/template.yaml"
skeleton = tpl_path.parent / "skeleton"
errors = []

def check(condition, message):
    if not condition:
        errors.append(message)

data = yaml.safe_load(tpl_path.read_text(encoding="utf-8"))
check(data.get("kind") == "Template", "kind is not Template")
meta = data.get("metadata", {})
check(meta.get("name") == "reviews-service-template", "metadata.name mismatch")
check("golden-path" in (meta.get("tags") or []), "golden-path tag missing")
spec = data.get("spec", {})
check(spec.get("owner") == "platform-team", "owner should be platform-team")
check(spec.get("type") == "service", "type should be service")

params = {}
for group in spec.get("parameters", []):
    for key, schema in group.get("properties", {}).items():
        params[key] = schema
for key in ["serviceName", "owner", "system", "description", "repoUrl", "gitRepoUrl",
            "namespace", "imageRepository", "issuer"]:
    check(key in params, f"parameter {key} missing")
check(params.get("serviceName", {}).get("default") == "reviews", "serviceName default must be reviews")
check(params.get("owner", {}).get("default") == "library-team", "owner default must be library-team")
check(params.get("system", {}).get("default") == "library-platform", "system default mismatch")
check(params.get("namespace", {}).get("enum") == ["dev", "staging", "prod"], "namespace enum mismatch")
check(params.get("namespace", {}).get("default") == "dev", "namespace default mismatch")
check("github.com" in params.get("repoUrl", {}).get("default", ""), "repoUrl default not a GitHub repo URL")
check(params.get("imageRepository", {}).get("default") == "ghcr.io/gthinesh/micro-demo/reviews", "imageRepository default mismatch")
check("allowedHosts" in params.get("repoUrl", {}).get("ui:options", {}), "repoUrl picker allowedHosts missing")

steps = spec.get("steps", [])
actions = [step.get("action") for step in steps]
for action in ["fetch:template", "publish:github", "catalog:register"]:
    check(action in actions, f"step {action} missing")
fetch = next((s for s in steps if s.get("action") == "fetch:template"), {})
check(fetch.get("input", {}).get("url") == "./skeleton", "fetch:template url must be ./skeleton")
check(fetch.get("input", {}).get("targetPath") == ".", "fetch:template targetPath must be .")
values = fetch.get("input", {}).get("values", {})
for key in params:
    if key != "repoUrl":
        check(key in values, f"fetch:template does not pass value {key}")
publish = next((s for s in steps if s.get("action") == "publish:github"), {})
check("repoUrl" in publish.get("input", {}), "publish:github repoUrl input missing")
register = next((s for s in steps if s.get("action") == "catalog:register"), {})
check(register.get("input", {}).get("catalogInfoPath") == "/catalog-info.yaml", "catalog:register catalogInfoPath mismatch")
output = spec.get("output", {})
link_titles = [l.get("title") for l in output.get("links", [])]
check("Repository" in link_titles and "Open catalog entity" in link_titles and "ArgoCD application" in link_titles,
      "template output links incomplete")

used = set()
for path in skeleton.rglob("*"):
    if path.is_file():
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        used.update(re.findall(r"\$\{\{\s*values\.([A-Za-z0-9_]+)\s*\}\}", text))
        check(text.count("{% raw %}") == text.count("{% endraw %}"), f"unbalanced raw blocks in {path}")
missing = sorted(used - set(values))
check(not missing, f"skeleton placeholders not supplied by template: {missing}")

required = [
    "pom.xml", "Dockerfile", "catalog-info.yaml", "mkdocs.yml", "docs/index.md", "README.md",
    ".github/workflows/ci.yml", "gitops/application.yaml", "observability/dashboard.json",
    "k8s/base/kustomization.yaml", "k8s/base/deployment.yaml", "k8s/base/service.yaml",
    "k8s/base/peer-authentication.yaml", "k8s/overlays/dev/kustomization.yaml",
    "k8s/overlays/staging/kustomization.yaml", "k8s/overlays/prod/kustomization.yaml",
    "src/main/java/com/microdemo/reviews/ReviewsApplication.java",
    "src/main/java/com/microdemo/reviews/api/ReviewController.java",
    "src/main/java/com/microdemo/reviews/api/ReviewRequest.java",
    "src/main/java/com/microdemo/reviews/config/SecurityConfig.java",
    "src/main/java/com/microdemo/reviews/domain/Review.java",
    "src/main/java/com/microdemo/reviews/service/ReviewService.java",
    "src/main/java/com/microdemo/reviews/service/ReviewNotFoundException.java",
    "src/main/resources/application.yml",
    "src/test/java/com/microdemo/reviews/ReviewsApplicationTest.java",
    "src/test/java/com/microdemo/reviews/service/ReviewServiceTest.java",
]
for rel in required:
    check((skeleton / rel).is_file(), f"skeleton missing {rel}")

if errors:
    print("\n".join(errors))
    sys.exit(1)
print("template ok")
PY
}

assert_rendered() {
  local dir="$1" service="$2" owner="$3" namespace="$4" image_repo="$5" repo_url="$6"
  python3 - "$dir" "$service" "$owner" "$namespace" "$image_repo" "$repo_url" <<'PY'
import json
import pathlib
import sys
import xml.etree.ElementTree as ET
import yaml

out = pathlib.Path(sys.argv[1])
service, owner, namespace, image_repo, repo_url = sys.argv[2:7]
errors = []

def check(condition, message):
    if not condition:
        errors.append(message)

for path in out.rglob("*"):
    if path.is_file():
        text = path.read_text(encoding="utf-8")
        check("${{ values." not in text, f"unresolved values placeholder in {path}")
        check("{% raw %}" not in text and "{% endraw %}" not in text, f"raw block left in {path}")

# pom.xml
pom = ET.parse(out / "pom.xml").getroot()
ns = {"m": "http://maven.apache.org/POM/4.0.0"}
check(pom.findtext("m:artifactId", namespaces=ns) == service, "pom artifactId mismatch")
check(pom.findtext("m:properties/m:java.version", namespaces=ns) == "25", "pom java.version must be 25")
check(pom.findtext("m:parent/m:version", namespaces=ns) == "4.2.1", "pom Spring Boot parent version mismatch")
deps = {d.findtext("m:artifactId", namespaces=ns) for d in pom.findall("m:dependencies/m:dependency", ns)}
for dep in ["spring-boot-starter-webmvc", "spring-boot-starter-actuator", "spring-boot-starter-validation",
            "spring-boot-starter-security-oauth2-resource-server", "spring-boot-starter-opentelemetry",
            "micrometer-registry-prometheus", "springdoc-openapi-starter-webmvc-ui",
            "spring-boot-starter-webmvc-test", "spring-boot-starter-security-test"]:
    check(dep in deps, f"pom missing dependency {dep}")
jacoco_xml = (out / "pom.xml").read_text(encoding="utf-8")
check("jacoco-maven-plugin" in jacoco_xml and "<minimum>0.80</minimum>" in jacoco_xml, "JaCoCo 80% gate missing")

# application.yml
app_yml = yaml.safe_load((out / "src/main/resources/application.yml").read_text(encoding="utf-8"))
check(app_yml["server"]["servlet"]["context-path"] == f"/api/{service}", "context path mismatch")
check(app_yml["spring"]["application"]["name"] == service, "spring application name mismatch")
check("prometheus" in app_yml["management"]["endpoints"]["web"]["exposure"]["include"], "prometheus endpoint not exposed")
check("health" in app_yml["management"]["endpoints"]["web"]["exposure"]["include"], "health endpoint not exposed")
check("otlp" in app_yml.get("management", {}), "OTLP config missing")
check(app_yml["logging"]["structured"]["format"]["console"] == "ecs", "structured JSON logging not configured")

# Dockerfile
dockerfile = (out / "Dockerfile").read_text(encoding="utf-8")
check("eclipse-temurin:25-jre-noble" in dockerfile, "Dockerfile base image mismatch")
check(f"target/{service}.jar" in dockerfile, "Dockerfile jar copy mismatch")
check("-XX:MaxRAMPercentage=70" in dockerfile, "Dockerfile memory flag missing")

# catalog-info
catalog = yaml.safe_load((out / "catalog-info.yaml").read_text(encoding="utf-8"))
meta = catalog["metadata"]
spec = catalog["spec"]
check(meta["name"] == service, "catalog name mismatch")
check(meta["annotations"]["backstage.io/techdocs-ref"] == "dir:.", "techdocs-ref missing")
check(meta["annotations"]["argocd/app-name"] == service, "argocd/app-name mismatch")
check(f'service="{service}"' in meta["annotations"]["grafana/dashboard-selector"], "grafana selector mismatch")
links = {l["title"]: l["url"] for l in meta["links"]}
check("Grafana dashboard" in links and links["Grafana dashboard"].startswith("http://localhost:3000"), "Grafana link missing")
check(links.get("ArgoCD application") == f"http://localhost:8080/applications/{service}", "ArgoCD link mismatch")
check(links.get("OpenAPI 3.1", "").endswith(f"/api/{service}/v3/api-docs"), "OpenAPI link mismatch")
check(spec["owner"] == owner, "catalog owner mismatch")
check(spec["system"] == "library-platform", "catalog system mismatch")
check(spec["lifecycle"] == "experimental", "catalog lifecycle mismatch")
check(spec["type"] == "service", "catalog type mismatch")

# TechDocs
mkdocs = yaml.safe_load((out / "mkdocs.yml").read_text(encoding="utf-8"))
check("techdocs-core" in mkdocs["plugins"], "mkdocs techdocs-core missing")
check((out / "docs/index.md").is_file() and service in (out / "docs/index.md").read_text(encoding="utf-8"),
      "docs/index.md missing or not rendered")

# CI workflow
ci_text = (out / ".github/workflows/ci.yml").read_text(encoding="utf-8")
ci = yaml.safe_load(ci_text)
check("build-test" in ci["jobs"] and "image" in ci["jobs"], "CI jobs missing")
for needle in ["actions/checkout@v4", "actions/setup-java@v4", "mvn -B verify", "trivy",
               "Syft SBOM", "anchore/sbom-action", "cosign sign", "ghcr.io", "docker push",
               "${{ github.sha }}", "${{ secrets.GITHUB_TOKEN }}", "${{ secrets.COSIGN_PRIVATE_KEY }}"]:
    check(needle in ci_text, f"CI workflow missing {needle}")

# Observability dashboard
dashboard = json.loads((out / "observability/dashboard.json").read_text(encoding="utf-8"))
check(service in dashboard["title"], "dashboard title not rendered")
check(len(dashboard["panels"]) >= 3, "dashboard panels missing")

# K8s base
deployment = yaml.safe_load((out / "k8s/base/deployment.yaml").read_text(encoding="utf-8"))
check(deployment["metadata"]["name"] == service, "deployment name mismatch")
container = deployment["spec"]["template"]["spec"]["containers"][0]
check(container["image"] == f"{image_repo}:latest", "deployment image mismatch")
limits = container["resources"]["limits"]
check("memory" in limits and "cpu" in limits, "deployment resource limits missing")
env = {e["name"]: e.get("value") for e in container["env"]}
check(env.get("OTEL_SERVICE_NAME") == service, "OTEL_SERVICE_NAME mismatch")
check("otel-collector" in env.get("OTEL_EXPORTER_OTLP_TRACES_ENDPOINT", ""), "OTLP endpoint missing")
check(container["readinessProbe"]["httpGet"]["path"] == f"/api/{service}/actuator/health/readiness", "readiness probe path mismatch")
check(container["livenessProbe"]["httpGet"]["path"] == f"/api/{service}/actuator/health/liveness", "liveness probe path mismatch")
service_res = yaml.safe_load((out / "k8s/base/service.yaml").read_text(encoding="utf-8"))
check(service_res["metadata"]["name"] == service, "k8s service name mismatch")
peer = yaml.safe_load((out / "k8s/base/peer-authentication.yaml").read_text(encoding="utf-8"))
check(peer["kind"] == "PeerAuthentication" and peer["spec"]["mtls"]["mode"] == "STRICT", "STRICT PeerAuthentication missing")
check(peer["spec"]["selector"]["matchLabels"]["app"] == service, "PeerAuthentication selector mismatch")
for env_name in ["dev", "staging", "prod"]:
    overlay = yaml.safe_load((out / f"k8s/overlays/{env_name}/kustomization.yaml").read_text(encoding="utf-8"))
    check(overlay["namespace"] == env_name, f"{env_name} overlay namespace mismatch")
    check(overlay["images"][0]["name"] == image_repo, f"{env_name} overlay image repository mismatch")
    ns_doc = yaml.safe_load((out / f"k8s/overlays/{env_name}/namespace.yaml").read_text(encoding="utf-8"))
    labels = ns_doc["metadata"]["labels"]
    check(labels.get("istio.io/dataplane-mode") == "ambient", f"{env_name} namespace not ambient-enrolled")
    check(labels.get("istio.io/use-waypoint") == "waypoint", f"{env_name} namespace waypoint label missing")

# ArgoCD application
argo = yaml.safe_load((out / "gitops/application.yaml").read_text(encoding="utf-8"))
check(argo["kind"] == "Application" and argo["metadata"]["name"] == service, "ArgoCD Application name mismatch")
check(argo["spec"]["source"]["repoURL"] == repo_url, "ArgoCD repoURL mismatch")
check(argo["spec"]["source"]["path"] == f"k8s/overlays/{namespace}", "ArgoCD source path mismatch")
check(argo["spec"]["destination"]["namespace"] == namespace, "ArgoCD destination namespace mismatch")
check(argo["spec"]["syncPolicy"]["automated"]["selfHeal"] is True, "ArgoCD automated selfHeal missing")

if errors:
    print("\n".join(errors))
    sys.exit(1)
print("rendered ok")
PY
}

test_render_default_service() {
  new_case
  run_scaffold --out "$OUT_DIR" --skip-test
  local status=$?
  if [ "$status" -ne 0 ]; then diagnose; return 1; fi
  local result
  result="$(assert_rendered "$OUT_DIR" reviews library-team dev ghcr.io/gthinesh/micro-demo/reviews https://github.com/GThinesh/reviews.git)"
  local astatus=$?
  if [ "$astatus" -ne 0 ]; then
    echo "  rendered assertions failed: $result"
    diagnose
    return 1
  fi
  if contains "$(output)" "rendered 30 files" && contains "$(output)" "skipped Maven verification"; then
    return 0
  fi
  diagnose
  return 1
}

test_render_custom_parameters() {
  new_case
  run_scaffold --skip-test \
    --out "$OUT_DIR" \
    --service-name reviewsdemo \
    --owner platform-team \
    --system library-platform \
    --namespace staging \
    --image-repository localhost:5001/micro-demo/reviewsdemo \
    --repo-url https://github.com/GThinesh/reviewsdemo.git \
    --description "Reviews demo service"
  local status=$?
  if [ "$status" -ne 0 ]; then diagnose; return 1; fi
  local result
  result="$(assert_rendered "$OUT_DIR" reviewsdemo platform-team staging localhost:5001/micro-demo/reviewsdemo https://github.com/GThinesh/reviewsdemo.git)"
  local astatus=$?
  if [ "$astatus" -ne 0 ]; then
    echo "  rendered assertions failed: $result"
    diagnose
    return 1
  fi
  if grep -q "Reviews demo service" "$OUT_DIR/README.md" && grep -q "artifactId>reviewsdemo<" "$OUT_DIR/pom.xml"; then
    return 0
  fi
  diagnose
  return 1
}

test_refuses_overwrite_without_force() {
  new_case
  mkdir -p "$OUT_DIR"
  printf 'keep me\n' > "$OUT_DIR/existing.txt"
  run_scaffold --out "$OUT_DIR" --skip-test
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "already exists" && [ -f "$OUT_DIR/existing.txt" ]; then
    run_scaffold --out "$OUT_DIR" --skip-test --force
    local force_status=$?
    if [ "$force_status" -eq 0 ] && [ ! -f "$OUT_DIR/existing.txt" ] && [ -f "$OUT_DIR/pom.xml" ]; then
      return 0
    fi
  fi
  diagnose
  return 1
}

test_rejects_invalid_arguments() {
  new_case
  local ok=0
  run_scaffold --out "$OUT_DIR" --skip-test --service-name Reviews
  if [ $? -ne 0 ] && contains "$(output)" "service name must match"; then ok=$((ok + 1)); fi
  run_scaffold --out "$OUT_DIR" --skip-test --namespace qa
  if [ $? -ne 0 ] && contains "$(output)" "namespace must be dev, staging or prod"; then ok=$((ok + 1)); fi
  run_scaffold --out "$ROOT" --skip-test --force
  if [ $? -ne 0 ] && contains "$(output)" "protected output path"; then ok=$((ok + 1)); fi
  run_scaffold --out "$OUT_DIR" --skip-test --service-name "reviews-api"
  if [ $? -ne 0 ] && contains "$(output)" "service name must match"; then ok=$((ok + 1)); fi
  if [ "$ok" -eq 4 ] && [ ! -f "$ROOT/README.md.bak" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_missing_skeleton_fails_clearly() {
  new_case
  with_env "SCAFFOLDER_SKELETON=$CASE_DIR/missing" -- bash "$ROOT/scripts/scaffold-reviews.sh" --out "$OUT_DIR" --skip-test > "$OUT_FILE" 2>&1
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "skeleton directory not found"; then
    return 0
  fi
  diagnose
  return 1
}

test_generated_service_tests_pass() {
  new_case
  if ! command -v mvn >/dev/null 2>&1; then
    echo "  mvn not found on PATH; cannot verify generated service tests"
    return 1
  fi
  run_scaffold --out "$OUT_DIR"
  local status=$?
  if [ "$status" -ne 0 ] || ! contains "$(output)" "generated service tests passed"; then
    diagnose
    return 1
  fi
  local result
  result="$(python3 - "$OUT_DIR" <<'PY'
import pathlib
import sys
import xml.etree.ElementTree as ET

out = pathlib.Path(sys.argv[1])
reports = list((out / "target/surefire-reports").glob("TEST-*.xml"))
if not reports:
    print("no surefire reports")
    sys.exit(1)
tests = failures = errors = skipped = 0
for report in reports:
    root = ET.parse(report).getroot()
    tests += int(root.attrib.get("tests", 0))
    failures += int(root.attrib.get("failures", 0))
    errors += int(root.attrib.get("errors", 0))
    skipped += int(root.attrib.get("skipped", 0))
if tests < 9 or failures or errors or skipped:
    print(f"unexpected test results: tests={tests} failures={failures} errors={errors} skipped={skipped}")
    sys.exit(1)
jacoco = out / "target/site/jacoco/jacoco.xml"
if not jacoco.is_file():
    print("Jacoco report missing")
    sys.exit(1)
jroot = ET.parse(jacoco).getroot()
ratio = None
for counter in jroot.findall("counter"):
    if counter.attrib.get("type") == "LINE":
        covered = int(counter.attrib["covered"])
        missed = int(counter.attrib["missed"])
        ratio = covered / (covered + missed)
if ratio is None or ratio < 0.80:
    print(f"line coverage below 0.80: {ratio}")
    sys.exit(1)
print(f"tests={tests} line-coverage={ratio:.2%}")
PY
)"
  local vstatus=$?
  if [ "$vstatus" -eq 0 ] && contains "$result" "tests=9"; then
    return 0
  fi
  echo "  verification failed: $result"
  diagnose
  return 1
}

PASS=0
FAIL=0

run_test_case() {
  local name="$1" test_fn="$2"
  if "$test_fn"; then
    echo "PASS: $name"
    PASS=$((PASS + 1))
  else
    echo "FAIL: $name"
    FAIL=$((FAIL + 1))
  fi
}

run_test_case "Backstage Reviews Software Template and skeleton are valid" test_template_is_valid
run_test_case "local scaffolder renders the default Reviews service with all artifacts" test_render_default_service
run_test_case "local scaffolder renders custom parameters consistently" test_render_custom_parameters
run_test_case "scaffolder refuses non-empty output without --force" test_refuses_overwrite_without_force
run_test_case "scaffolder rejects invalid service names, namespaces and protected paths" test_rejects_invalid_arguments
run_test_case "scaffolder fails clearly when the skeleton is missing" test_missing_skeleton_fails_clearly
run_test_case "generated Reviews service passes Maven tests and JaCoCo >= 80%" test_generated_service_tests_pass

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
