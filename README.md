# micro-demo — Library Microservices Showcase

A local-first teaching demo of microservices architecture on a library domain. Every concept is shown through something observable: a trace, a dashboard panel, a killed pod, a canary rollout, a rejected image.

The full design lives in [the spec](.scratch/library-microservices-demo/spec.md), with the work broken into tickets under [`.scratch/library-microservices-demo/issues/`](.scratch/library-microservices-demo/issues/). A seed architecture summary is in [docs/architecture.md](docs/architecture.md).

## Toolchain

`make doctor` verifies the required tools are installed and resolvable on `PATH`:

| Tool | Purpose |
|---|---|
| Temurin JDK 25 | Java 25 LTS runtime for Spring Boot 4.2.1 services |
| kubectl, helm, kind | Kubernetes cluster, packaging, local kind cluster |
| istioctl | Istio ambient mesh installation and inspection |
| argocd | ArgoCD CLI (GitOps) |
| k6 | Load testing for HPA and canary scenarios |
| sops, age | Encrypted bootstrap secrets in Git |
| cosign, syft, trivy | Image signing, SBOM, vulnerability scanning |
| GNU make | Entry point for make targets (`make doctor`, `make up`, `make smoke`, `make down` today; `make deploy` and scenario targets as later tickets land) |

Run `make test-doctor` to exercise the doctor script's behavior tests.

## WSL memory sizing

The platform runs in kind inside WSL Ubuntu on Podman. The host has ~16 GB RAM, so WSL is sized to 10 GB and the remainder is left to Windows:

```ini
# %USERPROFILE%\.wslconfig
[wsl2]
networkingMode=mirrored
dnsTunneling=true
processors=4
memory=10GB
swap=4GB

[experimental]
autoMemoryReclaim=dropcache
```

After changing `.wslconfig`, run `wsl --shutdown` and confirm:

```bash
wsl -d Ubuntu -- free -h   # Mem total should be ~9.7 GiB
```

If the host has less than 16 GB, pick the largest value that still leaves at least 4 GB for Windows.

## Quickstart

Run make targets from Git Bash. Verify the toolchain:

```bash
make doctor
make test-doctor
```

Platform bring-up runs kind inside WSL Ubuntu with Podman. One-time WSL packages (enter your Ubuntu password when prompted in a WSL terminal or via `wsl -d Ubuntu -- ...`):

```bash
sudo apt-get update
sudo apt-get install -y podman uidmap slirp4netns fuse-overlayfs git tar gzip ca-certificates
```

Then:

```bash
make up      # kind cluster, local registry on 127.0.0.1:5001, dev/staging/prod namespaces, Istio ambient mesh + waypoint, Kong (DB-less)
make smoke   # checks namespaces, Istio ambient/waypoint, Kong probe route (http://localhost:8000/probe), registry push + in-cluster pull
make down    # removes the cluster and local registry
```

`make up` installs `kind`, `kubectl` and `istioctl` 1.32.2 into WSL's `~/.local/bin` if they are missing. It installs Istio in ambient mode with the Gateway API v1.7.0 CRDs, enrolls `dev` and `kong` in the mesh, creates the `dev` waypoint and applies STRICT mTLS in `dev`. Kong exposes the probe route on the host at `http://localhost:8000/probe`. The local registry listens on `127.0.0.1:5001` and is mirrored inside the cluster for `localhost:5001` image references. More targets arrive with later tickets.

For catalog tests, install Maven and JDK 25 in WSL too (Testcontainers runs against the rootless Podman socket):

```bash
sudo apt-get install -y openjdk-25-jdk maven
systemctl --user enable --now podman.socket
```

## Catalog slice

```bash
make build          # package the catalog jar (Java 25) and build the SPA (pnpm)
make deploy         # build images, push to the local registry, roll Postgres + catalog + frontend + Kong routes into dev
make test-catalog   # unit + Testcontainers integration tests (run in WSL)
make test-e2e       # Playwright journeys against the deployed platform
make test-mesh      # prove ambient STRICT mTLS: non-mesh pod denied, mesh pod allowed, identity/metrics
```

Host URLs through Kong:

| URL | What |
|---|---|
| `http://localhost:8000/` | React SPA: catalog browse, book detail, OIDC sign-in and librarian book creation |
| `http://localhost:8000/api/catalog/books` | Catalog REST API (public reads; writes need a librarian/admin bearer token) |
| `http://localhost:8000/api/catalog/v3/api-docs` | OpenAPI 3.1 document |
| `http://localhost:8000/api/catalog/swagger-ui/index.html` | Swagger UI |
| `http://localhost:8000/api/catalog/actuator/health/readiness` | Readiness probe |
| `http://localhost:8000/auth/realms/library/.well-known/openid-configuration` | Keycloak OIDC discovery for the `library` realm |

The Catalog service owns books and copies in the `catalog` database on the in-cluster PostgreSQL StatefulSet; Flyway migrations create the schema and seed four sample books with copies. New books get 3 default copies (`catalog.default-copies`), and ISBNs are checksum-validated (ISBN-10 or ISBN-13). `make test-catalog` enforces JaCoCo line coverage of at least 80%. Dev database credentials are generated on first deploy and stored as Kubernetes Secrets, never committed; later tickets replace them with Vault-issued dynamic credentials and SOPS-encrypted bootstrap secrets.

## Identity: Keycloak, OIDC and role checks

`make deploy` also rolls Keycloak 26 into `dev` (its own `keycloak` database/role on the shared PostgreSQL, credentials generated on first deploy in the `keycloak-db` Secret). The `library` realm is versioned at [`platform/keycloak/realm.json`](platform/keycloak/realm.json) and imported on first startup (`--import-realm`): realm roles `member`, `librarian`, `admin`, a public PKCE SPA client `library-spa`, and clearly-labeled **dev-only** demo users. Never reuse these credentials anywhere real:

| User | Password | Realm role |
|---|---|---|
| `member1` | `member-demo-pass` | `member` |
| `librarian1` | `librarian-demo-pass` | `librarian` |
| `admin1` | `admin-demo-pass` | `admin` |

Keycloak is proxied through Kong under `/auth` (`KC_HTTP_RELATIVE_PATH=/auth`, `KC_HOSTNAME=http://localhost:8000/auth`), so the browser and Playwright reach it on the existing port 8000; pods fetch JWKS over the in-cluster service `keycloak.dev.svc.cluster.local:8080`. The dev `library-spa` client also enables the password grant so local scripts and curl checks can mint test tokens; the SPA itself uses Authorization Code + PKCE, and a real environment should disable direct access grants.

- **Kong (edge):** OSS Kong validates JWTs declaratively with the bundled `jwt` plugin on the catalog write route (`POST`/`PUT`/`PATCH`/`DELETE` under `/api/catalog`). `make deploy` reads the realm's live JWKS via the Kubernetes service proxy, converts the RS256 signing key to PEM (`scripts/jwks-public-key.py`), and renders `platform/kong.yaml` (`scripts/render-kong-config.py`) before restarting Kong. `platform/kong.yaml` carries an inert placeholder public key so `make up` keeps working before Keycloak is deployed. No token, malformed token, bad signature or expired token gets 401 at Kong; `/probe`, `/auth`, the SPA and catalog GETs stay public.
- **Catalog (defense in depth):** Catalog is an OAuth2 resource server and validates every bearer token independently against the Keycloak JWKS (`CATALOG_JWK_SET_URI` in `services/catalog/k8s/catalog.yaml`). `realm_access.roles` maps to `ROLE_*` authorities: reads remain public, while writes require `librarian` or `admin` (a valid `member` token yields 403; missing/bad/expired tokens yield 401).
- **SPA:** `oidc-client-ts` performs Authorization Code + PKCE (`S256`, redirect `/callback`) against `library-spa`; the header shows the signed-in username and role with Sign in / Sign out controls. A signed-in librarian or admin sees the "Add a book" form on the catalog page.
- **Tests:** Catalog integration tests sign their own RS256 JWTs with an ephemeral test key and serve a local JWKS via the JDK HTTP server, so the real Spring Security filter chain, `NimbusJwtDecoder`, role checks and 401/403 paths are exercised without Keycloak. Playwright covers anonymous browse, member login/logout, librarian book creation through the form, and an API-create journey authenticated with a librarian token from the Keycloak token endpoint.

To re-import an edited realm file, reset the `keycloak` database (or delete the `library` realm) and rerun `make deploy`; repeat deploys otherwise leave existing realm data, keys and sessions intact.

## Service mesh: Istio ambient and STRICT mTLS

`make up` installs Istio 1.32.2 with the `ambient` profile (no sidecars: `istiod`, `istio-cni-node` and a per-node `ztunnel` in `istio-system`) and Gateway API v1.7.0 CRDs. The platform manifests enroll `dev` (with `istio.io/use-waypoint: waypoint`) and `kong` with `istio.io/dataplane-mode: ambient`. `platform/istio.yaml` creates the `dev` waypoint Gateway (L7 Envoy proxy over HBONE) and a namespace-wide STRICT `PeerAuthentication` in `dev`.

Topology:

- **`dev` services** are ambient workloads. Service traffic is wrapped in HBONE/mTLS by ztunnel and L7-processed by the `waypoint` proxy with SPIFFE identities `spiffe://cluster.local/ns/dev/sa/default`.
- **`kong`** is also enrolled in ambient so outbound calls from Kong to `dev` services (Catalog, Frontend, Keycloak, Probe) carry a mesh identity and satisfy STRICT mTLS. The `kong` namespace has no STRICT PeerAuthentication, so plaintext host edge traffic (browser/curl -> NodePort -> Kong on `localhost:8000`) keeps working.
- **Any unmeshed pod** (a pod in a namespace without `istio.io/dataplane-mode=ambient`, e.g. `default`) has no SPIFFE identity and its calls to Catalog are rejected by `dev`'s STRICT policy.

Prove the behavior (runs inside WSL, creates and cleans up two temporary client pods):

```bash
make test-mesh
```

`scripts/mesh-proof.sh` checks ambient enrollment, waypoint readiness, STRICT PeerAuthentication, and ztunnel workload identity/authorization (`istioctl ztunnel-config workloads -o json`). It then runs a meshed pod in `dev` (Catalog GET succeeds with JSON) and an unmeshed pod in `default` (Catalog GET is denied), and scrapes waypoint and ztunnel metrics to assert `connection_security_policy="mutual_tls"` traffic with SPIFFE principals. Useful manual checks:

```bash
istioctl ztunnel-config workloads   # HBONE protocol, workloads, strict authorization policy
istioctl ztunnel-config services    # services bound to the waypoint
istioctl proxy-status               # waypoint + ztunnel configuration sync
kubectl -n dev port-forward deploy/waypoint 15020:15020   # /stats/prometheus (istio_requests_total)
kubectl -n istio-system port-forward ds/ztunnel 15020:15020  # /metrics (istio_tcp_connections_opened_total)
```

### Platform resource footprint

Core platform budget from ticket 02 is **1.5 GB** of container memory (measured with `podman stats --no-stream` on Windows 11 / WSL Ubuntu on a single-node kind cluster running Kong and the probe workload, before application services were added: control-plane ~985 MB + registry ~17 MB = ~1.0 GB).

Istio ambient mesh footprint measured on the live cluster with `crictl stats` inside the kind node (container working set after the catalog slice and waypoint were deployed):

| Component | Container | Memory |
|---|---|---|
| istiod | `discovery` | ~45 MB |
| istio-cni node agent | `install-cni` | ~50 MB |
| ztunnel (per node) | `istio-proxy` | ~9 MB |
| dev waypoint proxy | `istio-proxy` | ~32 MB |
| **Mesh total** | | **~136 MB** |

Budget: core platform **1.5 GB** + mesh **0.25 GB** = **1.75 GB combined** for platform + mesh. Measured mesh working set (~136 MB) stays inside the 0.25 GB mesh budget.

Current full demo stack measured with `podman stats --no-stream` (Kong, probe, Keycloak, Postgres, catalog, frontend, waypoint, plus Istio control plane):

| Container | Memory |
|---|---|
| micro-demo-control-plane | ~3.6 GB |
| kind-registry | ~74 MB |
| WSL used (`free -h`) | ~3.5 GiB |

The kind node container includes all application pods and container-image page cache; before mesh installation the same stack measured ~2.9 GB. The full stack remains well inside the 10 GB WSL memory limit.

## Repository layout

| Area | Contents |
|---|---|
| `services/` | Spring Boot backend services (Catalog, Members, Circulation, Fines, Notifications, Search, BFF) |
| `frontend/` | React + Vite + TypeScript single-page app |
| `platform/` | Kubernetes manifests and charts (kind, Istio, Kong, Keycloak, data stores, observability, Vault, Kyverno, ArgoCD, Backstage) |
| `contracts/` | OpenAPI, proto, and Avro schemas |
| `gitops/` | ArgoCD applications and environment overlays |
| `scenarios/` | Guided demo scenario scripts |
| `scripts/` | Developer scripts and `doctor.sh` |
| `tests/` | Cross-cutting tests such as the doctor behavior tests |
| `docs/` | Architecture overview, agent setup, ADRs |
| `.scratch/` | Spec and implementation tickets (local markdown issue tracker) |

## Working the tickets

This repo tracks work as local markdown files:

- Spec: `.scratch/<feature>/spec.md`
- Tickets: `.scratch/<feature>/issues/<NN>-<slug>.md`, each with a `Status:` line

Agent and tooling conventions are in [CLAUDE.md](CLAUDE.md) and `docs/agents/`.
