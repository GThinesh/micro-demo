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
make smoke   # checks namespaces, Istio ambient/waypoint, Vault/Redis/Meilisearch/MinIO/Mailpit readiness, services, Kong probe route (http://localhost:8000/probe), registry push + in-cluster pull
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
make build          # package the catalog, search, members, circulation, fines and notifications jars (Java 25) and build the SPA (pnpm)
make deploy         # build images, push to the local registry, roll Postgres + Redpanda + Meilisearch + Redis + Vault + Mailpit + catalog + search + members + circulation + fines + notifications + frontend + Kong routes into dev
make test-catalog   # unit + Testcontainers integration tests (Postgres + Redpanda + Redis + MinIO, run in WSL)
make test-search    # search unit + Testcontainers integration tests (Postgres + Redpanda + Meilisearch, run in WSL)
make test-members   # members unit + Testcontainers integration tests (Postgres + Redpanda + Vault, run in WSL)
make test-circulation  # circulation unit + Testcontainers integration tests (Postgres + Redpanda + fake Members/Fines HTTP/Catalog gRPC stubs, run in WSL)
make test-fines     # fines unit + Testcontainers integration tests (Postgres + Redpanda + Members HTTP stub, run in WSL)
make test-notifications  # notifications unit + Testcontainers integration tests (Postgres + Redpanda + Mailpit + Members HTTP stub, run in WSL)
make test-services  # run catalog, search, members, circulation, fines and notifications test suites
make test-e2e       # Playwright journeys against the deployed platform
make test-mesh      # prove ambient STRICT mTLS: non-mesh pod denied, mesh pod allowed, identity/metrics
make seed-vault     # idempotently seed Vault Transit key, policy and scoped token (re-run after Vault restart)
make test-vault-pii # live proof: disabling a Transit key version fails PII reads, restoring succeeds
make verify-events  # consume and decode Avro catalog.events records from the in-cluster Redpanda
make verify-member-events  # consume and decode Avro members.events records from the in-cluster Redpanda
make verify-circulation-events  # consume and decode Avro circulation.events records from the in-cluster Redpanda
make verify-fines-events  # consume and decode Avro fines.events records from the in-cluster Redpanda
make check-event-schema  # prove the schema registry rejects an incompatible Avro schema (BACKWARD)
```

Host URLs through Kong:

| URL | What |
|---|---|
| `http://localhost:8000/` | React SPA: catalog browse, book detail with Borrow action, OIDC sign-in, My loans (`/loans`), Fines (`/fines`), Notifications inbox (`/notifications`), librarian book creation, signed-in member profile (`/profile`) and librarian member management (`/members`) |
| `http://localhost:8000/api/catalog/books` | Catalog REST API (public reads; writes need a librarian/admin bearer token) |
| `http://localhost:8000/api/catalog/v3/api-docs` | OpenAPI 3.1 document |
| `http://localhost:8000/api/catalog/swagger-ui/index.html` | Swagger UI |
| `http://localhost:8000/api/catalog/books/{id}/cover` | Book cover image bytes (`PUT` multipart upload requires librarian/admin; `GET` is public) |
| `http://localhost:8000/api/catalog/books/{id}/ebook` | E-book file bytes (`PUT` multipart upload requires librarian/admin; `GET` is public) |
| `http://localhost:8000/api/catalog/actuator/health/readiness` | Readiness probe |
| `http://localhost:8000/api/catalog/actuator/metrics/catalog.cache.gets?tag=result:hit` | Catalog cache hit/miss counters (`result=hit` or `result=miss`, plus `catalog.cache.errors`) |
| `http://localhost:8000/api/search/books?q=clean` | Search API (public reads; returns best matches by title, author and subject) |
| `http://localhost:8000/api/search/books/reindex` | Rebuild status (`GET`, public) and trigger (`POST`, librarian/admin bearer token) |
| `http://localhost:8000/api/members/me` | Signed-in member's own profile (JWT required; decrypted PII from Vault Transit envelope encryption) |
| `http://localhost:8000/api/members` | Member list (`GET`) and registration (`POST`) — librarian/admin bearer token |
| `http://localhost:8000/api/members/v3/api-docs` | Members OpenAPI 3.1 document (context path `/api/members`) |
| `http://localhost:8000/api/members/actuator/health/readiness` | Members readiness probe |
| `http://localhost:8000/api/circulation/loans` | Circulation loans: `GET` (own loans; librarians/admins see all) and `POST` borrow `{bookId}` (JWT required) |
| `http://localhost:8000/api/circulation/loans/{id}` | Loan detail with `sagaId`/`sagaState` (owner or librarian/admin) |
| `http://localhost:8000/api/circulation/loans/{id}/return` | Return a loan (`POST`, owner or librarian/admin); releases the copy via Catalog gRPC |
| `http://localhost:8000/api/circulation/sagas/{id}` | Borrow saga current state, failure reason and persisted transition history |
| `http://localhost:8000/api/circulation/v3/api-docs` | Circulation OpenAPI 3.1 document (context path `/api/circulation`) |
| `http://localhost:8000/api/circulation/actuator/health/readiness` | Circulation readiness probe |
| `http://localhost:8000/api/fines/me` | Signed-in member's fines, outstanding total and delinquency threshold (JWT required) |
| `http://localhost:8000/api/fines/me/summary` | Compact outstanding summary used by the borrow saga (JWT required) |
| `http://localhost:8000/api/fines/{id}/pay` | Pay a fine in full (`POST`, owner or librarian/admin) |
| `http://localhost:8000/api/fines` | All fines (`GET`, librarian/admin only) |
| `http://localhost:8000/api/fines/accrual/run?asOf=...` | Librarian/admin demo/ops trigger that runs overdue accrual as of an ISO instant |
| `http://localhost:8000/api/fines/v3/api-docs` | Fines OpenAPI 3.1 document (context path `/api/fines`) |
| `http://localhost:8000/api/fines/actuator/health/readiness` | Fines readiness probe |
| `http://localhost:8000/api/notifications/me` | Signed-in member's notification inbox, newest first, with unread count (JWT required) |
| `http://localhost:8000/api/notifications/me/read-all` | Mark all of the signed-in member's notifications read (`POST`, JWT required) |
| `http://localhost:8000/api/notifications/{id}/read` | Mark one notification read (`POST`, owner or librarian/admin) |
| `http://localhost:8000/api/notifications/v3/api-docs` | Notifications OpenAPI 3.1 document (context path `/api/notifications`) |
| `http://localhost:8000/api/notifications/actuator/health/readiness` | Notifications readiness probe |
| `http://localhost:8000/mailpit/` | Mailpit SMTP sink web UI (webroot `/mailpit`, exposed via Kong; API at `/mailpit/api/v1/messages`) |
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

## Search CQRS read model: Search service → Meilisearch

The Search bounded context (`services/search`, Spring Boot 4.2.1 / Java 25) builds a queryable read model from Catalog events and serves the SPA search box through Kong. It owns its own Postgres role/database (`search`, Flyway migrations, credentials generated on first deploy in the `search-db` Secret) and indexes into Meilisearch.

- **Meilisearch:** `platform/meilisearch.yaml` runs pinned `docker.io/getmeili/meilisearch:v1.60.2` in the `dev` namespace (ambient mesh + waypoint, so Search reaches it over mTLS) as a StatefulSet with a 1 GiB PVC at `/meili_data` (data is durable but rebuildable) and a memory cap of 384 MiB (`requests` 128 MiB). Production mode requires the generated `meilisearch-master-key` Secret (created by `make up` on first bring-up or `make deploy` if missing). `scripts/platform-up.sh` applies it alongside Redpanda; `scripts/deploy-wsl.sh` creates the `search` database/role and rolls the Search image.
- **Event consumption + inbox:** `CatalogEventConsumer` runs a dedicated Kafka consumer thread (group `search-indexer`, manual offset commits, `earliest`) on `catalog.events`, decoding schema-registry framed Avro with the shared `contracts/avro/catalog-event.avsc`. Each event is applied inside one DB transaction: insert into inbox table `processed_event` (`event_id` primary key, `ON CONFLICT DO NOTHING`); if the event was already processed it is skipped without touching metadata or Meilisearch. `book.created`/`book.updated` upsert `book_meta`, `copy.created`/`copy.updated` upsert `book_copy` rows and copy counts, then the full book document is upserted into the Meilisearch `books` index (primary key `id` = bookId, searchable attributes `title`, `author`, `subject`). Offsets are committed only after the transaction and idempotent Meilisearch upsert succeed; failures seek back and retry. Duplicate delivery of the same `eventId` therefore cannot duplicate or corrupt a document.
- **Search API:** `GET /api/search/books?q=<query>&limit=<1..50>` is public and returns `{"query","hits":[{"id","title","author","isbn","subject","totalCopies","availableCopies"}],"estimatedTotalHits","limit"}`; a blank query returns no hits. Relevance is Meilisearch's default ranking over title/author/subject. Writes return 503 while Meilisearch is unreachable.
- **Rebuild + progress:** `POST /api/search/books/reindex` requires a `librarian` or `admin` bearer token (Kong `jwt` plugin on `search-api-write` plus the resource server in the app; missing token 401, member 403) and returns `202` with rebuild status; a second request while running returns `409`. The rebuild runs asynchronously: it lists books from Catalog's public in-cluster API (`http://catalog.dev.svc.cluster.local:8080/api/catalog/books`), then under an index lock deletes/recreates the Meilisearch `books` index and settings, clears `book_meta`/`book_copy`, and fetches each book's detail (`/books/{id}`) to write metadata + index documents, updating progress per book. `GET /api/search/books/reindex` (public) returns `state` (`IDLE`/`RUNNING`/`COMPLETED`/`FAILED`), `phase` (`fetching`/`resetting`/`indexing`/`completed`/`failed`), `total`, `processed`, `startedAt`, `completedAt`, `error`. Events arriving during a rebuild wait on the lock and are applied (with offset commit) after the snapshot, so the index catches up. A fresh deployment starts in persisted rebuild state `IDLE` while Catalog already has seeded books that never produced events, so a scheduled bootstrap begins the same rebuild automatically until the first rebuild reaches `COMPLETED` (it also retries a `FAILED` rebuild); later restarts leave the completed index alone. `SEARCH_BOOTSTRAP_ENABLED=false` disables it.
- **Lag metric:** Micrometer gauges exposed via the actuator under `/api/search/actuator/metrics`: `search.index.lag` = **produced minus consumed** for `catalog.events`, where *produced* is the sum of latest/end offsets across all `catalog.events` partitions and *consumed* is the sum of the committed offsets of consumer group `search-indexer` (clamped to `[0, produced]`). `search.events.produced` and `search.events.consumed` expose the two terms. Values refresh every 2 s via the Kafka `AdminClient` (`SEARCH_LAG_REFRESH_INTERVAL_MS`). A paused/behind consumer shows lag > 0; once events are applied and committed, lag returns to 0. Read a value live with:

  ```bash
  MSYS_NO_PATHCONV=1 wsl.exe -d Ubuntu -- bash -lc \
    'export PATH="$HOME/.local/bin:$PATH"; kubectl -n dev get --raw "/api/v1/namespaces/dev/services/http:search:8080/proxy/api/search/actuator/metrics/search.index.lag"'
  ```

- **Gateway policies:** Kong adds a `search` service (`http://search.dev.svc.cluster.local:8080`) with `search-api-read` (`GET`/`HEAD`/`OPTIONS`) and `search-api-write` (other methods), both under `/api/search`. The read and write routes each have a local per-IP rate limit of 10 requests/second and 600/minute; the write route additionally requires a valid JWT validated by Kong. Static `platform/kong.yaml` and rendered configs stay valid because the renderer only replaces the Keycloak public key and partner API key placeholders.
- **SPA:** the catalog page has a "Search books" box (debounced TanStack Query call to `/api/search/books?q=…`) that replaces the catalog grid with matching book cards linking to the existing book detail page. Playwright `search.spec.ts` covers finding seeded books by title and author, and a newly API-created book becoming searchable after event lag (polling the API, then searching in the UI and opening the detail page). Search result cards omit availability: event-only `book.created` payloads do not carry Catalog's default copies, while copy events and rebuilds keep copy counts accurate in the API/index.
- **Tests:** `make test-search` (`scripts/test-search.sh`) runs `SearchApiIntegrationTest` against Testcontainers **PostgreSQL 16.16**, **Redpanda v25.3.18** (with schema registry) and **Meilisearch v1.60.2** (`GenericContainer`, since there is no Testcontainers 2.0 Meilisearch module) plus an in-process Catalog stub and local JWKS server. It covers rebuild progress/relevance/stale document removal, event-driven indexing and updates, duplicate delivery idempotency, lag metric > 0 then catch-up, 401/403 protection, validation, failed rebuild reporting and OpenAPI 3.1; JaCoCo enforces >= 80% line coverage (currently 82.0%).

## Redis cache-aside for Catalog

Catalog reads (`GET /api/catalog/books` and `GET /api/catalog/books/{id}`) are cached in Redis with write invalidation, while PostgreSQL remains the source of truth.

- **Redis deployment:** `platform/redis.yaml` runs pinned `docker.io/library/redis:7.4-alpine` as a single-replica Deployment in the `dev` namespace (ambient mesh + waypoint, so Catalog reaches it over mTLS) with Service `redis:6379`. Storage is an `emptyDir` at `/data` (no persistence: the cache is rebuildable from PostgreSQL and simply repopulates on demand). Memory is capped twice: `--maxmemory 128mb --maxmemory-policy allkeys-lru --save "" --appendonly no`, and a `160Mi` container limit (`requests` 32Mi). Readiness/liveness run `redis-cli ping`. `scripts/platform-up.sh` applies it on bring-up, `scripts/deploy-wsl.sh` applies it and waits for rollout before Catalog, and `scripts/platform-smoke.sh` checks the Deployment is ready.
- **Cache-aside:** Catalog uses `spring-boot-starter-data-redis` (Lettuce) with `SPRING_DATA_REDIS_HOST=redis`, `SPRING_DATA_REDIS_PORT=6379` and a 60 s TTL (`CATALOG_CACHE_TTL_SECONDS`, `catalog.cache.ttl-seconds`). `CatalogCache` stores JSON under `catalog:books:list` and `catalog:books:detail:<id>` via `StringRedisTemplate` and the application's Jackson 3 mapper. On a miss the service reads PostgreSQL and populates Redis; on a hit it returns the cached JSON without querying the database.
- **Invalidation:** Book create invalidates the list entry; book update, copy add and copy update invalidate both the detail entry and the list entry after the database transaction commits (`TransactionSynchronization.afterCommit`), so public reads never serve stale data after a write. The Catalog API currently has no DELETE endpoints; if delete is added later it should call the same invalidation helpers.
- **Metrics:** Micrometer counters are exposed through actuator at `/api/catalog/actuator/metrics`: `catalog.cache.gets` tagged `result=hit` or `result=miss` counts cache lookups, and `catalog.cache.errors` counts Redis failures that fell back to PostgreSQL. Pre-registered counters mean both get series are present at zero before the first read. Check a value live:

  ```bash
  curl -s 'http://localhost:8000/api/catalog/actuator/metrics/catalog.cache.gets?tag=result:hit'
  ```

- **Graceful degradation:** Every Redis read, write and invalidation is wrapped so connection or serialization failures increment `catalog.cache.errors`, count as a miss, log at debug and fall back to PostgreSQL; reads never fail because the cache is down. Redis timeouts are 500 ms and the Redis health indicator is disabled (`management.health.redis.enabled: false`) so Catalog readiness stays up when Redis is unavailable.
- **Tests:** `make test-catalog` starts Redis with Testcontainers `GenericContainer` (`docker.io/library/redis:7.4-alpine`; there is no `testcontainers-redis` 2.0.5 module on Maven Central) alongside PostgreSQL and Redpanda. `CatalogApiIntegrationTest.cacheAsideServesSecondReadFromRedisAndInvalidatesOnWrites` proves the first detail/list read is a miss and populates Redis, the second read increments `catalog.cache.gets{result=hit}`, and updating a book or adding/updating a copy invalidates both entries so the next read is a fresh miss with the new data. `CatalogCacheFallbackTest` points `CatalogCache` at an unused port and proves reads return empty (DB fallback) and writes/invalidations do not throw while the error counter increments. JaCoCo still enforces >= 80% line coverage.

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

## MinIO object storage: covers, e-books and librarian catalog UI

`make deploy` applies [`platform/minio.yaml`](platform/minio.yaml): a single-node MinIO 2025.4.22 StatefulSet in the `dev` namespace (ambient mesh + waypoint, so Catalog reaches it over mTLS) with a 1 GiB PVC at `/bitnami/minio/data`, API Service `minio:9000`, and a 256 MiB container limit (`requests` 96 MiB). The console port 9001 stays cluster-internal. Root credentials (`MINIO_ROOT_USER`/`MINIO_ROOT_PASSWORD`) are generated on first `make up`/`make deploy` into the `minio-credentials` Secret; no credentials are committed. The `catalog-media` bucket is created idempotently at startup by `MINIO_DEFAULT_BUCKETS` and verified/created by Catalog's S3 client as a fallback. Image note: official `minio/minio` images are no longer published on Docker Hub or Quay (verified 2026-12-29), so the pinned `docker.io/bitnamilegacy/minio:2025.4.22` image is used; it runs as non-root in the same namespace/mesh. `scripts/platform-up.sh` creates the secret and applies MinIO, `scripts/deploy-wsl.sh` reuses/creates the secret and waits for the MinIO rollout before Catalog, `scripts/platform-smoke.sh` checks MinIO readiness, and `tests/platform_test.sh` covers the script wiring.

- **Catalog S3 integration:** Catalog uses AWS SDK for Java v2 `software.amazon.awssdk:s3` 2.61.7 with `url-connection-client`, path-style access, endpoint override `${S3_ENDPOINT:}` (`http://minio:9000` in `services/catalog/k8s/catalog.yaml`), region `${S3_REGION:us-east-1}`, and credentials/bucket from `S3_ACCESS_KEY`, `S3_SECRET_KEY` (read from the `minio-credentials` Secret) and `S3_BUCKET` (`catalog-media`). `S3MediaStorage` implements the `MediaStorage` interface; when S3 env is absent (local dev/tests without MinIO), `MediaStorageConfig` injects `UnavailableMediaStorage` so metadata/read endpoints still work while media operations return a `503 Service Unavailable` `ProblemDetail` instead of crashing startup. Flyway `V4__add_media_object_keys.sql` adds nullable `cover_object_key` and `ebook_object_key` columns to `books`. Objects are stored at `books/{bookId}/cover-{uuid}.{ext}` and `books/{bookId}/ebook-{uuid}.{ext}` with their Content-Type; replacing a cover/e-book stores a new key and deletes the old object after the DB transaction commits.
- **REST API (all under `/api/catalog`):** `PUT /books/{id}/cover` (multipart part `file`) and `PUT /books/{id}/ebook` require a `librarian`/`admin` bearer token (401 anonymous, 403 member) and return the updated `BookDetailResponse`. Cover uploads accept `image/png`, `image/jpeg` or `image/webp` up to 2 MB; e-book uploads accept `application/pdf` or `application/epub+zip` up to 10 MB. Wrong content types return `415`, oversized files `413`, and empty/missing parts `400`; service-level errors return `503` `ProblemDetail`. `GET /books/{id}/cover` and `GET /books/{id}/ebook` are public, consistent with public catalog reads (no DRM/access control in this demo), return the stored bytes with the original Content-Type and `Cache-Control: no-cache`, and return `404` when the book has no object. `BookDetailResponse` carries `coverUrl`/`ebookUrl` and `BookSummaryResponse` carries `coverUrl` (both `null` when absent), pointing at `/api/catalog/books/{id}/cover` and `/api/catalog/books/{id}/ebook`. Cover/e-book writes invalidate both the detail and list Redis cache entries after commit so URLs appear immediately. Kong routes are unchanged: multipart `PUT` travels through the existing JWT-protected `catalog-api-write` route, reads through `catalog-api-read`.
- **SPA:** the Book detail page shows the cover image (`data-testid="book-cover"`) when `coverUrl` is present and a "Download e-book" link when `ebookUrl` is present; catalog cards show cover thumbnails when available. Signed-in librarians/admins get a "Manage this book" panel on the detail page to edit title/author/ISBN/subject/description, add copies, edit a copy's barcode and toggle availability (`PUT /books/{id}/copies/{copyId}`), upload/replace a cover image, and upload/replace an e-book. Members and anonymous visitors see the cover and e-book link but never the management panel.
- **Tests:** `make test-catalog` starts MinIO with Testcontainers `GenericContainer` (pinned `docker.io/bitnamilegacy/minio:2025.4.22`, health `/minio/health/live`, bucket env) because `org.testcontainers:testcontainers-minio` 2.0.5 is not published on Maven Central. `CatalogApiIntegrationTest` proves cover/e-book upload through the HTTP API, direct S3 API inspection of the stored bytes/content type and DB object keys, public retrieval bytes/headers, replacement deleting the old object, `400/413/415/404` validation, 401/403 role rules, and Redis detail+list cache invalidation; `MediaStorageFallbackTest` proves the no-S3 fallback maps to `503`. `frontend/e2e/media.spec.ts` signs in as librarian, creates and edits a book, adds a copy and marks it on loan, uploads a generated PNG cover and minimal PDF e-book through the UI, then verifies anonymous and signed-in member views show the cover (`naturalWidth > 0`) and downloadable e-book with no management panel. Playwright runs with `workers: 1` so the existing Kong 10 req/s rate-limit burst journey cannot throttle other journeys sharing the same IP bucket. JaCoCo line coverage is 85.7% (>= 80%).

## Members service: Vault Transit PII envelope encryption

The Members bounded context (`services/members`, Spring Boot 4.2.1 / Java 25) owns member accounts with lifecycle statuses and stores all personal data (email, phone, address) as ciphertext. It has its own Postgres role/database `members` (credentials generated on first deploy into the `members-db` Secret, Flyway migrations `V1__create_members_schema.sql` and `V2__create_outbox.sql`) and is deployed to `dev` behind Kong at `/api/members`.

- **Model and demo seed:** `members` rows hold `username` (unique, matched to Keycloak JWT `preferred_username`), `display_name`, `status` (`ACTIVE`, `SUSPENDED`, `DELINQUENT`), `pii_wrapped_key`, `email_ciphertext`, `phone_ciphertext`, `address_ciphertext`, timestamps. At startup `DemoMemberSeeder` creates the `member1` record ("Maya Member", `member1@library.test`, `+1-555-0100`, `1 Library Lane, Springfield`) through Vault encryption when it is missing; the seed cannot be a plaintext SQL migration.
- **REST API and roles** (all under `/api/members`, OpenAPI 3.1 at `/api/members/v3/api-docs`): `GET /me` (any `member`/`librarian`/`admin` JWT; resolves the member by `preferred_username`, 404 if unlinked), `GET /` (librarian/admin list), `GET /{id}`, `POST /` (register; starts `ACTIVE`), `PUT /{id}` (update details; re-encrypts PII with a fresh data key), `POST /{id}/suspend` (`ACTIVE`/`DELINQUENT` -> `SUSPENDED`), `POST /{id}/reactivate` (`SUSPENDED`/`DELINQUENT` -> `ACTIVE`), `POST /{id}/delinquent` (`ACTIVE` -> `DELINQUENT`). Same-status or invalid transitions return 409. Kong applies its `jwt` plugin to both `/api/members` read and write routes (10 req/s, 600/min per IP), and the resource server independently validates Keycloak JWTs and `realm_access.roles`. Validation covers username pattern, non-blank display name, email format, phone pattern and address length. Because the servlet context path is `/api/members`, Tomcat's context-root redirect is disabled so the collection endpoint is exactly `/api/members`; OpenAPI paths are context-relative (`/`, `/me`, `/{id}`, ...).
- **Envelope encryption:** `EnvelopeCrypto` generates a random 256-bit data key per member record, wraps it with Vault Transit (`POST /v1/transit/encrypt/members-pii` on base64(DEK)) and stores the returned `vault:vN:...` ciphertext in `pii_wrapped_key`. Each PII field is encrypted separately with AES-256-GCM (12-byte random IV per field, 128-bit tag) and stored base64(IV || ciphertext+tag) in its `*_ciphertext` column; plaintext PII never reaches SQL. Reads call `POST /v1/transit/decrypt/members-pii` to unwrap the DEK and AES-GCM-decrypt each field; tampered ciphertext or a wrapped key from another record fails authentication. When Vault cannot decrypt (key unavailable/disabled, token invalid, Vault down) the API returns `503 Service Unavailable` with a generic "encryption key is unavailable" detail instead of leaking data. Updates generate a new DEK so old wrapped keys are not reused.
- **Vault dev server and seeding:** `platform/vault.yaml` runs pinned `docker.io/hashicorp/vault:1.21.4` in the `dev` namespace (ambient mesh + waypoint, so Members reaches `http://vault.dev.svc.cluster.local:8200` over mTLS), dev mode in-memory with a 128 MiB limit, Service `vault:8200` and `/v1/sys/health` probes. The root token is generated on first `make up`/`make deploy` into the `vault-dev-root-token` Secret. `scripts/seed-vault.sh` (`make seed-vault`) is idempotent and re-runnable: it waits for Vault, enables the `transit` engine at `transit/` if missing, creates the `members-pii` key only if missing (never rotates/loses an existing key), writes the `members-pii` policy allowing only `update` on `transit/encrypt/members-pii` and `transit/decrypt/members-pii`, and ensures the `members-vault-token` Secret holds a valid scoped token (reusing the existing token if `vault token lookup` succeeds, otherwise creating a new orphan token and restarting Members to pick it up). `make deploy` applies Vault and runs the seed before rolling Members; `scripts/platform-up.sh` creates the root-token Secret and applies Vault (without seeding), and `scripts/platform-smoke.sh` verifies Vault is ready. Dev mode is in-memory: a Vault pod restart loses the Transit key material, so re-run `make seed-vault` to recreate the mount/key/policy/token; rows whose data keys were wrapped by the lost key cannot be decrypted under the new key (delete/re-register them to re-encrypt) — persistent Vault storage/key backup is out of scope for the demo.
- **Key disable/restore proof:** `MembersApiIntegrationTest.disablingTransitKeyVersionFailsPiiReadsAndRestoringSucceeds` and the live script `scripts/vault-pii-proof.sh` (`make test-vault-pii`) rotate the Transit key, set `min_decryption_version`/`min_encryption_version` to the new latest version (making stored keys wrapped at the old version undecryptable), assert profile/detail/list reads fail with HTTP 503, then restore `min_decryption_version=1, min_encryption_version=0` and assert the original plaintext PII decrypts again with HTTP 200. The script always restores the key version on exit.
- **Member events:** status/lifecycle changes write an outbox row in the same database transaction as the member change; `OutboxPoller` registers `contracts/avro/member-event.avsc` under subject `members.events-value` (BACKWARD compatibility), frames it with the schema-registry wire header and publishes to `members.events` with an idempotent Kafka producer. Events use the standard envelope (`eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion`, `payload`) and payload `eventType` (`member.registered`, `member.updated`, `member.suspended`, `member.reactivated`, `member.delinquent`), `memberId`, `username`, `displayName`, `status`, `previousStatus`; email/phone/address are deliberately excluded from the contract and payload. `make verify-member-events` decodes live records via `MembersEventVerifier` inside the Members pod.
- **SPA:** the header navigation shows `Profile` to signed-in users and `Members` to librarians/admins. `/profile` loads `/api/members/me` and shows display name, username, status badge and decrypted email/phone/address. `/members` lists all members with status and Suspend/Reactivate actions (TanStack Query invalidation after each mutation). Playwright `frontend/e2e/members.spec.ts` covers member self-profile, librarian list/suspend/reactivate, and 401 for anonymous `/api/members` calls.
- **Tests:** `make test-members` (`scripts/test-members.sh`) runs unit tests for `EnvelopeCrypto` (round-trip, fresh keys/IVs, tamper/cross-record failure, malformed encodings, Vault failures), `HttpVaultTransitClient` (HTTP contract, scoped token header, error mapping), member/status domain rules, plus `MembersApiIntegrationTest` against Testcontainers **PostgreSQL 16.16**, **Redpanda v25.3.18** and **Vault 1.21.4** (seeded via the real Vault API with a scoped policy token). Integration tests cover the seeded profile, CRUD/status lifecycle, validation/conflicts, JWT/role rules (401/403), ciphertext-in-Postgres assertions (no plaintext in raw columns or decoded ciphertext), Avro `members.events` emission with envelope metadata and schema-registry BACKWARD checks, key-version disable/restore, event verifier and OpenAPI 3.1 status documentation. JaCoCo enforces >= 80% line coverage (currently 84.8%).

## Circulation service: borrow saga, Catalog gRPC and SPA borrow/return

The Circulation bounded context (`services/circulation`, Spring Boot 4.2.1 / Java 25) owns Loans and orchestrates the borrow saga against Catalog (gRPC) and Members (REST). It has its own Postgres role/database `circulation` (credentials generated on first deploy into the `circulation-db` Secret, Flyway `V1__create_circulation_schema.sql` and `V2__create_outbox.sql`) and is deployed to `dev` behind Kong at `/api/circulation`.

- **Catalog gRPC contract:** `contracts/proto/catalog.proto` (`catalog.v1.CatalogInventory`) defines `ReserveCopies(book_id, count) -> copy_ids` and `ReleaseCopies(book_id, copy_ids) -> released`. Both Catalog (server) and Circulation (client) generate Java/gRPC sources from that single proto using `org.xolstice.maven.plugins:protobuf-maven-plugin` 0.6.1 with protobuf/grpc-java versions managed by Spring Boot 4.2.1 (4.36.2 / 1.84.1) and an OS classifier profile in `services/pom.xml` (`linux-x86_64` / `windows-x86_64`); the Boot-managed `io.github.ascopes` plugin failed under WSL Maven 3.9.12 with a Guice provisioning error, so the classic plugin is pinned. Catalog runs a plain grpc-java server on port `9090` (`CATALOG_GRPC_PORT`, container/service port named `grpc`) with gRPC health (`grpc.health.v1.Health`) and server reflection registered via `grpc-services`. `ReserveCopies` locks the book row (`PESSIMISTIC_WRITE`), atomically flips N available copies to `available=false`, returns their ids, and maps insufficient stock to `FAILED_PRECONDITION`, unknown book to `NOT_FOUND`, and bad arguments to `INVALID_ARGUMENT`. `ReleaseCopies` idempotently marks the supplied copies available (returning the count actually changed) and ignores already-available/unknown copies. Both invalidate Catalog's Redis detail+list cache after commit and record `copy.updated` outbox events so `catalog.events`/search availability stay fresh. Generated protobuf classes are excluded from JaCoCo; hand-written endpoint/server remain measured.
- **Persistence and state machine:** `loans` stores id, member id/username, book id/copy id, denormalized book title/author, `borrowed_at`, `due_at` (`borrowed_at + circulation.loan-days`, default 14 days; timestamps truncated to microseconds to match PostgreSQL precision), `returned_at`, status (`ACTIVE`/`RETURNED`) and `saga_id`. `borrow_saga` persists current state, member/copy/loan ids and `failure_reason`; `saga_transition` persists every state change with from/to state, reason and timestamp. `BorrowSagaStateMachine` (pure domain class) allows `STARTED -> MEMBER_VERIFIED -> COPIES_RESERVED -> LOAN_CREATED -> COMPLETED`, pre-reservation failures to `FAILED`, and post-reservation compensation `COPIES_RESERVED -> COMPENSATING -> COMPENSATED` (or `FAILED` if compensation itself fails); illegal/out-of-order transitions throw. `LoanPolicy` owns the configurable due-date rule.
- **Borrow flow (`POST /api/circulation/loans` `{bookId}`, `member`/`librarian`/`admin` JWT):** starts a persisted saga, calls Members `GET /api/members/me` forwarding the caller's bearer token over the mesh, refuses non-`ACTIVE` members with `409` (no reservation, saga `FAILED`), reserves one copy via Catalog gRPC (gRPC `FAILED_PRECONDITION` -> `409`, `NOT_FOUND` -> `404`, unavailable -> `503`, saga `FAILED`), best-effort fetches title/author via public Catalog REST, then creates the Loan + `loan.borrowed` outbox row + `LOAN_CREATED`/`COMPLETED` transitions in one database transaction (title/author lookup failure does not block borrowing; missing metadata is `null`). If loan creation fails after reservation, the saga records `COMPENSATING`, releases the copy over gRPC and records `COMPENSATED` (no half-created loan). `GET /loans` returns the caller's loans ordered newest-first (librarians/admins see all); `GET /loans/{id}` returns the loan with `sagaId`/`sagaState` (owner or librarian/admin; others `403`); `GET /sagas/{id}` returns current state, failure reason and full transition history. `POST /loans/{id}/return` (owner or librarian/admin) rejects already-returned loans with `409`, releases the copy via Catalog gRPC first (so a Catalog failure leaves the loan `ACTIVE` with `503`), then sets `returnedAt`/`RETURNED` and writes `loan.returned` in one transaction. Errors are RFC 9457 `ProblemDetail`; OpenAPI 3.1 at `/api/circulation/v3/api-docs`. Kong applies JWT + 10 req/s rate limits to `/api/circulation` read and write routes.
- **Events:** `contracts/avro/circulation-event.avsc` (envelope + payload `eventType`, `loanId`, `memberId`, `bookId`, `copyId`, `sagaId`, `status`, `dueAt`, `returnedAt`; no username/email/phone/address) is registered under subject `circulation.events-value` (BACKWARD) and published to `circulation.events` via the same transactional outbox/poller/schema-registry-framed Avro path as Catalog/Members. `make verify-circulation-events` decodes live records via `CirculationEventVerifier` inside the Circulation pod.
- **Mesh:** Catalog (port 8080/9090) and Circulation run in the `dev` ambient namespace with STRICT mTLS and the waypoint; gRPC over ztunnel HBONE (HTTP/2) works unchanged, proven live by a member borrow through Circulation -> Catalog gRPC and by ztunnel showing `protocol=HBONE` for catalog, circulation and members workloads.
- **SPA:** the Book detail page shows a Borrow button for signed-in users when `availableCopies > 0` (anonymous visitors see "Sign in to borrow this book."; signed-in users see an all-copies-on-loan hint when stock is 0) with mutation error/success feedback. The header adds **My loans** (`/loans`) listing title/author, borrowed date, due date, status and a Return button for active loans (TanStack Query invalidation refreshes loans, book detail and catalog cards after borrow/return). Librarian/admin views are unchanged and librarians can see/return all loans.
- **Tests:** `make test-circulation` (`scripts/test-circulation.sh`) runs unit tests (all saga state-machine transitions including failure/compensation branches, terminal semantics, 14-day/configurable due-date policy, loan return rules) plus `CirculationApiIntegrationTest` against Testcontainers **PostgreSQL 16.16** and **Redpanda v25.3.18** with an in-memory HTTP stub (Members `/me` + Catalog REST) and a real fake Catalog gRPC server implementing the generated contract (client-side contract coverage). Integration tests cover borrow happy path (201, 14-day due date, copy reserved, loan + saga rows, saga transitions `STARTED..COMPLETED`, my-loans listing, `loan.borrowed` Avro event/envelope/schema BACKWARD), no copies (`409`, saga `FAILED`, no loan/event), suspended/delinquent/unlinked/unavailable members (no reservation), unknown book/unavailable Catalog (`404`/`503`), validation, return flow (`200`, copy released idempotently, `loan.returned` event, second return `409`), role/ownership rules (401/403, librarian return on behalf), OpenAPI 3.1 and verifier decoding. `CatalogApiIntegrationTest` adds server-side gRPC tests for reserve/release, insufficient stock, invalid/unknown ids, idempotent release, Redis detail+list invalidation, `copy.updated` outbox rows, health/reflection, plus the existing 23 catalog tests (25 total). Playwright `frontend/e2e/loans.spec.ts` signs in as member1, borrows a freshly created book from the detail page (3/3 -> 2/3), sees it under My loans, returns it (ACTIVE -> RETURNED) and verifies availability is restored (3/3), plus an anonymous sign-in hint/401 journey; all 15 journeys pass. JaCoCo enforces >= 80% line coverage: catalog 86.0%, circulation 84.8%.

## Fines service: accrual, payments, delinquency and borrow compensation

The Fines bounded context (`services/fines`, Spring Boot 4.2.1 / Java 25) owns overdue fines, payments and the delinquency threshold. It has its own Postgres role/database `fines` (credentials generated on first deploy into the `fines-db` Secret, Flyway `V1__create_fines_schema.sql` / `V2__create_outbox.sql`) and is deployed to `dev` behind Kong at `/api/fines`.

- **Rules from configuration:** `FINES_DAILY_RATE` (default `5` = ₹5 per overdue day per item), `FINES_GRACE_DAYS` (default `0`), `FINES_DELINQUENCY_THRESHOLD` (default `200` = ₹200, strictly greater marks delinquent), `FINES_ACCRUAL_INTERVAL_MS` (scheduler, default 60000); Circulation keeps `CIRCULATION_LOAN_DAYS` (14) and now `CIRCULATION_MAX_ACTIVE_LOANS` (5). Amounts are integer INR rupees; `FinePolicy.overdueDays` counts every started 24-hour period after `dueAt + graceDays` (partial days count as a day), and due-date boundaries accrue nothing.
- **Model and accrual:** one fine per overdue loan (`fines`: loan/member/book/copy ids, snapshotted daily rate, `accrued_days`, `accrued_amount`, `paid_amount`, `outstanding`, status `UNPAID`/`PAID`) plus `payments`, `active_loan` tracker, `processed_event` inbox and `member_delinquency` marker. Fines consumes `circulation.events` on a dedicated Kafka thread (group `fines-accrual`, manual offsets, inbox dedup): `loan.borrowed` tracks the due date and `loan.returned` closes the loan and performs final accrual for the overdue days up to `returnedAt`. A scheduled job accrues active overdue loans and appends only the day delta, so repeated runs for the same day never double-charge; a manual admin/librarian trigger `POST /api/fines/accrual/run?asOf=<ISO instant>` runs the same idempotent accrual as of a chosen instant for demos/tests without waiting days.
- **Payments:** `GET /api/fines/me` resolves the caller through Members and returns their fines, `totalOutstanding`, `currency`, `dailyRate` and `delinquencyThreshold`; `GET /api/fines/me/summary` returns the compact balance for Circulation; `POST /api/fines/{id}/pay` pays the full outstanding balance (owner or librarian/admin; 409 if already paid, 403 for another member), records a `payments` row and emits `fine.paid`. `GET /api/fines` lists all fines for librarians/admins and `GET /api/fines/{id}` returns one to its owner or staff.
- **Delinquency:** after accrual, if a member's total unpaid outstanding is strictly above the threshold, Fines calls Members' mesh-only internal endpoint `POST /api/members/internal/{id}/delinquent` (idempotent: ACTIVE -> DELINQUENT records `member.delinquent` in `members.events`; already DELINQUENT or SUSPENDED returns `changed=false`). Fines emits `fine.delinquent` only when Members reports the ACTIVE -> DELINQUENT transition (`changed=true`), so repeated accrual runs do not emit duplicates; if Members is unavailable or the member is suspended, the notice is deferred and retried by the next accrual run. After a librarian reactivates a member, crossing the threshold again marks them DELINQUENT and emits a fresh event. Paying a fine does not automatically reactivate a DELINQUENT member; a librarian reactivates (`POST /api/members/{id}/reactivate`).
- **Mesh-only internal endpoints (zero trust):** Members exposes `GET /internal/by-username/{username}` (PII-free identity: id, username, status), `GET /internal/{id}/contact` (Vault-decrypted email for Notifications delivery) and `POST /internal/{id}/delinquent` (idempotent transition) under `/api/members/internal`. They have no user JWT because the Fines scheduler/consumer and Notifications consumers have no user token; they are protected by the `dev` namespace's STRICT ambient mTLS (`PeerAuthentication`) so only mesh-enrolled workloads can reach them, and a Kong regex route `~/api/members/internal` with `request-termination` returns `404` so they are never exposed on the host edge. The external and in-cluster boundaries were both verified live.
- **Events:** `contracts/avro/fine-event.avsc` (standard envelope + payload `eventType` `fine.accrued`/`fine.paid`/`fine.delinquent`, `fineId`, `memberId`, `loanId`, `bookId`, `copyId`, `amount`, `outstanding`, `currency` default `INR`, `days`, `status`; no member PII) is registered under subject `fines.events-value` (BACKWARD) and published to `fines.events` through the transactional outbox/poller/schema-registry-framed Avro path with an idempotent Kafka producer. Return-time accrual events propagate the circulation event's correlation id and traceparent. `make verify-fines-events` decodes live records via `FinesEventVerifier` inside the Fines pod.
- **Borrow failure path and compensation:** the Circulation borrow saga now runs: verify Member `ACTIVE` (Members REST; suspended/delinquent failures end `FAILED` with clear 409 reason and no reservation) -> enforce max active loans (configurable, default 5; `FAILED` 409 without reserving) -> reserve Copy (Catalog gRPC) -> check Fines `GET /api/fines/me/summary` forwarding the caller's token -> any unpaid balance refuses with `409 Borrowing blocked: unpaid fines of ₹X` and compensates (`COPIES_RESERVED -> COMPENSATING`, Catalog `ReleaseCopies` gRPC, `COMPENSATED`, no Loan row, stock restored); Fines unavailable fails closed with `503` and the same compensation. The persisted saga history on `GET /api/circulation/sagas/{id}` shows `COMPENSATING`/`COMPENSATED` and the failure reason. Loan creation failures after reservation keep the same compensation path.
- **SPA:** signed-in users get a **Fines** nav link and `/fines` page listing each fine (overdue days, rate, accrued, paid, outstanding in ₹ INR formatting), total outstanding, a delinquency notice when applicable and a **Pay** button (`POST /api/fines/{id}/pay`) that invalidates the query. Book detail's borrow error area (`data-testid="borrow-error"`) displays the API `ProblemDetail` reason such as `Borrowing blocked: unpaid fines of ₹15` while availability stays unchanged. The existing Profile page shows `DELINQUENT` after Members is updated.
- **Tests:** `make test-fines` (`scripts/test-fines.sh`) runs `FinePolicyTest` (due boundary, partial-day ceil, grace days, configurable rate, strict threshold, validation, immutable accrual/pay) plus `FinesApiIntegrationTest` against Testcontainers **PostgreSQL 16.16**, **Redpanda v25.3.18** and a local Members HTTP stub exercising the real JWKS resource server: accrual per overdue day, same-day idempotency, `loan.borrowed`/`loan.returned` consumption, duplicate event dedup, late-return final accrual, payment + paid event + double-pay 409 + ownership/roles, threshold boundary ₹200 vs ₹205 delinquency with Members call and `fine.delinquent`, suspended/retry behavior, auth/validation/OpenAPI 3.1, schema BACKWARD rejection and verifier decoding; JaCoCo enforces >= 80% line coverage. Circulation tests add compensation branches (unpaid fines and Fines unavailable release the reserved copy with no loan and `COMPENSATING`/`COMPENSATED` history), max-active-loans refusal without reservation, and `BorrowPolicy` unit tests; Members tests cover the internal idempotent delinquency endpoint and its event. Playwright `frontend/e2e/fines.spec.ts` adds failure-path journeys: a member sees an accrued ₹15 fine, is blocked with the clear reason while availability is unchanged (compensation), pays the fine on the Fines page and borrows successfully; a ₹205 balance marks the member DELINQUENT (Profile shows it), blocks borrowing, and is cleaned up by paying and reactivating.

## Notifications service: inbox, Mailpit and return → fine → notification choreography

The Notifications bounded context (`services/notifications`, Spring Boot 4.2.1 / Java 25) turns domain events into a per-member inbox and email, closing the first choreography flow: round-trip return (or accrual) → fine accrued → notification. It has its own Postgres role/database `notifications` (credentials generated on first deploy into the `notifications-db` Secret, Flyway `V1__create_notifications_schema.sql`) and is deployed to `dev` behind Kong at `/api/notifications`.

- **Event consumption and dedup:** two dedicated Kafka consumer threads consume registry-framed Avro events decoded with the shared contracts — `fines.events` (`fine.accrued`, `fine.paid`, `fine.delinquent`) as group `notifications-fines` and `circulation.events` (`loan.borrowed`, `loan.returned`) as group `notifications-circulation`, manual offset commits after handling. Each event id is recorded in `processed_event` (`ON CONFLICT DO NOTHING`) in the same transaction as the inbox insert, and `notifications.source_event_id` is unique, so duplicate delivery (or redelivery after consumer restart) creates exactly one inbox row and one email. Events without a supported mapping or member id are ignored; undecodable records are logged and skipped; transient failures rewind and retry.
- **Content mapping:** `NotificationRenderer` maps events to member-facing title/body (pure unit-tested logic): `fine.accrued` → “Overdue fine accrued” with ₹ amount, loan/book references, overdue days and outstanding balance; `fine.paid` → “Payment received”; `fine.delinquent` → “Account marked delinquent”; `loan.borrowed` → “Book borrowed” with due date; `loan.returned` → “Book returned” with return time. The payloads stay PII-free; contact data is resolved at delivery time.
- **Email through Mailpit:** `spring-boot-starter-mail` sends plain-text email (SMTP host/port configurable via `MAIL_HOST`/`MAIL_PORT`, sender via `NOTIFICATIONS_MAIL_FROM`) to the in-cluster **Mailpit v1.35.1** sink (`platform/mailpit.yaml`, its own non-mesh `mailpit` namespace so server-first SMTP greetings are not delayed by the ambient waypoint, memory-capped 32–128 MiB, SMTP 1025, HTTP 8025, `MP_WEBROOT=/mailpit`). The recipient email is fetched from Members' mesh-only `GET /api/members/internal/{id}/contact` (decrypted via Vault Transit). If the member contact lookup or SMTP delivery fails, the inbox row is kept and the failure is recorded on the row (`email_status=FAILED`, `email_attempts`, `email_error`); this demo does not auto-retry failed email (documented simple path). Mailpit is reachable at `http://localhost:8000/mailpit/` (Kong route, rate-limited) and its API at `/mailpit/api/v1/messages`.
- **REST API:** `GET /api/notifications/me` resolves the signed-in caller through Members and returns `{memberId, username, notifications, unreadCount}` newest first; `POST /api/notifications/me/read-all` and `POST /api/notifications/{id}/read` (owner or librarian/admin, idempotent) mark read. JWT resource server with the same Keycloak issuer/JWKS; Kong adds JWT + 10 req/s rate limits on the routes. OpenAPI 3.1 is served at `/api/notifications/v3/api-docs`.
- **SPA:** signed-in users get a **Notifications** nav item and `/notifications` page (TanStack Query) listing the member's inbox newest first with event-type badge, title, body, timestamp, `data-unread` styling and email status, plus **Mark read** / **Mark all read** actions. The Playwright notifications journey (`frontend/e2e/notifications.spec.ts`) borrows a book, accrues an overdue fine (₹15), returns the loan from My loans, asserts the member's inbox shows both “Overdue fine accrued” and “Book returned” (and marks all read), and verifies the Mailpit email for member1 through Kong's `/mailpit` API.
- **Tests:** `make test-notifications` (`scripts/test-notifications.sh`) runs `NotificationRendererTest`, `NotificationMailerTest` and `NotificationsApiIntegrationTest` against Testcontainers **PostgreSQL 16.16**, **Redpanda v25.3.18** and **Mailpit v1.35.1** with a local Members HTTP stub and ephemeral JWKS: fine.accrued/fine.paid/fine.delinquent/loan.borrowed/loan.returned → inbox rows + Mailpit emails (subject/recipient/body via Mailpit API), duplicate delivery → 1 inbox/1 email, contact failure → inbox kept with FAILED email status, undecodable/member-less events skipped, REST auth/roles/ownership/read-all/idempotency and OpenAPI 3.1; JaCoCo enforces >= 80% line coverage.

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
