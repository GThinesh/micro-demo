Status: ready-for-agent

# Library Microservices Showcase — Spec

## Problem Statement

The user wants a hands-on showcase of microservices architecture built on a library domain, so that they — and anyone they walk through it with — can see every high-level microservices concept working end to end: decomposition, synchronous and asynchronous communication, API gateway, load balancing, service mesh, identity provider, polyglot persistence, crypto and supply-chain security, GitOps, an internal developer platform, observability, and resilience.

Existing demos tend to be either toy CRUD apps that skip the platform concerns, or cloud-hosted setups that assume paid services and more hardware than the user has. The user has a ~16 GB Windows laptop (WSL capped at 5.8 GB today), a Java + TypeScript preference, and a requirement that everything run on free and open-source tooling, local-first, with a documented path to free cloud tiers. They need a single coherent system where each concept is demonstrated by something observable — a trace, a dashboard panel, a killed pod, a canary rollout, a rejected image — rather than YAML that merely exists.

## Solution

A local-first monorepo (`micro-demo`) that runs a complete library platform on a single-node kind Kubernetes cluster inside WSL Ubuntu (raised to ~10 GB) with Podman as the container runtime. Seven Spring Boot 4.2.1 (Java 25 LTS) services implement the library domain — Catalog, Members, Circulation, Fines, Notifications, Search, and a BFF — behind a Kong Gateway, with Keycloak as the identity provider, Istio ambient mesh for zero-trust networking, Redpanda for Kafka-compatible events with Avro schemas, and a polyglot data layer (PostgreSQL, Redis, Meilisearch, MinIO, Mailpit). A React + Vite + TypeScript single-page app gives members and librarians a real UI. Crypto and supply-chain concerns are covered by Vault Transit envelope encryption, Vault dynamic database credentials, SOPS+age, cosign signing, Kyverno admission, Trivy scanning, and a hash-chained audit log. GitOps runs on ArgoCD with Kustomize overlays and Argo Rollouts canaries; CI runs on GitHub Actions; Backstage provides an internal developer platform with a golden-path scaffolder. Lean observability (OpenTelemetry, Prometheus, Grafana, Loki, Tempo) makes every flow visible, and eleven scripted guided scenarios serve as the acceptance checklist and teaching tour. Work proceeds in eight verifiable phases (P0–P7), each ending in a committed, checkable state.

## User Stories

### Library member
1. As a library member, I want to browse the book catalog, so that I can see what the library offers.
2. As a library member, I want to search books by title, author, and subject with relevant results, so that I can find a book quickly.
3. As a library member, I want to view a book's detail page with cover, description, and copy availability, so that I can decide whether to borrow it.
4. As a library member, I want to sign in through the library's login page using OIDC authorization code + PKCE, so that my sessions are handled securely without sharing passwords with the app.
5. As a library member, I want to borrow an available book, so that I get a 14-day loan and the copy is reserved for me.
6. As a library member, I want to see my active loans with due dates, so that I know what I have and when to return it.
7. As a library member, I want to return a book, so that my loan closes and the copy becomes available again.
8. As a library member, I want overdue fines to accrue at ₹5 per day per overdue item, so that late returns have the stated consequence.
9. As a library member, I want to pay my fines, so that I can restore my good standing and borrow again.
10. As a library member, I want to place a hold on a title whose copies are all on loan, so that I am queued for the next available copy.
11. As a library member, I want to see my position in the hold queue, so that I know how long the wait is.
12. As a library member, I want to be notified when a held copy becomes ready for me, with a 3-day pickup window, so that I can collect it in time.
13. As a library member, I want notifications delivered both to an in-app inbox and as email, so that I do not miss them.
14. As a library member, I want to be blocked from borrowing with a clear reason when I am suspended or delinquent, so that I understand why the action failed.
15. As a library member, I want my status to automatically become DELINQUENT when my unpaid fines exceed ₹200, so that borrowing privileges reflect my balance.
16. As a library member, I want my email, phone, and address stored encrypted at rest, so that my personal data is protected.
17. As a library member, I want an expired hold to pass to the next person in the queue, so that the queue keeps moving.

### Librarian
18. As a librarian, I want to add and edit book titles and their copies, so that the catalog reflects the collection.
19. As a librarian, I want to upload cover images and e-book files, so that members see rich book records.
20. As a librarian, I want to register, suspend, and reactivate members, so that I can manage accounts.
21. As a librarian, I want to view loans and process returns on behalf of members, so that the front desk can help.
22. As a librarian, I want to view the hash-chained audit log of circulation events, so that I can trace who did what and when.
23. As a librarian, I want to verify the audit log's integrity on demand, so that I can prove no record was tampered with.
24. As a librarian, I want to trigger a search reindex, so that the search index can be rebuilt after an incident or schema change.

### Administrator
25. As an administrator, I want member, librarian, and admin roles defined as code in the identity provider, so that access control is reproducible.
26. As an administrator, I want loan rules, fine rate, maximum active loans, hold pickup window, and delinquency threshold configurable per environment, so that policies can change without code edits.
27. As an administrator, I want secrets stored encrypted in Git and bootstrap credentials injected securely, so that no plaintext secret ever lands in the repository.
28. As an administrator, I want database credentials to be short-lived and issued dynamically, so that credential leakage has a limited blast radius.
29. As an administrator, I want to manage the realm in Keycloak, so that users and roles are centrally controlled.

### Developer / learner
30. As a developer, I want one command to bring up the kind cluster, local registry, and platform layer, so that I can get a working environment quickly.
31. As a developer, I want togglable Kustomize profiles (core, observability, gitops, IDP) so that the stack fits my machine's memory.
32. As a developer, I want a guided tour document that explains each concept and points to the exact evidence to look at, so that I can learn and teach from it.
33. As a developer, I want eleven scripted scenarios in dev, staging, and prod overlays with expected observable outcomes, so that I can verify the demo works end to end.
34. As a developer, I want distributed traces spanning Kong, BFF, services, and Kafka consumers, so that I can see one borrow request flow through the whole system.
35. As a developer, I want per-service metrics dashboards (requests, errors, latency) and mesh topology views, so that I can observe health and traffic.
36. As a developer, I want to inject 500s and latency into Fines and watch timeouts, retries, the circuit breaker open, and a fallback response, so that I understand resilience patterns.
37. As a developer, I want to kill a service pod and watch traffic reroute via load balancing, so that I see high availability in action.
38. As a developer, I want to run a k6 load test and watch the HPA scale replicas, so that I see autoscaling.
39. As a developer, I want to roll out Catalog v2 as a 10% → 50% → 100% canary, so that I see progressive delivery with traffic shifting.
40. As a developer, I want an unsigned container image rejected at admission while a signed image is admitted, so that I see supply-chain enforcement.
41. As a developer, I want each image's SBOM and vulnerability scan results available, so that I can see the supply-chain evidence.
42. As a developer, I want to watch an outbox row become an event and be consumed idempotently even under duplicate delivery, so that I understand reliable messaging.
43. As a developer, I want to see a failing consumer message land in a retry topic then the DLQ, so that I understand failure handling.
44. As a developer, I want to force a borrow-saga failure and see compensating actions restore stock, so that I understand sagas.
45. As a developer, I want to see search index lag behind catalog writes and then catch up after a rebuild, so that I understand CQRS read models.
46. As a developer, I want to see member PII ciphertext in the database and the envelope key flow through Vault Transit, so that I understand field-level encryption.
47. As a developer, I want to see a member record fail to decrypt when the key is removed, and succeed via the key provider, so that I understand envelope encryption key control.
48. As a developer, I want to tamper with an audit row and watch integrity verification fail, so that I understand hash chaining.
49. As a developer, I want a pod outside the mesh to be denied when calling a service, so that I see strict mTLS enforced.
50. As a developer, I want to see a request rejected with 401 for a bad token and 429 after exceeding the rate limit, so that I see gateway security policies.
51. As a developer, I want to view OpenAPI docs, proto contracts, and Avro schemas for every service, so that I understand the contracts.
52. As a developer, I want to run the test suites locally (unit, integration, contract, E2E) with one command, so that I can verify my changes.
53. As a developer, I want to run and debug a single service locally with its port forwarded, so that I can iterate quickly.
54. As a developer, I want optional Tilt-based hot reload, so that I can speed up the inner loop when I want it.
55. As a developer, I want every push to run a CI pipeline that checks coverage (≥ 80%), unit and integration tests, contract tests, OpenAPI diffs, Avro compatibility, E2E, load smoke, vulnerability scan, SBOM, signing, and image push, so that quality gates are automatic.
56. As a developer, I want a build order (P0–P7) where each phase ends in a verifiable checkpoint, so that progress is visible and safe.
57. As a developer, I want the library domain glossary and architecture decisions recorded in the repo, so that the vocabulary stays consistent.

### Platform / IDP consumer
58. As a developer using the IDP, I want a Backstage software catalog listing every service with owner, lifecycle, docs link, and dashboard link, so that I can find and understand services.
59. As a developer using the IDP, I want a golden-path template that scaffolds a new Spring Boot service with CI, container build, observability defaults, mesh enrollment, ArgoCD app, and catalog entry, so that new services start production-shaped.
60. As a developer using the IDP, I want to see the catalog entry, ArgoCD application, pipeline, and mesh enrollment appear after scaffolding, so that self-service works end to end.
61. As a developer using the IDP, I want TechDocs for each service, so that documentation lives next to the catalog.

### SRE / operator
62. As an operator, I want ArgoCD to sync desired state from Git into dev, staging, and prod namespaces, so that deployments are GitOps-driven.
63. As an operator, I want manual drift to show as OutOfSync and be revertible from ArgoCD, so that I can detect and correct configuration drift.
64. As an operator, I want to roll back a release from ArgoCD, so that a bad deploy can be undone quickly.
65. As an operator, I want alerts for borrow-saga failure rate, circuit open, and SLO error-budget burn delivered to a visible sink, so that problems surface.
66. As an operator, I want each service to expose health and readiness endpoints and be load-balanced only when ready, so that rolling updates do not drop traffic.
67. As an operator, I want daily audit anchors written to object storage, so that the audit chain cannot be silently rewritten.

### Security reviewer
68. As a security reviewer, I want every service to validate JWTs independently and every hop to be mTLS-protected, so that there is no implicit trust inside the network.
69. As a security reviewer, I want events to carry actor, correlation ID, trace context, and schema version, so that async flows are attributable and traceable.
70. As a security reviewer, I want the schema registry to reject incompatible event schema changes in CI, so that consumers never break silently.
71. As a security reviewer, I want partner API access through the gateway authenticated with API keys and rate limiting, so that external integrations are controlled.

### Portability
72. As a developer, I want documented configuration swaps to free cloud tiers (GKE zonal free-tier cluster, GCS, Cloud SQL) and Grafana Cloud free tier telemetry, so that the demo can move to the cloud without paid services.

## Implementation Decisions

### Delivery approach
- Local-first, free/open-source only. Eight phases, each ending in a verifiable checkpoint and commits: P0 tooling and repo scaffold; P1 platform foundation; P2 core services; P3 frontend; P4 GitOps and CI/CD; P5 security, resilience, autoscaling; P6 Backstage IDP; P7 scenarios, dashboards, alerts, docs, demo script.
- Machine budget is a first-class constraint: host 15.8 GB RAM / 8 cores; the Podman WSL2 machine is sized to ~10 GB via `.wslconfig`; kind runs on the local Podman machine on Windows (`KIND_EXPERIMENTAL_PROVIDER=podman`); Kustomize profiles/components let `core` run alone and optional layers (observability, gitops, IDP) toggle.
- Repository initialized as a standalone public GitHub repo `GThinesh/micro-demo` from the currently empty folder nested inside northern-radar; it becomes its own git repository with GitHub Actions and GHCR.

### Technology stack
- Backend: Spring Boot 4.2.1 on Temurin Java 25 LTS, virtual threads, Maven multi-module monorepo, per-service memory caps (~256–320 MiB, `-XX:MaxRAMPercentage=70`). No Eureka, no Spring Cloud Gateway — the mesh and gateway own discovery and routing.
- Frontend: React + Vite + TypeScript SPA (TanStack Query, oidc-client-ts with PKCE), served as static files by nginx in-cluster behind Kong.
- Edge gateway: Kong Gateway OSS in DB-less declarative mode: routing, JWT validation, rate limiting, key-auth for a partner API.
- Identity: Keycloak, realm-as-code, roles `member`, `librarian`, `admin`; offline-first local instance with tight heap; Zitadel/Auth0 free cloud as documented swaps.
- Service mesh: Istio ambient mode (ztunnel per node, waypoint per namespace for L7 features): STRICT mTLS, VirtualService traffic splitting, fault injection, retries/timeouts, telemetry.
- Event bus: Redpanda single node (Kafka API) with schema registry; Avro schemas for events with BACKWARD compatibility enforced in CI. Topics: `catalog.events`, `members.events`, `circulation.events`, `fines.events`, `notifications.commands`, plus retry topics and DLQs.
- Event envelope: `eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion` plus payload.
- Data: single PostgreSQL 16 instance with one database and role per service (documented demo compromise vs one database per service), Redis (cache-aside for catalog, distributed lock for hold placement), Meilisearch (search read model), MinIO (covers, e-books, audit anchors), Mailpit (SMTP sink).
- Secrets/crypto: Vault dev server as KEK provider (Transit) and dynamic database credentials (Database secrets engine) synced by External Secrets Operator; SOPS+age for bootstrap secrets committed to Git; cosign key-based signing (key in GitHub Secrets, local key git-ignored); Kyverno `verifyImages` admission; Trivy scan + Syft SBOM in CI.
- GitOps/CI: GitHub Actions (JaCoCo ≥ 80% gate, unit + Testcontainers integration, Pact contract tests, OpenAPI diff, Avro compatibility, Playwright E2E, k6 load smoke, Trivy, Syft, cosign, push to GHCR); ArgoCD app-of-apps; Kustomize overlays `dev`/`staging`/`prod` namespaces on the single cluster; Argo Rollouts canary with Istio traffic split; documented GKE free-tier overlay.
- IDP: Backstage minimal plugin set (Catalog, Scaffolder, TechDocs) running as a host Node process to stay outside the WSL memory cap; golden-path template scaffolds a "Reviews" service.
- Observability: OTel Collector + Prometheus + Grafana + Loki + Tempo, lean and memory-capped; optional second OTel pipeline to Grafana Cloud free tier; 2–3 Alertmanager rules (borrow-saga failure rate, circuit open, SLO burn) with notification visible in Mailpit/webhook.
- DevEx: repo scripts/Makefile are source of truth (`make up`, `make deploy`); Tilt optional.

### Domain model and rules
- `Book` (bibliographic title) and `Copy` (physical item) are separate entities; a book has a cover and optional e-book in object storage; default 3 copies per title.
- Member statuses: `ACTIVE`, `SUSPENDED`, `DELINQUENT` (automatic when unpaid fines exceed ₹200); librarians can suspend/reactivate.
- Rules (configurable): 14-day loan; max 5 active loans per member; overdue fine ₹5/day per item; hold pickup window 3 days; hold queue FIFO.
- Entities: Book, Copy, Member, Loan, Hold, Fine, Payment, Notification, AuditRecord.

### Services and responsibilities
- **Catalog**: books and copies, stock levels, cover/e-book storage in MinIO, Redis cache-aside; REST + OpenAPI 3.1; gRPC `ReserveCopies` and `ReleaseCopies`; produces `catalog.events`; emits outbox rows in its own database.
- **Members**: member accounts and PII; envelope encryption of email, phone, address (per-record DEK wrapped by Vault Transit KEK); produces `members.events`; REST.
- **Circulation**: loans, returns, holds/waitlist; borrow-saga orchestrator with persisted state machine; gRPC client of Catalog; Redis distributed lock for hold placement; SHA-256 hash-chained audit log of circulation events with daily anchor to MinIO and an integrity-verify endpoint; produces `circulation.events`; REST.
- **Fines**: fine accrual scheduler, payment recording, delinquency threshold events; consumes return events; produces `fines.events`; REST; target of fault-injection scenario.
- **Notifications**: consumes events and commands, writes member inbox, sends email via Mailpit; REST inbox API.
- **Search**: CQRS read model; consumes `catalog.events` into Meilisearch; search API and rebuild endpoint; exposes index lag metric.
- **BFF**: Spring Boot aggregation layer for the SPA, calling Catalog, Circulation, Fines, Notifications over the mesh; OAuth2 client.
- **Frontend SPA**: catalog browse/search, book detail, login, my loans, borrow/return, holds, fines, notifications inbox, librarian catalog/manage views, audit log view.
- **Sync contracts**: REST + OpenAPI 3.1 everywhere except the Circulation→Catalog gRPC path; message schemas in Avro; APIs documented via springdoc.
- **Messaging mechanics**: transactional outbox per producer with a poller publishing to Redpanda; idempotency keys on commands; consumer inbox/dedup table; retry topics + DLQ; payment/notification consumers idempotent.
- **Saga patterns**: orchestration in Circulation for borrow — check member, check fines, reserve copies (gRPC), create loan; compensations release copies / cancel loan on failure (e.g., unpaid fine, suspended member, reserve failure). Choreography for return → fine accrual → notification and hold-ready → notification flows.

### Security, crypto, supply chain
- Kong validates JWT and applies rate limits and API-key auth for a partner route; every service independently validates JWT using Keycloak JWKS (defense in depth); role-based authorization for member/librarian/admin operations.
- Service-to-service identity is the mesh mTLS identity (SPIFFE); STRICT PeerAuthentication, non-mesh callers denied; internal-only endpoints require mesh identity.
- Async events carry the acting user claim; system-originated events carry a service-account actor.
- PII fields encrypted at the application layer with AES-256-GCM envelope encryption; per-record DEK wrapped by Vault Transit; decryption requires Vault.
- Dynamic Postgres credentials issued by Vault Database secrets engine and synced by ESO; static bootstrap secrets SOPS+age encrypted in Git.
- Audit log entries hash-chain previous hash + canonical record; verifier endpoint recomputes the chain; daily anchor stored in MinIO.
- Images built in CI, scanned with Trivy, SBOM generated with Syft, signed with cosign, pushed to GHCR, verified at admission by Kyverno; unsigned images rejected.

### Observability, resilience, GitOps, IDP
- Signals: metrics (RED per service, saga metrics, circuit state, consumer lag, search index lag), structured JSON logs, distributed traces (W3C `traceparent` propagated over HTTP, gRPC, and Kafka headers).
- SLOs/alerts: borrow-saga failure rate, circuit-open state, error-budget burn to Alertmanager with a visible notification sink.
- Resilience: Istio fault injection (HTTP 500 and 2 s delay into Fines), timeouts/retries, Resilience4j circuit breaker in the caller with fallback response; pod kill exercises load balancing; HPA scales under k6 load.
- Traffic management: Catalog v2 canary via Argo Rollouts + Istio VirtualService at 10% → 50% → 100%.
- GitOps: ArgoCD app-of-apps; Kustomize overlays per environment namespace (dev, staging, prod on one cluster); drift detection and rollback demonstrated.
- IDP: Backstage catalog entities for all services; golden-path template scaffolds "Reviews" (Spring Boot service with CI workflow, Dockerfile, observability defaults, mesh enrollment, ArgoCD Application, catalog-info, TechDocs skeleton); after scaffold, repo, pipeline, ArgoCD app, and catalog entry appear.
- Cloud portability: documented overlay/config swaps for GKE zonal free-tier cluster, GCS (S3-compatible MinIO swap), Cloud SQL (Postgres swap), Grafana Cloud free tier telemetry.

### Acceptance scenarios (observable)
1. Borrow saga happy path and unpaid-fine/suspended-member compensation with stock released.
2. Return then fine accrual then notification.
3. Hold/waitlist: return triggers next hold ready and notification, FIFO order.
4. CQRS search index lag visible, then rebuild catches up.
5. PII stored encrypted; Vault Transit key flow; audit row tamper makes verification fail.
6. OIDC login; JWT validated at Kong and services; role checks; 429 on rate limit.
7. STRICT mTLS proof (non-mesh pod denied); Catalog v2 canary 10 → 50 → 100%.
8. Fault injection into Fines → timeout/retry/circuit open/fallback; pod kill reroutes; HPA under k6.
9. Signed image admitted, unsigned rejected by Kyverno; SBOM present; SOPS-encrypted secret material.
10. GitOps: overlay change syncs via ArgoCD; drift shows OutOfSync; rollback from ArgoCD works.
11. Backstage scaffolder creates Reviews service → repo, CI, ArgoCD app, catalog entry appear.

### Repository structure (conceptual)
Monorepo areas: backend services (multi-module build), frontend SPA, platform manifests/charts (kind, Istio, Kong, Keycloak, data stores, observability, Vault, Kyverno, ArgoCD, Backstage), contracts (OpenAPI, proto, Avro), GitOps applications and environment overlays, scenario scripts, developer scripts/Makefile, docs (architecture, glossary, ADRs, guided tour), E2E tests, and load tests.

## Testing Decisions

- **What makes a good test**: tests assert externally observable behavior at a module or system boundary — HTTP/gRPC responses, emitted events, database outcomes, UI state, cluster admission decisions — never internal class structure, private methods, or framework wiring. Tests should fail when the behavior breaks and keep passing when internals are refactored.
- **Primary system seam (highest seam)**: the gateway/HTTP edge plus Keycloak-issued tokens. End-to-end journeys (Playwright against the SPA; API scenario tests; k6 load; resilience and canary scripts) drive the deployed system through Kong. Async flows are asserted by their observable outcomes at the edge (e.g., return → fine appears; hold ready → notification in inbox), not by sniffing Kafka internals.
- **Contract seams**: Pact consumer-driven contract tests at service boundaries (BFF → services; Circulation → Catalog gRPC), OpenAPI diff checks against committed specs, and Avro schema BACKWARD-compatibility checks at the event schema boundary. These are the seams where independently deployable modules meet.
- **Component seams (per module)**: each service is tested through its own public API (its REST/gRPC endpoints and its produced events) with real dependencies provided by Testcontainers (PostgreSQL, Redpanda, Redis, Meilisearch, MinIO). Pure domain logic — borrow-saga state machine, fine calculation, envelope encryption, hash-chain and verifier, hold queue ordering — is tested through the owning module's public API with no mocks of the logic itself.
- **Platform policy seams (behavioral probes)**: cluster-level checks issued as scripts — a non-mesh pod calling a service is denied; an unsigned image is rejected by admission; ArgoCD reports drift and sync; canary weights change; HPA scales. These assert platform behavior, not YAML content.
- **Template seam**: the Backstage golden-path output is validated by generating a service and running its generated test suite and deploy pipeline.
- **Coverage and prior art**: greenfield repo — no prior art exists; the Catalog service established the reference patterns (unit + Testcontainers integration + Pact provider + E2E journey) that subsequent services copy. JaCoCo enforces ≥ 80% line coverage per service module; Playwright covers the main member journey; k6 covers load smoke for HPA and canary.

## Out of Scope

- Multi-region, disaster recovery, backup/restore drills, and cost analysis (documented as concepts only).
- Production hardening beyond demo needs: HA control planes, production-mode Vault with persistent storage, real payment gateway integration, real SMTP deliverability, DRM for e-books, real mobile apps.
- GraphQL, external workflow engines (Camunda/Temporal), Debezium CDC as a built part (documented stretch), multi-cluster topology, SAML, advanced OAuth2 token exchange beyond gateway + service JWT validation, full Backstage plugin ecosystem.
- Actual cloud deployment automation for GCP/Oracle free tiers — only documented overlays and config swaps.
- Offline-local Gitea CI and Skaffold as primary tooling (documented alternatives only).

## Further Notes

- Tooling to install in P0: Temurin JDK 25, kubectl, helm, kind, istioctl, argocd CLI, k6, sops, age, cosign, syft, trivy (winget/choco or direct binaries); Podman machine memory raised to ~10 GB via `.wslconfig`; kind uses the local Podman machine on Windows.
- Current environment facts: `gh` CLI not installed; Docker daemon not running; Podman machine exists (2 GB default, WSL-based) and WSL Ubuntu is present; host has ~3.3 GB free RAM at session start (user should close heavy apps before running the full profile).
- Vault dev mode is in-memory: seeding of Transit key, database engine config, and policies must be automated and re-run on restart; this is a documented demo tradeoff.
- Single PostgreSQL instance with per-service database and role is a deliberate resource tradeoff; the spec and docs must call out that one-database-per-service (or schema-per-service with separate roles) is the production posture.
- The repo currently sits as an empty folder inside the unrelated `northern-radar` repository; P0 initializes it as a separate git repository and pushes to a new public GitHub repo `GThinesh/micro-demo`.
- Issue tracker is configured as local markdown (`.scratch/<feature>/`), configured via `docs/agents/issue-tracker.md`; this spec lives at `.scratch/library-microservices-demo/spec.md` with status `ready-for-agent`.
