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
make deploy         # build images, push to the local registry, roll Postgres + Redpanda + catalog + frontend + Kong routes into dev
make test-catalog   # unit + Testcontainers integration tests (Postgres + Redpanda, run in WSL)
make test-e2e       # Playwright journeys against the deployed platform
make test-mesh      # prove ambient STRICT mTLS: non-mesh pod denied, mesh pod allowed, identity/metrics
make verify-events  # consume and decode Avro catalog.events records from the in-cluster Redpanda
make check-event-schema  # prove the schema registry rejects an incompatible Avro schema (BACKWARD)
```

Host URLs through Kong:

| URL | What |
|---|---|
| `http://localhost:8000/` | React SPA: catalog browse, book detail, OIDC sign-in and librarian book creation |
| `http://localhost:8000/api/catalog/books` | Catalog REST API (public reads; writes need a librarian/admin bearer token) |
| `http://localhost:8000/api/catalog/v3/api-docs` | OpenAPI 3.1 document |
| `http://localhost:8000/api/catalog/swagger-ui/index.html` | Swagger UI |
| `http://localhost:8000/api/catalog/actuator/health/readiness` | Readiness probe |
| `http://localhost:8000/partner/catalog/books` | Partner catalog API (API key required, no user JWT; see [Gateway traffic policies](#gateway-traffic-policies-rate-limiting--partner-api-keys)) |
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

## Gateway traffic policies: rate limiting & partner API keys

Kong's OSS bundled plugins are configured declaratively in [`platform/kong.yaml`](platform/kong.yaml):

- **Rate limiting (`rate-limiting`, local policy, per-client IP):** the public catalog API read route (`catalog-api-read`) and the JWT-protected write route (`catalog-api-write`) allow 10 requests/second and 600 requests/minute per client IP; the `/probe` route allows 20/second and 600/minute so smoke checks are never throttled. Exceeding a window returns `429 Too Many Requests` with `Retry-After`, `RateLimit-*` and `X-RateLimit-*` headers; the per-second window resets within a second while the minute budget remains available for normal traffic. `policy: local` is sufficient for the single DB-less Kong replica. `/auth` and SPA static assets are deliberately **not** rate-limited because an OIDC login redirect loads multiple Keycloak assets and the SPA loads its bundle, so throttling them would risk breaking sign-in; `/probe` remains included with a generous limit.
- **Partner API (`key-auth`):** a separate `catalog-partner` service/route exposes catalog reads at `/partner/catalog/books` (`GET`/`HEAD`/`OPTIONS` only; the `/partner/catalog` prefix is stripped and the service path `/api/catalog` is prepended). The `key-auth` plugin requires an API key in the `X-API-Key` (or `apikey`) header; missing or invalid keys return `401`, and a valid key identifies consumer `partner-catalog`, which also has its own rate limit (20/second, 600/minute per credential). The route forwards to the catalog's public read API, so no user JWT is required.
- **Partner key provisioning:** `make deploy` generates a random partner API key on first deploy into the Kubernetes Secret `dev/partner-api` (key `API_KEY`) and passes it to `scripts/render-kong-config.py`, which replaces the `dev-partner-key-placeholder` value in `platform/kong.yaml` alongside the Keycloak RSA public key. The placeholder lets `make up` apply a valid static config before Keycloak is deployed; it is a clearly-labelled dev-only placeholder and is never used after `make deploy`. Read the live key with:

  ```bash
  MSYS_NO_PATHCONV=1 wsl.exe -d Ubuntu -- bash -lc \
    'export PATH="$HOME/.local/bin:$PATH"; kubectl -n dev get secret partner-api -o jsonpath="{.data.API_KEY}"' | base64 -d
  ```

  Manual checks through Kong (`KEY` is the value above):

  ```bash
  curl -i http://localhost:8000/partner/catalog/books                       # 401 no key
  curl -i -H 'X-API-Key: wrong' http://localhost:8000/partner/catalog/books # 401 invalid key
  curl -i -H "X-API-Key: $KEY" http://localhost:8000/partner/catalog/books  # 200 catalog JSON, no JWT
  ```

- **Tests:** `make test-e2e` (`scripts/e2e.sh`) reads the partner key from the `dev/partner-api` Secret (or `PARTNER_API_KEY` if set) and exports it to Playwright. The e2e suite covers missing/invalid key `401`, valid key `200` catalog JSON without a user JWT, and a 60-request burst through Kong that produces `429` responses while within-limit requests pass; it then waits for the per-second window and confirms normal traffic returns `200`. The burst is the last journey and the 600/minute budget keeps repeated e2e runs from poisoning subsequent tests.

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

## Event backbone: Redpanda, schema registry and transactional outbox

`make deploy` applies [`platform/redpanda.yaml`](platform/redpanda.yaml): a single-node Redpanda `v25.3.18` StatefulSet in its own `redpanda` namespace with a 2 GiB persistent volume, pinned image `docker.io/redpandadata/redpanda:v25.3.18`, and memory capped (`--memory 384M --reserve-memory 0M`, container limit `512Mi`; measured working set ~86 MB). The same process runs Redpanda's built-in schema registry on port `8081` (`--schema-registry-addr`), alongside the Kafka API on `9092` and admin API on `9644`, exposed by the `redpanda` ClusterIP Service. The `redpanda` namespace is deliberately **not** enrolled in the ambient mesh: it is an internal data-plane dependency rather than a user-facing service, and keeping Kafka binary protocol traffic direct avoids waypoint L7 processing on the single-node demo cluster (Catalog in `dev` reaches it over cluster DNS; `dev`'s STRICT mTLS still covers inbound calls to Catalog and other dev services).

The Avro contract is [`contracts/avro/catalog-event.avsc`](contracts/avro/catalog-event.avsc) (packaged into the Catalog jar as `avro/catalog-event.avsc`) and is registered under subject `catalog.events-value` with **BACKWARD** compatibility. Its envelope fields are `eventId`, `occurredAt` (ISO-8601), `actor`, `correlationId`, `traceparent`, `schemaVersion` (`1`); the nested `payload` record carries `eventType` (`book.created`, `book.updated`, `copy.created`, `copy.updated`) plus `bookId`, `copyId`, `title`, `author`, `isbn`, `subject`, `barcode`, `available`. When a token is present, `actor` is the JWT `preferred_username` fallback `sub` (else `system`); `correlationId` comes from `X-Correlation-ID` (else a UUID) and `traceparent` from the W3C header (else a generated root span).

- **Transactional outbox:** Flyway migration `V3__create_outbox.sql` creates `outbox`. `BookService` writes an outbox row in the same `@Transactional` method as each Book/Copy create/update via `OutboxWriter`; a rolled-back transaction leaves neither the change nor an outbox row/event. (Live check: a duplicate-barcode copy update returns 409 and the outbox row count stays unchanged.)
- **Poller:** `OutboxPoller` runs on a fixed delay (default 1000 ms, batch 20), encodes each row as schema-registry-framed Avro (magic byte `0` + 4-byte schema id + Avro binary), publishes to `catalog.events` keyed by aggregate id with an idempotent `acks=all` producer, then sets `published_at`. Publish failures leave `published_at` null, record `attempts`/`last_error`, and retry on the next tick; re-delivering an outbox row republishes the same `eventId` (at-least-once, harmless to the poller) and is marked published again.
- **Observe events:** `make verify-events` runs the small `CatalogEventVerifier` CLI inside the Catalog pod (using the Boot jar's embedded dependencies), consumes `catalog.events` from the beginning, decodes the Avro value through the schema registry and prints each event as JSON (`EVENT_COUNT`/`EVENT_TIMEOUT_MS` override defaults). Create/update a book through Kong and run it.
- **Schema compatibility:** `make check-event-schema` sets `catalog.events-value` to `BACKWARD`, registers the committed schema, confirms it is compatible, then posts an incompatible schema (adds a required field with no default) and asserts the registry reports `is_compatible=false` and rejects registration with HTTP 409. CI enforces the same check automatically inside `mvn package`: `CatalogApiIntegrationTest.schemaRegistryEnforcesBackwardCompatibility` runs against the Testcontainers Redpanda schema registry, so no CI workflow change is needed.
- **Tests:** Catalog integration tests start **PostgreSQL** and **Redpanda** with Testcontainers (`testcontainers-postgresql` and `testcontainers-redpanda` 2.0.5, pinned Redpanda `v25.3.18`) and cover the Avro envelope for all four event types, actor/correlation/trace propagation, rollback leaving no outbox row or event, outbox redelivery, schema-registry BACKWARD rejection, and the verification CLI.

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

Current full demo stack measured with `podman stats --no-stream` (Kong, probe, Keycloak, Postgres, Redpanda, catalog, frontend, waypoint, plus Istio control plane):

| Container | Memory |
|---|---|
| micro-demo-control-plane | ~3.75 GB |
| kind-registry | ~80 MB |
| WSL used (`free -h`) | ~3.6 GiB |

Inside the kind node (`crictl stats`), Redpanda's container working set is ~86 MB against its 512 MiB limit (`--memory 384M`). The kind node container includes all application pods and container-image page cache; before mesh installation the same stack measured ~2.9 GB. The full stack remains well inside the 10 GB WSL memory limit.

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
