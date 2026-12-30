# Glossary — Library Microservices Showcase

The vocabulary used across the spec, services, UI, contracts and docs. When a
term is used in code, tests or tickets it means what is defined here.

## Library domain

| Term | Meaning | Avoid / notes |
|---|---|---|
| **Book** | A bibliographic title (`catalog` service). Has title, author, subject, ISBN and optional cover/e-book objects. | Not a physical item — see **Copy**. |
| **Copy** | A physical item of a **Book** (`catalog` service), with its own id, barcode/label and availability. A book defaults to 3 copies. | "book copy" only when disambiguating from the title. |
| **Member** | A library account (`members` service) with status `ACTIVE`, `SUSPENDED` or `DELINQUENT` and PII (email, phone, address) stored encrypted. | Status values are uppercase enums exactly as named. |
| **Loan** | An active or returned borrowing of a **Copy** by a **Member** (`circulation` service). `ACTIVE` → `RETURNED`; default 14-day due date; max 5 active loans per member. | Not "reservation". |
| **Hold** | A queue entry for a **Book** whose copies are all on loan (`circulation` service). Status `WAITING` → `READY` → `FULFILLED` or `EXPIRED`; FIFO via `queue_seq`; READY holds have a 3-day pickup window. | Also called "waitlist" in prose; code uses Hold. |
| **Fine** | An amount owed by a **Member** for overdue days on a **Loan** (`fines` service), ₹5 per overdue day per item by default. Status accrues until `PAID`. | Fine rate/threshold are configurable; do not hardcode in prose. |
| **Payment** | Paying a **Fine** in full (`POST /api/fines/{id}/pay`, idempotent). | No partial payments in this demo. |
| **Notification** | A member-facing message in the in-app inbox, delivered as email through Mailpit (`notifications` service). Rendered from events (`fine.accrued`, `loan.borrowed`, `hold.ready`, …). | Payloads are PII-free; contact details are resolved at delivery time. |
| **AuditRecord** | A row in the `circulation` audit log: contiguous `seq`, event metadata, canonical payload, `prev_hash`, `hash`. Appended in a SHA-256 hash chain from the genesis hash. | "audit row" in prose; never edit rows outside the tamper demo. |
| **Delinquency threshold** | Unpaid fines above ₹200 automatically mark a Member `DELINQUENT` (`fine.delinquent` event), blocking borrowing until paid and reactivated. Configurable policy. | Boundary is strict (more than ₹200); ₹200 alone is not delinquent. |

## Domain rules and flows

| Term | Meaning |
|---|---|
| **Borrow saga** | Orchestrated saga in `circulation` with persisted state: `STARTED` → `MEMBER_VERIFIED` → `COPIES_RESERVED` → `LOAN_CREATED` → `COMPLETED`; failure paths go through `FAILED` or `COMPENSATING` → `COMPENSATED`. Checks member status/loans/fines, reserves copies via Catalog gRPC `ReserveCopies`, creates the loan. |
| **Compensation** | The compensating action when a borrow fails after reserving copies (e.g. unpaid fine, suspended member, Fines unavailable, reserve failure): release copies via `ReleaseCopies`, cancel the loan, record `COMPENSATING`/`COMPENSATED` and restore stock. |
| **Choreography** | Event-driven flows without a central orchestrator: return → `loan.returned` → Fines accrues `fine.accrued` → Notifications writes inbox + email; hold-ready → `hold.ready` → Notifications. |
| **Hold-ready** | When a return releases a copy and a `WAITING` hold exists, the next hold becomes `READY` with a reserved copy and 3-day pickup window (`hold.ready` event). |
| **Hold expiry** | A `READY` hold past `expires_at` becomes `EXPIRED`, releases its copy and promotes the next `WAITING` hold (`hold.expired` / `hold.ready`). |
| **Collect** | A member turns a `READY` hold into a **Loan** (`POST /api/circulation/holds/{id}/collect`), running the same borrow checks/saga against the reserved copy; hold becomes `FULFILLED`. |
| **CQRS read model** | Search is a separate read model: `search` consumes `catalog.events` into Meilisearch; `search.index.lag` exposes unconsumed events; `POST /api/search/books/reindex` rebuilds. |
| **Cache-aside** | Catalog reads check Redis first, fall back to PostgreSQL and populate Redis; writes invalidate list/detail cache entries (`catalog.cache.gets` metrics). |
| **Outbox** | Transactional outbox table written in the same database transaction as the domain change; a poller publishes registry-framed Avro events to Kafka topics (`catalog.events`, `members.events`, `circulation.events`, `fines.events`). |
| **Event envelope** | Common Avro envelope: `eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion`, `payload`. |
| **Dedup inbox** | `processed_event` table (or unique source-event columns) that makes consumers idempotent under duplicate delivery. |
| **Idempotency key** | Optional `Idempotency-Key` header on borrow/hold/pay commands; the first request claims the key and stores the response, repeats return the stored outcome. |
| **Retry topic / DLQ** | Fines' `circulation.events` consumer forwards handler failures to `circulation.events.retry` and, after max attempts or poison bytes, to `circulation.events.dlq`; `scripts/inspect-dlq.sh` inspects/replays. |
| **Borrow/PII envelope encryption** | Members encrypts email/phone/address with per-record AES-256-GCM DEKs; the DEK is wrapped by the Vault Transit `members-pii` key (`pii_wrapped_key`). Disabling the key version makes reads fail (503) until restored. |
| **Hash chain** | `AuditRecord.hash = SHA-256(seq + prev_hash + event_type + aggregate_type + aggregate_id + actor + occurred_at + payload)`; the verifier recomputes it and identifies a tampered position/record. |
| **Audit anchor** | Daily JSON `{"date","chainHead","recordCount","anchoredAt"}` written to the `audit-anchors` bucket (`audit-anchors/<YYYY-MM-DD>.json`) in MinIO or GCS. |

## Platform, delivery and operations

| Term | Meaning |
|---|---|
| **Bounded context** | One independently deployable service owning its data and API: Catalog, Members, Circulation, Fines, Notifications, Search, BFF. |
| **BFF** | Backend-for-Frontend (`services/bff`, `/api/bff`): aggregates Catalog, Circulation, Fines and Notifications for the SPA, validates JWTs, proxies SPA calls, forwards `Authorization`/`Idempotency-Key`/`traceparent`. |
| **Kong** | DB-less declarative API gateway (`platform/kong.yaml`): routing, JWT validation on catalog writes, rate limiting, partner API key-auth. |
| **Mesh / ambient mode** | Istio ambient service mesh (ztunnel per node, `dev` waypoint for L7); namespace `dev` enrolled with STRICT `PeerAuthentication`. |
| **mTLS / SPIFFE** | Mutual TLS between mesh workloads with SPIFFE identities; non-mesh pods calling `dev` services are denied. |
| **Waypoint** | Per-namespace L7 Envoy proxy (`dev/waypoint`) in ambient mode for HTTP policies, canary traffic splits and telemetry. |
| **Circuit breaker / fallback** | Resilience4j breaker in Circulation around the Circulation → Fines call with timeout/retries; when Fines fails or is slow the borrow returns a defined fallback (`503`) and compensates stock; state exposed as a metric. |
| **Fault injection** | Istio VirtualService faults into Fines (HTTP 500 abort or 2-second delay) used to demonstrate resilience. |
| **Canary** | Argo Rollouts `Rollout catalog` plus Istio VirtualService traffic weights at 10% → 50% → 100%; abort reverts to v1. |
| **HPA** | Kubernetes HorizontalPodAutoscaler targeting Catalog/BFF; scales replicas under k6 load and settles back. |
| **GitOps** | ArgoCD app-of-apps syncing desired state from Git; Kustomize overlays per environment (`dev`, `staging`, `prod` namespaces on one cluster). |
| **Drift / OutOfSync** | State in the cluster diverging from Git; ArgoCD shows `OutOfSync` and sync reverts it; rollback restores a previous revision. |
| **Profile** | Kustomize overlay bundle toggling optional layers to fit the memory budget: `core`, `observability`, `gitops`, `idp`, `full`, plus the `gke` cloud overlay (`platform/portability/profiles`). |
| **Layer** | Optional stack added to core: observability (OTel/Prometheus/Grafana/Loki/Tempo), gitops (ArgoCD), idp (Backstage host process). |
| **IDP / Backstage** | Internal developer portal (`platform/backstage`, host Node process) with Catalog, TechDocs and Scaffolder; catalog entities for every service. |
| **Golden path / Reviews** | Backstage Software Template that scaffolds the "Reviews" Spring Boot service with CI, Dockerfile, observability defaults, mesh enrollment, ArgoCD Application, catalog-info and TechDocs. |
| **Cloud swap** | Configuration-only replacement for a local dependency in the free-tier cloud overlay: GCS for MinIO, Cloud SQL (via Cloud SQL Auth Proxy) for PostgreSQL, Grafana Cloud free tier for telemetry, GKE zonal free-tier cluster. |
| **SOPS + age** | Bootstrap secret material encrypted in Git with SOPS using age keys; decrypted at deploy/bootstrap only. |
| **SBOM / cosign / Trivy** | Supply-chain evidence per image: Syft SBOM, cosign key-based signature, Trivy vulnerability scan; Kyverno `verifyImages` admits signed images and rejects unsigned ones. |
| **OIDC / PKCE** | SPA uses Authorization Code + PKCE against Keycloak realm `library`; Kong and every service validate the issuer/JWKS independently. |
| **Contract / Pact** | Consumer-driven contract tests in `contracts/pact/` for BFF→services REST and Circulation→Catalog gRPC; Avro schemas are BACKWARD compatible in the schema registry; OpenAPI 3.1 documents REST APIs. |
