#!/usr/bin/env bash
# Behavior and static-validation tests for the Backstage IDP (ticket 28).
# Runs without Node installs or a cluster: stubs node/npx/yarn/curl/mkdocs and
# validates the repository-owned config, catalog entities, TechDocs and manifests.
set -uo pipefail

ROOT="$(cd "$(dirname "$0")/.." && pwd)"
BS_ROOT="$ROOT/platform/backstage"
PY_DIR="$(dirname "$(command -v python3)")"
# Keep /usr/bin before PY_DIR: the WindowsApps python3 alias directory also
# contains a WSL bash.exe that would shadow the Git Bash used by the scripts.
SAFE_PATH="/usr/bin:/bin:$PY_DIR"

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

write_stub() {
  local dir="$1" tool="$2"
  cat > "$dir/$tool"
  chmod +x "$dir/$tool"
}

BASE_STUB_DIR="$(make_temp_dir)"

write_stub "$BASE_STUB_DIR" node <<'EOF'
#!/bin/sh
echo "node $*" >> "$STUB_STATE/calls.log"
case "$1" in
  -v|--version) printf '%s\n' "${STUB_NODE_VERSION:-v24.20.0}" ;;
esac
exit 0
EOF

write_stub "$BASE_STUB_DIR" npx <<'EOF'
#!/bin/sh
echo "npx $*" >> "$STUB_STATE/calls.log"
prev=""
app=""
for a in "$@"; do
  case "$prev" in --path) app="$a" ;; esac
  prev="$a"
done
case "$*" in
  *@backstage/create-app*)
    if [ -n "$app" ]; then
      mkdir -p "$app/packages/backend"
      printf '{"name":"app","private":true}\n' > "$app/package.json"
      printf '{"name":"backend","private":true}\n' > "$app/packages/backend/package.json"
    fi
    ;;
esac
exit 0
EOF

write_stub "$BASE_STUB_DIR" yarn <<'EOF'
#!/bin/sh
printf 'yarn %s | NODE_OPTIONS=%s | PWD=%s\n' "$*" "${NODE_OPTIONS:-}" "$(pwd)" >> "$STUB_STATE/calls.log"
exit "${STUB_YARN_EXIT:-0}"
EOF

write_stub "$BASE_STUB_DIR" curl <<'EOF'
#!/bin/sh
echo "curl $*" >> "$STUB_STATE/calls.log"
out=""
write_out=""
url=""
prev=""
for a in "$@"; do
  case "$prev" in
    -o) out="$a" ;;
    -w) write_out="$a" ;;
  esac
  case "$a" in
    http://*|https://*) url="$a" ;;
  esac
  prev="$a"
done
case "$url" in
  *"/api/catalog/entities"*)
    if [ "${STUB_CATALOG_API_FAIL:-0}" = 1 ]; then exit 22; fi
    if [ -n "$out" ] && [ "$out" != "/dev/null" ]; then
      cp "$STUB_CATALOG_FIXTURE" "$out" 2>/dev/null || printf '%s' "${STUB_CATALOG_JSON:-[]}" > "$out"
    fi
    ;;
  *)
    if [ "$write_out" = "%{http_code}" ]; then
      printf '%s' "${STUB_PORTAL_CODE:-200}"
    fi
    ;;
esac
exit 0
EOF

write_stub "$BASE_STUB_DIR" mkdocs <<'EOF'
#!/bin/sh
echo "mkdocs $* | PWD=$(pwd)" >> "$STUB_STATE/calls.log"
if [ ! -f mkdocs.yml ]; then
  echo "mkdocs stub: mkdocs.yml missing in $(pwd)" >&2
  exit 1
fi
site=""
prev=""
for a in "$@"; do
  case "$prev" in --site-dir) site="$a" ;; esac
  prev="$a"
done
if [ -n "$site" ]; then
  mkdir -p "$site"
  printf '<html><body>techdocs</body></html>\n' > "$site/index.html"
fi
exit 0
EOF

new_case() {
  STATE_DIR="$(make_temp_dir)"
  TEST_HOME="$(make_temp_dir)"
  OUT="$STATE_DIR/out.txt"
}

run_script() {
  local script="$1"
  shift
  local -a env_args=() script_args=()
  local arg
  for arg in "$@"; do
    case "$arg" in
      [A-Za-z_]*=*) env_args+=("$arg") ;;
      *) script_args+=("$arg") ;;
    esac
  done
  env PATH="$BASE_STUB_DIR:$SAFE_PATH" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    ${env_args[@]+"${env_args[@]}"} bash "$ROOT/scripts/$script" ${script_args[@]+"${script_args[@]}"} > "$OUT" 2>&1
}

run_script_with_path() {
  local path_value="$1" script="$2"
  shift 2
  local -a env_args=() script_args=()
  local arg
  for arg in "$@"; do
    case "$arg" in
      [A-Za-z_]*=*) env_args+=("$arg") ;;
      *) script_args+=("$arg") ;;
    esac
  done
  env PATH="$path_value" HOME="$TEST_HOME" STUB_STATE="$STATE_DIR" \
    ${env_args[@]+"${env_args[@]}"} bash "$ROOT/scripts/$script" ${script_args[@]+"${script_args[@]}"} > "$OUT" 2>&1
}

calls() {
  cat "$STATE_DIR/calls.log" 2>/dev/null || true
}

output() {
  cat "$OUT"
}

contains() {
  printf '%s\n' "$1" | grep -qF -- "$2"
}

diagnose() {
  echo "  output:"
  sed 's/^/    /' "$OUT"
  echo "  calls:"
  calls | sed 's/^/    /'
}

write_catalog_fixture() {
  local out="$1" drop="${2:-}"
  python3 - "$ROOT" "$out" "$drop" <<'PY'
import json
import pathlib
import re
import sys

root = pathlib.Path(sys.argv[1])
out = pathlib.Path(sys.argv[2])
drop = sys.argv[3]
entities = []
for path in sorted((root / "platform/backstage/catalog").rglob("catalog-info.yaml")):
    text = path.read_text(encoding="utf-8")
    kind = "Component" if "/components/" in path.as_posix() else "Resource"
    match = re.search(r"^metadata:\n(?:  .*\n)*?  name:\s*([a-z0-9-]+)", text, re.MULTILINE)
    name = match.group(1)
    if name == drop:
        continue
    entities.append({"kind": kind, "metadata": {"name": name, "namespace": "default"}})

template = (root / "platform/backstage/templates/reviews-service/template.yaml").read_text(encoding="utf-8")
match = re.search(r"^metadata:\n(?:  .*\n)*?  name:\s*([a-z0-9-]+)", template, re.MULTILINE)
if match.group(1) != drop:
    entities.append({"kind": "Template", "metadata": {"name": match.group(1), "namespace": "default"}})

out.write_text(json.dumps(entities), encoding="utf-8")
PY
}

# ---------------------------------------------------------------------------
# Static validation of config, catalog entities, TechDocs, template, manifests
# ---------------------------------------------------------------------------

test_static_config_and_catalog() {
  local result
  result="$(python3 - "$ROOT" <<'PY'
import pathlib
import sys
import yaml

root = pathlib.Path(sys.argv[1])
bs = root / "platform/backstage"
errors = []

def check(condition, message):
    if not condition:
        errors.append(message)

component_dirs = ["catalog", "search", "members", "circulation", "fines", "notifications",
                  "bff", "frontend", "kong", "keycloak", "redpanda", "observability",
                  "argocd", "backstage"]
resource_dirs = ["postgres", "redis", "meilisearch", "minio", "mailpit", "vault"]
groups = {"library-team", "platform-team"}

# Org / domain / system
org_docs = list(yaml.safe_load_all((bs / "catalog/org.yaml").read_text(encoding="utf-8")))
org_kinds = {d["kind"]: d for d in org_docs if d}
check("Domain" in org_kinds and org_kinds["Domain"]["metadata"]["name"] == "library", "Domain library missing")
check("System" in org_kinds and org_kinds["System"]["metadata"]["name"] == "library-platform", "System library-platform missing")
check(org_kinds.get("System", {}).get("spec", {}).get("domain") == "library", "System not in domain library")
for group in groups:
    check(any(d["kind"] == "Group" and d["metadata"]["name"] == group for d in org_docs if d), f"Group {group} missing")

def validate_entity(kind, name, dir_path, owner):
    info_path = dir_path / "catalog-info.yaml"
    check(info_path.is_file(), f"{kind} {name}: catalog-info.yaml missing")
    if not info_path.is_file():
        return
    data = yaml.safe_load(info_path.read_text(encoding="utf-8"))
    check(data.get("kind") == kind, f"{name}: kind is {data.get('kind')}")
    meta = data.get("metadata", {})
    spec = data.get("spec", {})
    check(meta.get("name") == name, f"{name}: metadata.name mismatch")
    annotations = meta.get("annotations", {})
    links = meta.get("links", [])
    check(annotations.get("backstage.io/techdocs-ref") == "dir:.", f"{name}: techdocs-ref dir:. missing")
    check(annotations.get("argocd/app-name") == name, f"{name}: argocd/app-name missing")
    check(annotations.get("grafana/dashboard-selector") == f'service="{name}"', f"{name}: grafana selector missing")
    grafana_links = [l for l in links if l.get("title") == "Grafana dashboard" and str(l.get("url", "")).startswith("http://localhost:3000")]
    argocd_links = [l for l in links if l.get("title") == "ArgoCD application" and l.get("url") == f"http://localhost:8080/applications/{name}"]
    check(len(grafana_links) == 1, f"{name}: Grafana dashboard link missing")
    check(len(argocd_links) == 1, f"{name}: ArgoCD application link missing")
    check(spec.get("owner") == owner, f"{name}: owner is {spec.get('owner')}")
    check(spec.get("system") == "library-platform", f"{name}: system is {spec.get('system')}")
    check(bool(spec.get("type")), f"{name}: type missing")
    if kind == "Component":
        check(bool(spec.get("lifecycle")), f"{name}: lifecycle missing")
    # TechDocs sources
    mkdocs = dir_path / "mkdocs.yml"
    docs = dir_path / "docs/index.md"
    check(mkdocs.is_file(), f"{name}: mkdocs.yml missing")
    check(docs.is_file() and docs.read_text(encoding="utf-8").strip(), f"{name}: docs/index.md missing/empty")
    if mkdocs.is_file():
        mk = yaml.safe_load(mkdocs.read_text(encoding="utf-8"))
        check("techdocs-core" in (mk.get("plugins") or []), f"{name}: techdocs-core plugin missing")
        check(mk.get("site_name"), f"{name}: mkdocs site_name missing")

for name in component_dirs:
    validate_entity("Component", name, bs / "catalog/components" / name, "library-team" if name in {
        "catalog", "search", "members", "circulation", "fines", "notifications", "bff", "frontend"} else "platform-team")
for name in resource_dirs:
    validate_entity("Resource", name, bs / "catalog/resources" / name, "platform-team")

# App config
config = yaml.safe_load((bs / "config/app-config.yaml").read_text(encoding="utf-8"))
check(config.get("app", {}).get("title") == "Library Developer Portal", "app title missing")
check(config.get("backend", {}).get("database", {}).get("client") == "better-sqlite3", "backend database not better-sqlite3")
check("guest" in config.get("auth", {}).get("providers", {}), "guest auth provider missing")
techdocs = config.get("techdocs", {})
check(techdocs.get("builder") == "local", "techdocs builder not local")
check(techdocs.get("generator", {}).get("runIn") == "local", "techdocs generator not local")
check(techdocs.get("publisher", {}).get("type") == "local", "techdocs publisher not local")
scaffolder = config.get("scaffolder", {})
check(isinstance(scaffolder, dict), "scaffolder section missing")
catalog = config.get("catalog", {})
rules = catalog.get("rules", [])
allowed = {r for rule in rules for r in rule.get("allow", [])}
for kind in ["Component", "Resource", "Domain", "System", "Group", "Template"]:
    check(kind in allowed, f"catalog rules do not allow {kind}")

locations = [l for l in catalog.get("locations", []) if l.get("type") == "file"]
targets = {l["target"] for l in locations}
expected_targets = {"../../catalog/org.yaml"}
for name in component_dirs:
    expected_targets.add(f"../../catalog/components/{name}/catalog-info.yaml")
for name in resource_dirs:
    expected_targets.add(f"../../catalog/resources/{name}/catalog-info.yaml")
expected_targets.add("../../templates/reviews-service/template.yaml")
check(targets == expected_targets, f"catalog locations mismatch: extra={sorted(targets - expected_targets)} missing={sorted(expected_targets - targets)}")
for target in targets:
    rel = target[6:] if target.startswith("../../") else target.lstrip("./")
    check((bs / rel).is_file(), f"catalog location target does not exist in repo: {target}")

template_location = [l for l in locations if l["target"] == "../../templates/reviews-service/template.yaml"]
if template_location:
    allow = [r for rule in template_location[0].get("rules", []) for r in rule.get("allow", [])]
    check(allow == ["Template"], "template location rules must allow Template")

# Template entity and skeleton consistency
template = yaml.safe_load((bs / "templates/reviews-service/template.yaml").read_text(encoding="utf-8"))
check(template.get("kind") == "Template", "template kind is not Template")
check(template.get("metadata", {}).get("name") == "reviews-service-template", "template metadata.name mismatch")
tpl_spec = template.get("spec", {})
check(tpl_spec.get("owner") == "platform-team", "template owner mismatch")
params = {}
for param_group in tpl_spec.get("parameters", []):
    for key, schema in param_group.get("properties", {}).items():
        params[key] = schema
for key in ["serviceName", "owner", "system", "description", "repoUrl", "gitRepoUrl",
            "namespace", "imageRepository", "issuer"]:
    check(key in params, f"template parameter {key} missing")
check(params.get("serviceName", {}).get("default") == "reviews", "serviceName default must be reviews")
check(params.get("namespace", {}).get("enum") == ["dev", "staging", "prod"], "namespace enum mismatch")
actions = [step.get("action") for step in tpl_spec.get("steps", [])]
for action in ["fetch:template", "publish:github", "catalog:register"]:
    check(action in actions, f"template step action {action} missing")
fetch = next((s for s in tpl_spec.get("steps", []) if s.get("action") == "fetch:template"), {})
check(fetch.get("input", {}).get("url") == "./skeleton", "fetch:template url must be ./skeleton")
check(fetch.get("input", {}).get("targetPath") == ".", "fetch:template targetPath must be .")
provided_values = set(fetch.get("input", {}).get("values", {}).keys())
used_values = set()
skeleton = bs / "templates/reviews-service/skeleton"
check(skeleton.is_dir(), "template skeleton directory missing")
import re
for path in skeleton.rglob("*"):
    if path.is_file():
        try:
            text = path.read_text(encoding="utf-8")
        except UnicodeDecodeError:
            continue
        used_values.update(re.findall(r"\$\{\{\s*values\.([A-Za-z0-9_]+)\s*\}\}", text))
missing_values = sorted(used_values - provided_values)
check(not missing_values, f"skeleton uses values not provided by template: {missing_values}")
check(set(params) >= provided_values, f"template passes values without parameter definitions: {sorted(provided_values - set(params))}")

# In-cluster optional manifests
k8s = bs / "k8s"
kust = yaml.safe_load((k8s / "kustomization.yaml").read_text(encoding="utf-8"))
check(set(kust.get("resources", [])) == {"namespace.yaml", "configmap.yaml", "deployment.yaml", "service.yaml"}, "k8s kustomization resources mismatch")
deployment = yaml.safe_load((k8s / "deployment.yaml").read_text(encoding="utf-8"))
container = deployment["spec"]["template"]["spec"]["containers"][0]
limits = container["resources"]["limits"]
requests = container["resources"]["requests"]
check(limits.get("memory") == "1Gi" and requests.get("memory") == "256Mi", "backstage deployment memory caps missing")
env = {e["name"]: e["value"] for e in container.get("env", []) if "value" in e}
check("--max-old-space-size=768" in env.get("NODE_OPTIONS", ""), "deployment NODE_OPTIONS heap cap missing")
cm = yaml.safe_load((k8s / "configmap.yaml").read_text(encoding="utf-8"))
inline = yaml.safe_load(cm["data"]["app-config.production.yaml"])
inline_targets = {l["target"] for l in inline["catalog"]["locations"] if l.get("type") == "file"}
check(inline_targets == expected_targets, "in-cluster configmap catalog locations out of sync with app-config.yaml")
service = yaml.safe_load((k8s / "service.yaml").read_text(encoding="utf-8"))
check(service["spec"]["ports"][0]["port"] == 7007, "backstage service port must be 7007")

if errors:
    print("\n".join(errors))
    sys.exit(1)
print("static ok")
PY
)"
  local status=$?
  if [ "$status" -eq 0 ] && contains "$result" "static ok"; then
    return 0
  fi
  echo "  static validation failed: $result"
  return 1
}

# ---------------------------------------------------------------------------
# Script behavior tests
# ---------------------------------------------------------------------------

test_sync_copies_catalog_and_templates() {
  new_case
  local app="$STATE_DIR/app"
  run_script backstage-sync.sh "BACKSTAGE_APP_DIR=$app"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "validated 22 catalog locations" \
    && contains "$(output)" "GITHUB_TOKEN not set" \
    && contains "$(output)" "synced config, catalog and templates" \
    && [ -f "$app/app-config.yaml" ] \
    && [ -f "$app/catalog/components/catalog/catalog-info.yaml" ] \
    && [ -f "$app/templates/reviews-service/template.yaml" ] \
    && [ ! -f "$app/app-config.local.yaml" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_sync_enables_github_when_token_set() {
  new_case
  local app="$STATE_DIR/app"
  run_script backstage-sync.sh "BACKSTAGE_APP_DIR=$app" "GITHUB_TOKEN=ghp_stub_token"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "GitHub integration enabled" \
    && [ -f "$app/app-config.local.yaml" ] \
    && grep -q "token: ghp_stub_token" "$app/app-config.local.yaml" \
    && grep -q "host: github.com" "$app/app-config.local.yaml"; then
    return 0
  fi
  diagnose
  return 1
}

test_install_creates_app_and_skips_yarn_when_requested() {
  new_case
  local app="$STATE_DIR/app"
  run_script backstage-install.sh --skip-install "BACKSTAGE_APP_DIR=$app"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(calls)" "npx --yes @backstage/create-app@latest --path app --skip-install" \
    && contains "$(output)" "skipped yarn install" \
    && [ -f "$app/app-config.yaml" ] \
    && [ -f "$app/package.json" ] \
    && [ -f "$app/packages/backend/package.json" ] \
    && [ -f "$app/catalog/components/frontend/catalog-info.yaml" ] \
    && ! contains "$(calls)" "yarn install"; then
    return 0
  fi
  diagnose
  return 1
}

test_install_runs_yarn_install_and_reuses_existing_app() {
  new_case
  local app="$STATE_DIR/app"
  mkdir -p "$app/packages/backend"
  printf '{"name":"app"}\n' > "$app/package.json"
  printf '{"name":"backend"}\n' > "$app/packages/backend/package.json"
  run_script backstage-install.sh "BACKSTAGE_APP_DIR=$app"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "already exists" \
    && ! contains "$(calls)" "@backstage/create-app" \
    && contains "$(calls)" "yarn install" \
    && contains "$(output)" "done" \
    && [ -f "$app/catalog/org.yaml" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_install_rejects_missing_node() {
  new_case
  local no_node="$STATE_DIR/no-node"
  mkdir -p "$no_node"
  write_stub "$no_node" yarn <<'EOF'
#!/bin/sh
exit 0
EOF
  run_script_with_path "$no_node:$SAFE_PATH" backstage-install.sh --skip-install "BACKSTAGE_APP_DIR=$STATE_DIR/app"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "node" && contains "$(output)" "not found"; then
    return 0
  fi
  diagnose
  return 1
}

test_install_rejects_old_node() {
  new_case
  local app="$STATE_DIR/app"
  run_script backstage-install.sh --skip-install "BACKSTAGE_APP_DIR=$app" "STUB_NODE_VERSION=v18.19.0"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "Node.js 20+ is required"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_starts_yarn_dev_with_capped_heap() {
  new_case
  local app="$STATE_DIR/app"
  mkdir -p "$app/packages/backend"
  printf '{"name":"app"}\n' > "$app/package.json"
  printf '{"name":"backend"}\n' > "$app/packages/backend/package.json"
  run_script backstage-up.sh "BACKSTAGE_APP_DIR=$app" "BACKSTAGE_NODE_HEAP_MB=1024"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "NODE_OPTIONS='--max-old-space-size=1024'" \
    && contains "$(calls)" "yarn dev | NODE_OPTIONS=--max-old-space-size=1024" \
    && contains "$(calls)" "$app" \
    && [ -f "$app/app-config.yaml" ] \
    && [ -f "$app/catalog/components/backstage/catalog-info.yaml" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_up_default_heap_is_2048() {
  new_case
  local app="$STATE_DIR/app"
  mkdir -p "$app/packages/backend"
  printf '{"name":"app"}\n' > "$app/package.json"
  printf '{"name":"backend"}\n' > "$app/packages/backend/package.json"
  run_script backstage-up.sh "BACKSTAGE_APP_DIR=$app"
  local status=$?
  if [ "$status" -eq 0 ] && contains "$(calls)" "yarn dev | NODE_OPTIONS=--max-old-space-size=2048"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_requires_installed_app() {
  new_case
  local app="$STATE_DIR/app"
  run_script backstage-up.sh "BACKSTAGE_APP_DIR=$app"
  local status=$?
  if [ "$status" -ne 0 ] \
    && contains "$(output)" "not installed" \
    && contains "$(output)" "backstage-install.sh" \
    && ! contains "$(calls)" "yarn dev"; then
    return 0
  fi
  diagnose
  return 1
}

test_up_rejects_invalid_heap() {
  new_case
  run_script backstage-up.sh --heap-mb nope "BACKSTAGE_APP_DIR=$STATE_DIR/app"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "heap size must be a number"; then
    return 0
  fi
  diagnose
  return 1
}

test_status_reports_all_entities() {
  new_case
  write_catalog_fixture "$STATE_DIR/catalog.json"
  run_script backstage-status.sh "STUB_CATALOG_FIXTURE=$STATE_DIR/catalog.json"
  local status=$?
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "catalog lists 21 expected entities (21 returned)" \
    && contains "$(output)" "portal reachable" \
    && contains "$(calls)" "http://localhost:7007/api/catalog/entities" \
    && contains "$(calls)" "http://localhost:3000"; then
    return 0
  fi
  diagnose
  return 1
}

test_status_fails_when_entity_missing() {
  new_case
  write_catalog_fixture "$STATE_DIR/catalog-missing.json" postgres
  run_script backstage-status.sh "STUB_CATALOG_FIXTURE=$STATE_DIR/catalog-missing.json"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "missing catalog entities" && contains "$(output)" "resource:postgres"; then
    return 0
  fi
  diagnose
  return 1
}

test_status_fails_when_portal_unreachable() {
  new_case
  write_catalog_fixture "$STATE_DIR/catalog.json"
  run_script backstage-status.sh "STUB_PORTAL_CODE=503" "STUB_CATALOG_FIXTURE=$STATE_DIR/catalog.json"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "portal not reachable" && contains "$(output)" "503"; then
    return 0
  fi
  diagnose
  return 1
}

test_status_fails_when_catalog_api_unavailable() {
  new_case
  run_script backstage-status.sh "STUB_CATALOG_API_FAIL=1"
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "catalog API unavailable"; then
    return 0
  fi
  diagnose
  return 1
}

test_techdocs_builds_every_entity() {
  new_case
  run_script backstage-techdocs-build.sh
  local status=$?
  local builds
  builds="$(grep -c '^mkdocs build' "$STATE_DIR/calls.log" 2>/dev/null || true)"
  if [ "$status" -eq 0 ] \
    && contains "$(output)" "rendered TechDocs for 20 entities" \
    && [ "$builds" = "20" ]; then
    return 0
  fi
  diagnose
  return 1
}

test_techdocs_requires_mkdocs() {
  new_case
  run_script_with_path "/usr/bin:/bin" backstage-techdocs-build.sh
  local status=$?
  if [ "$status" -ne 0 ] && contains "$(output)" "mkdocs not found" && contains "$(output)" "mkdocs-techdocs-core"; then
    return 0
  fi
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

run_test_case "static config, catalog entities, TechDocs, template and manifests are valid" test_static_config_and_catalog
run_test_case "sync copies config/catalog/templates and validates catalog locations" test_sync_copies_catalog_and_templates
run_test_case "sync enables GitHub integration when GITHUB_TOKEN is set" test_sync_enables_github_when_token_set
run_test_case "install creates app with create-app and skips yarn with --skip-install" test_install_creates_app_and_skips_yarn_when_requested
run_test_case "install reuses existing app and runs yarn install" test_install_runs_yarn_install_and_reuses_existing_app
run_test_case "install rejects missing node" test_install_rejects_missing_node
run_test_case "install rejects old node" test_install_rejects_old_node
run_test_case "up starts yarn dev with capped Node heap" test_up_starts_yarn_dev_with_capped_heap
run_test_case "up defaults to a 2048 MiB Node heap" test_up_default_heap_is_2048
run_test_case "up requires an installed app" test_up_requires_installed_app
run_test_case "up rejects invalid heap sizes" test_up_rejects_invalid_heap
run_test_case "status reports portal reachable and all catalog entities" test_status_reports_all_entities
run_test_case "status fails when a catalog entity is missing" test_status_fails_when_entity_missing
run_test_case "status fails when portal is unreachable" test_status_fails_when_portal_unreachable
run_test_case "status fails when catalog API is unavailable" test_status_fails_when_catalog_api_unavailable
run_test_case "techdocs builds every entity mkdocs site" test_techdocs_builds_every_entity
run_test_case "techdocs build fails clearly when mkdocs is missing" test_techdocs_requires_mkdocs

echo
echo "$PASS passed, $FAIL failed"
[ "$FAIL" -eq 0 ]
