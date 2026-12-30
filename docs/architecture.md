# micro-demo — Architecture

A local-first library microservices showcase: seven Spring Boot services, a React SPA, a Kong gateway, Keycloak identity, Istio ambient mTLS, Redpanda eventing, polyglot data stores, and a scripted platform/delivery stack — all running on a single-node **kind cluster on local Podman (Windows host)**.

Design background lives in [`.scratch/library-microservices-demo/spec.md`](../.scratch/library-microservices-demo/spec.md); domain vocabulary in [`GLOSSARY.md`](../GLOSSARY.md) and decisions in [`docs/adr/`](adr/).

## 1. System shape

```
                         Browser (React 19 SPA, PCKE OIDC)
                                      │
                                      ▼
                         ┌─────────────────────────┐
                         │  Kong DB-less gateway    │  :8000
                         │  /, /api/bff, /auth,     │  rate limiting,
                         │  /partner, /mailpit      │  key-auth, JWT
                         └───────────┬─────────────┘
                                     │ (ambient mesh, HBONE/mTLS)
                                     ▼
                         ┌─────────────────────────┐
                         │  BFF (/api/bff)          │  JWT validation, aggregation,
                         │  home / books / proxy    │  URL rewriting, header forwarding
                         └───────────┬─────────────┘
                                     │
        ┌──────────────┬─────────────┼───────────────┬────────────────┐
        ▼              ▼             ▼               ▼                ▼
    Catalog         Search        Members       Circulation         Fines
   (REST + gRPC)   (read model)  (Vault PII)  (saga + holds/audit)  (ledger)
        │              │             │               │  ▲ gRPC          │
        │              │             │               └──┘ Reserve/Release│
        │              │             │                  Catalog copies  │
        │              │             │                                   │
        └──────────────┴─────────────┴───────────────┬───────────────────┘
                                                      ▼
                                                Notifications
                                                (inbox + Mailpit email)

  Backing services (dev namespace unless noted):
  PostgreSQL 16 (one database/role per service) · Redis 7.4 (cache + hold lock)
  Redpanda v25.3 + Avro schema registry (events) · Meilisearch v1.60 (search index)
  MinIO 2025.4 (covers/e-books + audit anchors) · Vault dev (Transit PII keys)
  Mailpit v1.35 (SMTP sink in `mailpit` namespace) · Keycloak 26 (`dev`)

  Optional platform layers (tickets 21–30):
  OTel Collector/Prometheus/Grafana/Loki/Tempo + Alertmanager (`observability` namespace)
  ArgoCD GitOps + Argo Rollouts canary · Kyverno/cosign supply chain
  Backstage IDP + golden-path Reviews template · HPA/k6 · portability profiles
```

## 2. Services and bounded contexts

| Module | Responsibility | Store | Sync | Async |
|---|---|---|---|---|
| `services/catalog` | Books, copies, availability, media (covers/e-books), Redis cache-aside, outbox | PostgreSQL `catalog`, Redis, MinIO | REST `/api/catalog`, gRPC `catalog.v1.CatalogInventory` (`ReserveCopies`, `ReleaseCopies`) | produces `catalog.events` (`book.created/updated`, `copy.created/updated`) |
| `services/search` | CQRS read model for catalog search + rebuild/reindex + lag metric | PostgreSQL `search`, Meilisearch `books` index | REST `/api/search` | consumes `catalog.events` (inbox `processed_event`) |
| `services/members` | Member accounts, statuses (ACTIVE/SUSPENDED/DELINQUENT), encrypted PII, internal contact/delinquency endpoints | PostgreSQL `members`, Vault Transit key `members-pii` | REST `/api/members` | produces `members.events` |
| `services/circulation` | Loans, returns, borrow saga; holds/waitlist; audit hash chain + MinIO anchors; Redis hold lock; idempotency keys | PostgreSQL `circulation`, Redis (hold lock), MinIO `audit-anchors` | REST `/api/circulation`; gRPC client of Catalog | produces `circulation.events` (`loan.borrowed/returned`, `hold.ready/expired`); consumes `fines.events` (`fine.paid` for audit) |
| `services/fines` | Overdue accrual, payments, delinquency threshold, retry topics + DLQ | PostgreSQL `fines` | REST `/api/fines` | consumes `circulation.events` (inbox dedup); produces `fines.events` (`fine.accrued/paid/delinquent`) |
| `services/notifications` | Member inbox + email delivery via Mailpit | PostgreSQL `notifications` | REST `/api/notifications` | consumes `fines.events` and `circulation.events` (inbox dedup + unique `source_event_id`), emails over SMTP |
| `services/bff` | SPA-only backend: aggregation (`/home`, `/books/{id}`), JWT validation, mesh proxy, internal-path blocking, URL rewriting | none | REST `/api/bff` | none |
| `frontend` | React 19 + Vite + TS + TanStack Query + oidc-client-ts SPA | browser | calls only `/api/bff/**` via Kong | — |

### Catalog
Books (bibliographic titles) have physical copies (3 default), each with barcode and availability. Reads (`GET /books`, `GET /books/{id}`) use Redis cache-aside (`catalog:books:*`, 60s TTL, graceful fallback to PostgreSQL with `catalog.cache.errors`/hits/misses metrics, invalidation after writes). Media uploads stream to MinIO bucket `catalog-media` and are served through Catalog endpoints. Domain + REST + gRPC + Testcontainers tests (`make test-catalog`, 25 tests, JaCoCo ≥ 80%).

### Search
Consumes `catalog.events`, applies each event transactionally with `processed_event` dedup and upserts documents into Meilisearch; scheduled/dedicated bootstrap rebuild reindexes from Catalog REST until first success; exposes `GET /api/search/books?q=`, `GET/POST /api/search/books/reindex`, and `search.index.lag` metrics. (`make test-search`).

### Members
Owns member profiles with Vault Transit envelope encryption for PII (per-record AES-256-GCM data keys wrapped by the `members-pii` Transit key). Internal endpoints (`/api/members/internal/**`) are reachable only over the ambient mesh and masked by Kong. (`make test-members`, plus `make test-vault-pii` live proof).

### Circulation: borrow saga, holds, audit
- **Borrow saga** (`STARTED → MEMBER_VERIFIED → COPIES_RESERVED → LOAN_CREATED → COMPLETED`, failure states `FAILED`/`COMPENSATING`/`COMPENSATED`): verifies ACTIVE member via Members REST, max 5 active loans, reserves copy via Catalog gRPC, checks unpaid fines via Fines REST; fines refusal or loan-creation failure releases the reserved copy (compensation). 14-day loan, `loan.borrowed`/`loan.returned` events via transactional outbox.
- **Holds/waitlist**: `POST /holds` requires ACTIVE member and a title with zero available copies; appends FIFO queue (`queue_seq`) under Redis distributed lock (`circulation:holds:lock:<bookId>`, SET NX PX + compare-and-delete Lua; contention → 503), duplicate-active guard, 1-based positions. Return/expiry promotes next WAITING hold (`FOR UPDATE SKIP LOCKED`), reserves a copy via Catalog gRPC, marks READY with 3-day pickup deadline, emits `hold.ready`; scheduled + ops expiry (`POST /holds/expiry/run?asOf=`) releases copy, emits `hold.expired`, promotes next; `POST /holds/{id}/collect` runs borrow checks/saga against the already-reserved copy and marks FULFILLED.
- **Audit log**: append-only SHA-256 hash chain (`audit_record`, `seq` contiguous, `hash = SHA-256(seq + prev_hash + canonical fields + payload)` from genesis) serialized with PG advisory lock; records loan/hold events and `fine.paid` (consumed from `fines.events`, dedup `source_event_id`). `GET /audit`, `GET /audit/verify` (valid or tampered record/position/hashes), daily + ops MinIO anchor `audit-anchors/<date>.json`.
- **Idempotency**: `Idempotency-Key` on borrow/hold placement stores response in `idempotency_key`; replay returns original outcome without side effects.

### Fines
Tracks active/returned loans from `circulation.events` (`processed_event` dedup), accrues ₹5/day overdue (configurable, grace days, idempotent per loan/day), final accrual on return, payment ledger (full payment, 409 when already paid), delinquency threshold ₹200 → calls Members internal mark-delinquent and emits `fine.delinquent`. Consumer failure handling: retry topic `circulation.events.retry` with `retry-attempt` headers up to `FINES_MAX_RETRIES`, exhausted/poison messages to `circulation.events.dlq`; `DlqInspector` + `make inspect-dlq`/`replay-dlq`. Payment endpoint supports `Idempotency-Key`.

### Notifications
Consumes `fines.events` and `circulation.events`, dedups via `processed_event` + unique `source_event_id`, renders member-facing titles/bodies (fine accrued/paid/delinquent, loan borrowed/returned, hold ready/expired), stores inbox rows, resolves contact email via Members internal endpoint (Vault decrypted), and sends plain-text email through Mailpit; delivery failures record `email_status=FAILED` without losing inbox row. `GET /me`, `POST /me/read-all`, `POST /{id}/read`.

### BFF
`services/bff` is the SPA's only API:
- `GET /api/bff/home` — books from Catalog; when authenticated, fans out over the mesh to Circulation (`/loans`, `/holds`), Fines (`/me`), Notifications (`/me`), returning `{books, loans, holds, fines, notifications, member, authenticated}`.
- `GET /api/bff/books/{id}` — `{book, availability, loans, holds, fines, notifications, authenticated}` with loans/holds filtered to the book and 5 recent notifications.
- Proxy `/api/bff/{catalog,search,members,circulation,fines,notifications}/**` — validates bearer JWT (Keycloak JWKS/issuer; invalid → 401; writes require valid token), blocks `/internal/**`, forwards Authorization/Content-Type/Accept/Idempotency-Key/X-Correlation-ID/traceparent over the mesh, passes multipart uploads as raw streams, rewrites downstream JSON URLs to `/api/bff/...`.

## 3. Communication and data contracts

- **Synchronous REST**: JSON over HTTP inside the mesh; errors use RFC 9457 `ProblemDetail`; OpenAPI 3.1 at each service's `/v3/api-docs` (Catalog, Search, Members, Circulation, Fines, Notifications).
- **gRPC**: `contracts/proto/catalog.proto` (`catalog.v1.CatalogInventory`) with `ReserveCopies(book_id, count) -> copy_ids` and `ReleaseCopies(book_id, copy_ids) -> released`; both Catalog server and Circulation client generate from the single proto. PII-free idempotent release.
- **Events**: schema-registry-framed Avro (magic byte `0` + 4-byte schema id + Avro binary) on Redpanda with BACKWARD compatibility:
  - `catalog.events` (`contracts/avro/catalog-event.avsc`)
  - `circulation.events` (`contracts/avro/circulation-event.avsc`; payload includes loan fields plus optional `holdId`/`expiresAt`; envelope `eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion`)
  - `fines.events` (`contracts/avro/fine-event.avsc`)
  - `members.events` (`contracts/avro/member-event.avsc`)
  - Transactional outbox per producer (`outbox` table; poller registers schema, publishes keyed by aggregate id, marks published; failures retry with attempts/last_error). Consumers use inbox dedup (`processed_event`) and manual offset commits after handling.
- **Pact contracts**: `contracts/pact/` for BFF→six services REST and Circulation→Catalog gRPC; tests via `make test-contracts`.

## 4. Security and identity

- **Keycloak 26** realm `library` imported from `platform/keycloak/realm.json`: public PKCE SPA client `library-spa`; realm roles `member`, `librarian`, `admin`; dev-only demo users `member1`/`librarian1`/`admin1` (documented demo passwords only; never reuse). Admin console is not exposed via Kong.
- **Kong** validates JWTs on protected service routes; public catalog/search/partner routes use rate limiting and partner `key-auth`; `/api/bff` leaves JWT validation to the BFF so anonymous catalog/search reads stay public while member-scoped reads/writes require valid tokens. Per-IP rate limits (10 req/s + 600/min for service routes, `/probe` 20/s, BFF 20/s).
- **Istio ambient mesh**: `dev` namespace labels `istio.io/dataplane-mode: ambient`, `istio.io/use-waypoint: waypoint`; `Gateway/waypoint`; `PeerAuthentication` STRICT mTLS in `dev`; `kong` and `mailpit` outside STRICT where host edge/SMTP needs plaintext. Proven by `make test-mesh` (non-mesh pod denied, mesh pod allowed, waypoint/ztunnel metrics show `mutual_tls` + SPIFFE identities). `mailpit` runs in its own namespace because SMTP is server-first and the waypoint delayed the greeting.
- **Service-level auth**: every Spring service is its own OAuth2 resource server validating Keycloak JWKS/issuer; roles checked in filters/controllers; ownership rules on loans/holds/fines/notifications; internal Members endpoints rely on mesh identity (no JWT, 404 through Kong/BFF).
- **Secrets**: dev secrets generated on first deploy into Kubernetes Secrets (`docker`/`deploy.sh`): DB credentials per service, Vault root token, Meilisearch master key, MinIO creds, partner API key; no secrets committed. Vault Transit key/policy/scoped token seeded idempotently (`scripts/seed-vault.sh`). PII encrypted at application layer in Members.

## 5. Data stores and consistency

| Store | Namespace | Used by | Persistence |
|---|---|---|---|
| PostgreSQL 16 | `dev` | catalog, search, members, circulation, fines, notifications, keycloak (one DB/role each) | StatefulSet + PVC |
| Redis 7.4 | `dev` | Catalog cache-aside; Circulation hold-placement lock | Deployment, `emptyDir`, 128MB allkeys-lru cap |
| Redpanda v25.3 + schema registry | `redpanda` | All event producers/consumers | StatefulSet + PVC (2Gi) |
| Meilisearch v1.60 | `dev` | Search read model | StatefulSet + 1Gi PVC |
| MinIO 2025.4 | `dev` | Catalog media (`catalog-media`); Circulation audit anchors (`audit-anchors`) | StatefulSet + 1Gi PVC |
| Vault dev server | `dev` | Members Transit key `members-pii` | Deployment (in-memory; re-seed on restart, `seed-vault.sh`) |
| Mailpit v1.35.1 | `mailpit` | Notifications SMTP sink + web/API UI via Kong `/mailpit` | Deployment |
| Keycloak 26 | `dev` | Identity/OIDC | Deployment; DB on shared Postgres |

Consistency: service-local ACID transactions with outbox/inbox for at-least-once events and idempotent handlers; saga orchestration for borrow and compensation; Redis lock for hold placement; DB row locks for promotion/expiry/collection and audit chain advisory lock.

## 6. Observability, delivery and platform layers

- **Observability/alerts (tickets 21, 27)**: `platform/observability/` provides toggleable, memory-capped OTel Collector, Prometheus, Grafana, Loki, Tempo (full/lean profiles, Grafana Cloud option), dashboards and service instrumentation (`make observability-up`, `make observability-instrument`); `platform/observability/alerts/` adds Alertmanager + Prometheus rules (service down, high error rate, latency, DLQ offsets, borrow-saga failure/circuit/burn) delivering to Mailpit (`make alerts-up`, `make alerts-scenario`). Docs: `docs/observability.md`.
- **GitOps/canary/supply chain (tickets 22–24)**: `platform/gitops/` ArgoCD app-of-apps + Kustomize overlays/profiles; `platform/delivery/canary/` Argo Rollouts Catalog canary (10→50→100%) with Istio VirtualService/DestinationRule + AnalysisTemplate; `platform/delivery/supply-chain/` Trivy/Syft scan+SBOM, cosign signing/verification, Kyverno `verifyImages` policy and gate scripts. Docs: `docs/gitops.md`, `docs/delivery-canary.md`, `docs/delivery-supply-chain.md`.
- **Resilience/autoscaling (tickets 25–26)**: `platform/resilience/` Istio abort/delay fault manifests + DestinationRule outlier detection/pool limits, fault-injection and pod-kill scenarios; `platform/resilience/autoscaling/` metrics-server + Catalog/BFF HPAs + k6 load script. Docs: `docs/resilience.md`, `docs/autoscaling.md`.
- **Backstage/golden path (tickets 28–29)**: `platform/backstage/` minimal Backstage app config, 20 catalog entities with TechDocs, k8s option, and Reviews-service template/skeleton (`scripts/scaffold-reviews.sh` renders a tested Spring Boot module). Docs: `docs/backstage-idp.md`, `docs/golden-path-scaffolder.md`.
- **Portability/tour (ticket 30)**: `platform/portability/` core/observability/gitops/idp/full Kustomize profiles + GKE zonal / GCS / Cloud SQL / Grafana Cloud swaps; `scripts/tour.sh` runs the 11 guided scenarios with graceful skips. Docs: `docs/portability.md`, `docs/tour.md`, `docs/tour-scenarios.md`.
- **Events reliability (ticket 19)**: idempotency-key replay on borrow/hold/pay; consumer dedup tests; retry topics + DLQ + `DlqInspector`/`make inspect-dlq`/`replay-dlq`.
- **Holds/audit/BFF (tickets 17, 18, 20)**: described above; SPA routes `/loans`, `/holds`, `/fines`, `/notifications`, `/profile`, `/members`, `/audit` all talk only to `/api/bff`.

## 7. Local runtime and operations

- **Host**: Windows 11 + Git Bash; local Podman 6.2 (`podman-machine-default` WSL2 VM, ~10 GB memory via `.wslconfig`); kind v0.33 with `KIND_EXPERIMENTAL_PROVIDER=podman`; kubectl/istioctl/helm/JDK 25/Maven/pnpm on Windows PATH. No separate WSL Ubuntu distro is used.
- **Bring-up**: `make up` creates kind cluster `micro-demo`, local registry `127.0.0.1:5001`, namespaces, Istio ambient + waypoint, Redpanda, Meilisearch, Redis, MinIO, Vault, Mailpit, Postgres init, probe and Kong. `make build` packages all Maven modules (`catalog,search,members,circulation,fines,notifications,bff`) and the frontend. `make deploy` builds/pushes images to the local registry, applies manifests, renders Kong config from Keycloak JWKS + partner key, seeds Vault, rolls every deployment and waits for readiness. `make smoke` verifies namespaces, Kong probe, registry push + in-cluster pull.
- **Dev ingress**: Kong `http://localhost:8000` (`/`, `/api/bff/**`, `/api/catalog/**`, `/api/search/**`, `/api/members/**`, `/api/circulation/**`, `/api/fines/**`, `/api/notifications/**`, `/partner/catalog/**`, `/mailpit/`, `/auth/**`, `/probe`).
- **Tests**: `make test-catalog|search|members|circulation|fines|notifications` (Testcontainers on host via Podman named pipe, JaCoCo ≥ 80%); BFF/contracts via `make test-contracts`; `make test-e2e` Playwright; `make test-mesh`, `make test-vault-pii`, `make check-event-schema`, `make verify-*-events`; platform/delivery static suites via `make test-observability|alerts|resilience|autoscaling|gitops|canary|supply-chain|backstage|scaffolder|portability|tour`.
- **Known limits**: single-node dev cluster (shared Postgres instance with per-service databases; in-memory Vault dev mode; Mailpit sink; optional heavy layers are scripted/static-verified but not all deployed live on the 10 GB VM; generated scaffold skeleton is not in the main Maven reactor).
