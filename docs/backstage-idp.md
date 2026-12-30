# Backstage Internal Developer Portal

This repository ships a minimal [Backstage](https://backstage.io/) configuration with the **Catalog**, **Scaffolder** and **TechDocs** plugins. By default the portal runs as a memory-capped **host Node process** on Windows/Git Bash, staying outside the 10 GB Podman/WSL machine budget. An optional, memory-capped in-cluster manifest is also provided.

Artifacts live under `platform/backstage/`:

| Path | Purpose |
|---|---|
| `platform/backstage/config/app-config.yaml` | Minimal Backstage config for Catalog, Scaffolder and TechDocs; catalog locations for every repository entity |
| `platform/backstage/config/app-config.production.yaml` | Optional in-cluster config overrides |
| `platform/backstage/catalog/org.yaml` | Domain `library`, System `library-platform`, Groups `library-team` and `platform-team` |
| `platform/backstage/catalog/components/<name>/` | Catalog entity + TechDocs (`mkdocs.yml`, `docs/index.md`) for 8 services/frontend and 6 platform components |
| `platform/backstage/catalog/resources/<name>/` | Catalog entity + TechDocs for 6 platform data stores/infrastructure resources |
| `platform/backstage/templates/reviews-service/` | Golden-path Software Template (`template.yaml`) + Spring Boot skeleton (see [golden-path-scaffolder.md](golden-path-scaffolder.md)) |
| `platform/backstage/k8s/` | Optional memory-capped in-cluster Deployment/ConfigMap/Service (`kubectl apply -k platform/backstage/k8s`) |
| `scripts/backstage-sync.sh` | Copies config/catalog/templates into the generated app dir and validates every catalog location |
| `scripts/backstage-install.sh` | Creates the Backstage app with `@backstage/create-app` (if missing), syncs, and installs dependencies with yarn |
| `scripts/backstage-up.sh` | Starts Backstage on the host Node process with a capped heap (`NODE_OPTIONS=--max-old-space-size=2048` by default) |
| `scripts/backstage-status.sh` | Proves the portal is reachable and the catalog API returns every expected component/resource/template |
| `scripts/backstage-techdocs-build.sh` | Renders every entity's TechDocs with MkDocs locally |
| `tests/backstage_test.sh` | Static validation + stubbed script behavior tests (no Node install or cluster needed) |

## Catalog contents

Ingested from the repository on every start (never hand-maintained in the portal):

- **Components (14):** domain services `catalog`, `search`, `members`, `circulation`, `fines`, `notifications`, `bff` and `frontend` (owned by `library-team`); platform components `kong`, `keycloak`, `redpanda`, `observability`, `argocd` and `backstage` (owned by `platform-team`).
- **Resources (6):** `postgres`, `redis`, `meilisearch`, `minio`, `mailpit`, `vault`.
- **Org:** Domain `library`, System `library-platform`, Groups `library-team` and `platform-team`.

Every Component and Resource carries:

- `owner`, `lifecycle` (for Components), `system: library-platform`, `type`, `tags` and `dependsOn`
- `backstage.io/techdocs-ref: dir:.` with an adjacent `mkdocs.yml` (techdocs-core plugin) and `docs/index.md`
- `argocd/app-name`, `argocd/namespace` annotations plus an **ArgoCD application** link (`http://localhost:8080/applications/<name>`)
- `grafana/dashboard-selector` / `grafana/alert-label-selector` annotations plus a **Grafana dashboard** link (`http://localhost:3000/d/micro-demo-services?var-service=<name>`)
- Service-specific links where applicable (OpenAPI docs, readiness probes, SPA URL, OIDC discovery, Mailpit UI)

Ports follow the local demo conventions: Backstage `3000`/`7007`, Kong `8000`, Grafana `3000` (port-forward), ArgoCD `8080` (port-forward). If a later layer exposes different ports or dashboard/app names, update the entity links and annotations in `platform/backstage/catalog/`.

## Run the portal (host process, outside WSL cap)

Prerequisites on the Windows host (`PATH`):

- Node.js 20+ and Yarn (`corepack enable` or `npm install -g yarn`)
- Python 3 (scripts use PyYAML if available; a fallback parser handles location checks)
- Optional: `python3 -m pip install mkdocs-techdocs-core` for TechDocs rendering
- Optional: `GITHUB_TOKEN` (repo + packages scope) only for the template `publish:github` step

```bash
# 1. Create the Backstage app under platform/backstage/app, sync catalog/templates,
#    and yarn install (first run downloads the Backstage app dependencies).
bash scripts/backstage-install.sh

# 2. Start the host Node process (frontend :3000, backend :7007).
#    NODE_OPTIONS defaults to --max-old-space-size=2048 (override with --heap-mb N
#    or BACKSTAGE_NODE_HEAP_MB).
bash scripts/backstage-up.sh
# or background it:
bash scripts/backstage-up.sh --detach

# 3. Verify the portal is reachable and the catalog lists all entities + template.
bash scripts/backstage-status.sh

# 4. Optional: render TechDocs for every entity with MkDocs.
bash scripts/backstage-techdocs-build.sh
```

Then open `http://localhost:3000`. The catalog page is mounted at `/` and lists all 20 components/resources plus the Reviews Software Template. Catalog backend API: `http://localhost:7007/api/catalog/entities`.

`scripts/backstage-sync.sh` is run by install and every start: it copies `platform/backstage/config/app-config*.yaml`, `catalog/` and `templates/` into `platform/backstage/app/`, validates that all 22 file locations resolve, and only writes `app-config.local.yaml` with the GitHub integration when `GITHUB_TOKEN` is set.

### Memory notes

- Host process default Node heap cap: **2048 MiB** (`--max-old-space-size=2048`), configurable via `--heap-mb` or `BACKSTAGE_NODE_HEAP_MB`.
- Backend uses in-memory SQLite (`better-sqlite3`), so there is no database container or persistent volume for the portal.
- This process runs on Windows, outside the 10 GB `.wslconfig` Podman machine cap.
- Optional in-cluster manifests (`platform/backstage/k8s/`) request 256 MiB / limit 1 GiB with heap 768 MiB, suitable as a togglable IDP layer when the host process is not used.

### Optional in-cluster deployment (IDP layer)

```bash
# Build the Backstage image from the generated app (uses the app's own Dockerfile):
cd platform/backstage/app
podman build -t localhost:5001/micro-demo/backstage:idp -f packages/backend/Dockerfile .
podman push --tls-verify=false localhost:5001/micro-demo/backstage:idp
cd ../../..
kubectl apply -k platform/backstage/k8s
kubectl -n backstage port-forward svc/backstage 7007:7007
```

The pod manifest sets `NODE_OPTIONS=--max-old-space-size=768`, mounts the production config from `configmap.yaml` and uses an `emptyDir` for SQLite. It expects the built app image to contain the synced `catalog/` and `templates/` copies so the `../../catalog/...` locations resolve.

## TechDocs

Each entity's directory contains `mkdocs.yml` (with the `techdocs-core` plugin) and `docs/index.md`. Backstage config sets `techdocs.builder: local`, `generator.runIn: local` and `publisher.type: local`, so the backend generates TechDocs on demand from the entity location; the documented requirement is `python3 -m pip install mkdocs-techdocs-core` on the host.

`bash scripts/backstage-techdocs-build.sh` iterates every entity and runs `mkdocs build --strict` to prove each site has an `index.html`. `make backstage-techdocs` can wrap this script.

## Suggested shared Makefile targets

Add to `Makefile` (`.PHONY` + help text):

```make
backstage-install:   @bash scripts/backstage-install.sh
backstage-up:        @bash scripts/backstage-up.sh
backstage-detach:    @bash scripts/backstage-up.sh --detach
backstage-status:    @bash scripts/backstage-status.sh
backstage-techdocs:  @bash scripts/backstage-techdocs-build.sh
test-backstage:      @bash tests/backstage_test.sh
test-scaffolder:     @bash tests/scaffolder_test.sh
scaffold-reviews:    @bash scripts/scaffold-reviews.sh
```

Suggested README additions: a short **Backstage IDP** section linking this document and `docs/golden-path-scaffolder.md`, the portal URL `http://localhost:3000`, and the `make backstage-*` / `make test-backstage` commands. The IDP layer is an optional profile toggle per ticket 22 (`platform/backstage/k8s` as the in-cluster component).

## Verification status

- `bash tests/backstage_test.sh`: **17/17 pass** — validates every catalog entity (owner/lifecycle/system/type/TechDocs/Grafana/ArgoCD), org/domain/system, app-config catalog locations and rules, template definition and skeleton value coverage, optional in-cluster manifests, and stubbed behavior of sync/install/up/status/techdocs scripts.
- Static YAML for all 20 catalog entities parses cleanly; all 20 TechDocs source pairs exist and were exercised through a stubbed `mkdocs` run (20 builds, each producing `index.html`).
- **Not run live in this worker**: `@backstage/create-app` / `yarn install` (large network install), starting the real Backstage portal, live TechDocs rendering with real MkDocs, and live ArgoCD/Grafana URLs. To verify live: run `bash scripts/backstage-install.sh`, `bash scripts/backstage-up.sh --detach`, `bash scripts/backstage-status.sh`, then open `http://localhost:3000/catalog`; install `mkdocs-techdocs-core` and run `bash scripts/backstage-techdocs-build.sh` for real TechDocs. Catalog links assume default port-forwards (Grafana `:3000`, ArgoCD `:8080`); align them with tickets 21/22 if their ports/app names differ.
- `platform/backstage/k8s` was statically validated, not applied to the cluster (no cluster-mutating commands were run).
