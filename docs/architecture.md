# Architecture Overview (seed)

This is the seed architecture for the library microservices showcase. It summarizes the decisions in [the spec](../.scratch/library-microservices-demo/spec.md); as implementation lands, this document will grow with the concrete topology and links to ADRs.

## System shape

```
Browser (SPA) ──▶ Kong API Gateway ──▶ BFF ──▶ Catalog / Circulation / Fines / Notifications / Members / Search
                                  │
                                  └── partner API (key-auth, rate-limited)
Keycloak (OIDC + PKCE, roles: member, librarian, admin)
Istio ambient mesh (ztunnel + waypoint, STRICT mTLS) for all east-west traffic
Redpanda (Kafka API) + schema registry (Avro) for asynchronous events
```

## Bounded contexts

| Service | Responsibility | Store | Sync interface | Async |
|---|---|---|---|---|
| Catalog | Books, Copies, stock, covers/e-books | PostgreSQL, Redis (cache-aside), MinIO | REST + gRPC (`ReserveCopies`, `ReleaseCopies`) | produces `catalog.events` (outbox) |
| Members | Member accounts, statuses, PII | PostgreSQL, Vault Transit (envelope encryption) | REST | produces `members.events` |
| Circulation | Loans, returns, holds, borrow-saga orchestrator, hash-chained audit log | PostgreSQL, Redis (hold lock), MinIO (audit anchor) | REST, gRPC client of Catalog | produces `circulation.events` |
| Fines | Overdue accrual, payments, delinquency threshold | PostgreSQL | REST | consumes circulation events, produces `fines.events` |
| Notifications | Member inbox, email via Mailpit | PostgreSQL, Mailpit | REST (inbox) | consumes events/commands |
| Search | CQRS read model for catalog search | Meilisearch | REST (search, rebuild) | consumes `catalog.events` |
| BFF | Aggregates Catalog, Circulation, Fines, Notifications for the SPA | none | REST | none |

## Domain rules (defaults, configurable)

- Book (bibliographic title) and Copy (physical item) are separate entities; 3 copies by default.
- Member statuses: `ACTIVE`, `SUSPENDED`, `DELINQUENT` (automatic when unpaid fines exceed ₹200).
- 14-day loan; max 5 active loans; ₹5/day overdue fine per item; 3-day hold pickup window; FIFO hold queue.

## Communication and consistency

- REST + OpenAPI 3.1 for all synchronous APIs, except the Circulation → Catalog gRPC path.
- Events use a common envelope: `eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion`; Avro schemas are BACKWARD-compatible.
- Transactional outbox per producer; consumer inbox deduplication; idempotency keys on commands; retry topics and DLQ.
- Borrow is an orchestrated saga in Circulation with persisted state and compensations (copy release, loan cancellation). Return-to-fine-to-notification and hold-ready flows are choreographed.

## Security and crypto

- Keycloak OIDC; the SPA logs in with Authorization Code + PKCE. Kong validates JWTs at the edge; every service validates independently.
- Mesh mTLS (SPIFFE identities) with STRICT PeerAuthentication.
- Member PII encrypted at the application layer with AES-256-GCM per-record data keys wrapped by a Vault Transit key encryption key.
- Short-lived PostgreSQL credentials from Vault's Database secrets engine, synced by External Secrets Operator; bootstrap secrets encrypted with SOPS + age.
- Images scanned (Trivy), SBOM (Syft), signed (cosign), and admitted only when verified (Kyverno `verifyImages`).
- Circulation activity forms a SHA-256 hash chain with a daily anchor in MinIO and a verifier endpoint.

## Platform and delivery

- Single-node kind cluster on local Podman (Windows host, `podman-machine-default` WSL2 machine) with `dev`, `staging`, and `prod` namespaces.
- Kustomize overlays per environment; ArgoCD app-of-apps; Argo Rollouts + Istio VirtualService for Catalog v2 canary (10% → 50% → 100%).
- GitHub Actions CI: Maven build, unit/Testcontainers/coverage ≥ 80%, Pact contract tests, OpenAPI diff, Avro compatibility, Playwright E2E, k6 smoke, scan, SBOM, sign, push to GHCR.
- Backstage provides the internal developer portal (Catalog, Scaffolder, TechDocs) with a golden-path template for new Spring Boot services.
- Observability: OpenTelemetry Collector, Prometheus, Grafana, Loki, Tempo (memory-capped, toggleable layer), with `traceparent` propagated across HTTP, gRPC, and Kafka.

## Environments and portability

- Profiles toggle `core`, `observability`, `gitops`, and IDP layers to fit the machine budget.
- Documented config swaps target free cloud tiers: GKE zonal free-tier cluster, GCS for MinIO, Cloud SQL for PostgreSQL, Grafana Cloud free tier for telemetry.

## Local runtime

The local demo runs on the Windows host with **local Podman**: `kind` uses the experimental Podman provider against the running `podman-machine-default` WSL2 machine. The Makefile and `scripts/` invoke `bash`, `podman`, `kind`, `kubectl` and `istioctl` directly from Git Bash instead of a separate WSL Ubuntu distro. See the Quickstart in [README.md](../README.md).
