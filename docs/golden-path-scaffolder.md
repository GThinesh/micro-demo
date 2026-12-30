# Golden Path: Scaffold the Reviews Service

Self-service service creation is provided by the Backstage Software Template `reviews-service-template` under `platform/backstage/templates/reviews-service/`. It scaffolds a production-shaped Spring Boot 4 / Java 25 **Reviews** service and can be rendered either through Backstage Scaffolder (publishing a repository/PR and registering the catalog entity) or locally with `scripts/scaffold-reviews.sh`.

## Template artifacts

| Path | Purpose |
|---|---|
| `platform/backstage/templates/reviews-service/template.yaml` | Backstage Template with parameters and steps |
| `platform/backstage/templates/reviews-service/skeleton/` | Skeleton rendered by `fetch:template` (same tree used by the local renderer) |
| `scripts/scaffold-reviews.sh` | Local renders skeleton into a target directory and runs Maven tests |
| `scripts/scaffold-render.py` | Stdlib-only renderer for `${{ values.* }}` and `{% raw %}` blocks |
| `tests/scaffolder_test.sh` | Template static validation, render assertions and generated service test/coverage run |

### Parameters

| Parameter | Default | Notes |
|---|---|---|
| `serviceName` | `reviews` | Lowercase identifier (`^[a-z][a-z0-9]*$`) used in catalog, ArgoCD, image and K8s names |
| `owner` | `library-team` | Backstage Group owning the component |
| `system` | `library-platform` | Backstage System |
| `description` | `Book reviews service for the library platform` | Catalog/README description |
| `repoUrl` | `github.com?owner=GThinesh&repo=reviews` | `RepoUrlPicker` input for `publish:github` |
| `gitRepoUrl` | `https://github.com/GThinesh/reviews.git` | Clone URL embedded in `gitops/application.yaml` |
| `namespace` | `dev` (`dev`/`staging`/`prod`) | ArgoCD destination namespace and overlay path |
| `imageRepository` | `ghcr.io/gthinesh/micro-demo/reviews` | Image repository used by Kustomize overlays |
| `issuer` | `http://localhost:8000/auth/realms/library` | OIDC issuer validated by the service |

### Steps

1. `fetch:template` renders `./skeleton` into the workspace root with the parameter values.
2. `publish:github` creates the repository/pull request (requires a GitHub integration token in `app-config.local.yaml`; `scripts/backstage-sync.sh` writes it when `GITHUB_TOKEN` is exported).
3. `catalog:register` registers `catalog-info.yaml` from the published repo contents.
4. `debug:log` reports the ArgoCD Application manifest path (`gitops/application.yaml`).

### Generated service contents

- **Spring Boot 4.2.1 / Java 25 skeleton** (`com.microdemo.reviews`): `ReviewsApplication`, `ReviewController` (`/api/<serviceName>/reviews`), `ReviewService`, validation, `SecurityConfig` (public GET + actuator/OpenAPI, authenticated POST via Keycloak JWT), `application.yml` with actuator health probes, Prometheus endpoint, OTLP tracing/metrics defaults and ECS structured JSON logs.
- **Tests:** `ReviewServiceTest` (unit) and `ReviewsApplicationTest` (MockMvc + security test), with a JaCoCo line-coverage gate of 80% in `pom.xml`.
- **Container:** `Dockerfile` (`eclipse-temurin:25-jre-noble`, `-XX:MaxRAMPercentage=70`).
- **CI:** `.github/workflows/ci.yml` — Maven verify, Trivy scan (CRITICAL/HIGH fail), Syft SBOM via `anchore/sbom-action`, cosign key-based signing, GHCR push. GitHub Actions `${{ ... }}` expressions are wrapped in `{% raw %}` blocks so Backstage/Nunjitsu leaves them intact; the local renderer restores them verbatim.
- **Observability defaults:** `spring-boot-starter-opentelemetry`, `micrometer-registry-prometheus`, OTLP endpoints for traces/metrics, ECS JSON logs, Grafana RED dashboard starter at `observability/dashboard.json`.
- **Mesh enrollment:** namespace manifests label `istio.io/dataplane-mode: ambient` and `istio.io/use-waypoint: waypoint`; `PeerAuthentication` with `mtls.mode: STRICT` selecting `app: <serviceName>`.
- **GitOps:** `k8s/base` (Deployment with 128Mi/384Mi memory request/limit and health probes, Service, ServiceAccount, PeerAuthentication) + `k8s/overlays/{dev,staging,prod}` (namespace, image rewrite, prod replicas 2) and `gitops/application.yaml` (ArgoCD Application, automated prune/selfHeal).
- **Catalog + TechDocs:** `catalog-info.yaml` with owner/lifecycle/system, TechDocs `dir:.`, ArgoCD/Grafana annotations and Grafana/ArgoCD/OpenAPI links; `mkdocs.yml` + `docs/index.md` + `README.md`.

## Use via Backstage (portal flow)

1. Start the portal (`bash scripts/backstage-install.sh` then `bash scripts/backstage-up.sh`); set `GITHUB_TOKEN` so `publish:github` works.
2. Open `http://localhost:3000/create`, choose **Golden Path — Spring Boot Reviews Service**, accept or adjust parameters, and click **Create**.
3. The task renders the skeleton, publishes `GThinesh/reviews` (or the chosen repo) and registers the catalog entity; the task output links to the repository, catalog entity and ArgoCD application.
4. In the new repository: run the generated CI pipeline (JDK 25 Maven verify, Trivy, Syft SBOM, cosign, GHCR push). Apply `gitops/application.yaml` in ArgoCD so `k8s/overlays/<namespace>` syncs into `<namespace>`.
5. Confirm: generated tests pass, pipeline produces a scanned/SBOM'd/signed image, ArgoCD shows Synced/Healthy, the workload has STRICT mTLS, and the catalog entry + TechDocs appear in Backstage.

## Local equivalent (no GitHub token required)

```bash
# Render into services/reviews (default), run Maven tests + JaCoCo >= 80% gate
bash scripts/scaffold-reviews.sh

# Static render only to a temp dir
bash scripts/scaffold-reviews.sh --out /tmp/reviews --skip-test

# Override parameters
bash scripts/scaffold-reviews.sh --out /tmp/reviews \
  --service-name reviews --owner library-team --namespace dev \
  --image-repository localhost:5001/micro-demo/reviews \
  --repo-url https://github.com/GThinesh/reviews.git

# Then build the jar and optionally build the image
mvn -B -f services/reviews/pom.xml package
podman build -t localhost:5001/micro-demo/reviews:latest services/reviews
```

Notes:

- `services/reviews` is generated standalone (its own `spring-boot-starter-parent` 4.2.1 parent). It is not added to `services/pom.xml`; run it with `mvn -f services/reviews/pom.xml ...` or add it as a module yourself if you prefer the monorepo reactor.
- For deploying on the local kind cluster, set `--image-repository localhost:5001/micro-demo/reviews` so the overlay points at the local registry, or change `k8s/overlays/dev/kustomization.yaml` `images[].newName`.
- `--force` is required to overwrite a non-empty output directory; protected repository paths (root, `services`, `platform`, `scripts`, etc.) are refused.

## Guided tour section (for the tour document, ticket 30)

> **Golden path: self-service Reviews service**
>
> 1. Open the Backstage portal (`http://localhost:3000`), go to **Create**, and select **Golden Path — Spring Boot Reviews Service**.
> 2. Keep the defaults (`reviews`, owner `library-team`, system `library-platform`, namespace `dev`) and run the template. Evidence: the task page links to the newly published repository/PR and the registered catalog entity; the generated repo contains `pom.xml`, `Dockerfile`, `.github/workflows/ci.yml`, `k8s/`, `gitops/application.yaml`, `catalog-info.yaml` and `docs/`.
> 3. Watch the generated pipeline: `mvn -B verify` passes tests with the JaCoCo 80% gate, Trivy scans the image, Syft emits an SPDX SBOM, cosign signs the image and it is pushed to GHCR. Evidence: GitHub Actions run logs, SBOM artifact, `cosign verify` output.
> 4. Apply `gitops/application.yaml` (or let the ArgoCD app-of-apps pick it up). Evidence: `kubectl -n argocd get application reviews` shows Synced/Healthy and `kubectl -n dev get deploy,svc reviews` shows the running workload.
> 5. Prove mesh enrollment: the namespace has `istio.io/dataplane-mode: ambient`, the deployment is targeted by `PeerAuthentication` with `STRICT` mTLS, and a non-mesh pod is denied while mesh callers succeed.
> 6. Return to the Backstage catalog: the `reviews` Component appears with owner, lifecycle, system, Grafana and ArgoCD links, and its TechDocs render from `docs/index.md`.
>
> Offline/local equivalent: `bash scripts/scaffold-reviews.sh` (renders `services/reviews`, runs the same tests and JaCoCo gate) followed by the build/ArgoCD steps above. Verification commands: `bash scripts/backstage-status.sh` and `bash tests/scaffolder_test.sh`.

## Suggested shared Makefile / README integration

```make
scaffold-reviews:   @bash scripts/scaffold-reviews.sh
test-scaffolder:    @bash tests/scaffolder_test.sh
```

In `README.md`, link this document under a **Golden path** heading and mention `make scaffold-reviews` / `make test-scaffolder` alongside the Backstage IDP section. In the guided tour (ticket 30), include the **Golden path** section above.

## Verification status

- `bash tests/scaffolder_test.sh`: **7/7 pass**.
  - Template and skeleton statically validated (`kind: Template`, parameters/defaults/enum, `fetch:template` / `publish:github` / `catalog:register`, value coverage, balanced raw blocks, required files).
  - Local renderer verified for default and custom parameters (default 30 files rendered, placeholders and raw blocks fully processed, YAML/JSON/XML parsed and asserted: catalog-info, ArgoCD Application, STRICT mTLS, ambient namespace labels, overlays dev/staging/prod, CI Trivy/Syft/cosign/GHCR, Dockerfile, observability defaults, TechDocs).
  - Generated service **Maven tests pass**: 9 tests (4 unit + 5 Spring/MockMvc), 0 failures/errors, JaCoCo line coverage gate ≥ 80% enforced and met.
- **Not executed in this worker**: publishing to GitHub via Backstage (`publish:github` needs `GITHUB_TOKEN` and the installed Backstage app), running the generated GitHub Actions workflow (Trivy/Syft/cosign/GHCR push), applying `gitops/application.yaml` to ArgoCD, mTLS proof on the generated workload, and live Backstage catalog/TechDocs render. These require the shared Backstage install and cluster/GitHub access; the local render and Maven test suite are the verified seam here.
