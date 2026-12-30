# Guided tour: from one borrow request to the whole platform

This repository is a teaching showcase. Every microservices concept is paired
with something you can observe: an HTTP response, a trace, a dashboard panel,
a killed pod, a canary weight, a rejected image, or a tampered audit row.
This guide explains each concept from [the spec](../.scratch/library-microservices-demo/spec.md)
and points to the exact command, dashboard, trace, or UI evidence. The
scenario-by-scenario index (with run commands and the current pass status
dated 2026-12-30) lives in [docs/tour-scenarios.md](tour-scenarios.md).

## How to use this tour

```bash
scripts/tour.sh check            # toolchain, cluster/Kong, optional-layer matrix
scripts/tour.sh list             # 11 acceptance scenarios, slugs, prerequisites, status
scripts/tour.sh demo             # presenter walk: doctor -> up -> smoke -> build -> deploy -> 1..11
scripts/tour.sh demo --skip-setup  # already deployed? walk the 11 scenarios only
scripts/tour.sh 5                # single scenario by number (or slug, e.g. pii-audit)
```

The runner prints the exact command it runs, the `[ok]`/`[failed]`/`[skip]`
result of each sub-step, and a summary. Optional layers that are not deployed
(observability, GitOps, IDP, canary, Kyverno, HPA) are skipped with the command
to enable them, so the tour always walks the deployed core stack end to end.
`--dry-run` prints the commands/evidence for a scenario without touching the
cluster. Profiles and layer toggles are described in
[docs/portability.md](portability.md).

Start a local presenter session with:

```bash
make doctor && make up && make smoke && make build && make deploy
```

Then open `http://localhost:8000/` (SPA behind Kong). Dev-only demo users:
`member1` / `member-demo-pass`, `librarian1` / `librarian-demo-pass`,
`admin1` / `admin-demo-pass` (never reuse outside the demo).

## Concepts mapped to evidence

| Concept (from the spec) | Where it lives | How to see it working |
|---|---|---|
| **Decomposition / bounded contexts** | `services/{catalog,members,circulation,fines,notifications,search,bff}`, `frontend/` | `ls services/`; `GET http://localhost:8000/api/bff/home` aggregates Catalog, Circulation, Fines and Notifications; each service exposes OpenAPI 3.1 (`/api/catalog/v3/api-docs`, `/api/search/...`, `/api/members/v3/api-docs`, `/api/circulation/v3/api-docs`, `/api/fines/v3/api-docs`, `/api/notifications/v3/api-docs`); Backstage catalog lists them all (scenario 11) |
| **Synchronous communication & contracts** | REST everywhere + Circulation → Catalog gRPC (`contracts/proto/catalog.proto`); `contracts/pact/` | `make test-contracts` runs consumer-driven Pact tests for BFF→services REST and Circulation→Catalog gRPC; Swagger UI at `/api/catalog/swagger-ui/index.html`; `make test-circulation` exercises the real gRPC inventory client; scenario 1 |
| **Asynchronous communication & reliable messaging** | Redpanda (Kafka API) + schema registry, `contracts/avro/*.avsc`, transactional outbox + dedup inbox, retry/DLQ | `make verify-events`, `make verify-member-events`, `make verify-circulation-events`, `make verify-fines-events` decode live Avro records; `make check-event-schema` proves BACKWARD rejection (`409`); `make inspect-dlq` / `make replay-dlq` inspect/replay `circulation.events.dlq`; scenarios 2 and 3 for choreography |
| **API gateway** | Kong DB-less declarative (`platform/kong.yaml`) behind NodePort `localhost:8000` | `curl http://localhost:8000/probe` → 200; anonymous catalog write → `401`; 60-request burst in `catalog.spec.ts` → `429` then recovery; partner route requires `X-API-Key`; scenario 6 (`scripts/tour.sh 6`) |
| **Identity provider & OIDC** | Keycloak `library` realm as code (`platform/keycloak/realm.json`), roles `member`/`librarian`/`admin`; SPA uses Authorization Code + PKCE; JWTs validated at Kong and independently in every service | Sign in at `http://localhost:8000/`; discovery at `/auth/realms/library/.well-known/openid-configuration`; `POST /api/catalog/books` anon → `401` (Kong), member token `GET /api/fines` → `403` (service), librarian → `200`; Playwright `catalog.spec.ts`/`members.spec.ts`; scenario 6 |
| **Service mesh & zero trust** | Istio ambient (ztunnel + `dev` waypoint), STRICT `PeerAuthentication` (`platform/istio.yaml`) | `make test-mesh` (`scripts/mesh-proof.sh`) proves a non-mesh pod is denied while a mesh pod reads Catalog, and scrapes `mutual_tls` traffic with SPIFFE identities; manual: `istioctl ztunnel-config workloads`, waypoint/ztunnel metrics; scenario 7 |
| **Load balancing & high availability** | Kubernetes Services in front of replicas (Catalog/BFF 2+), Istio outlier detection (`platform/resilience/catalog-resilience.yaml`) | `scripts/resilience-pod-kill.sh catalog` streams requests through Kong while deleting a Catalog pod and asserts 0 failures; `kubectl -n dev get pods -l app=catalog`; scenario 8 |
| **Polyglot persistence** | PostgreSQL 16 (one database/role per service), Redis (cache-aside + hold lock), Meilisearch (search read model), MinIO (covers, e-books, audit anchors), Mailpit (SMTP sink), Redpanda | Postgres: `kubectl -n dev exec statefulset/postgres -- psql -U postgres -l`; Redis: `GET /api/catalog/actuator/metrics/catalog.cache.gets?tag=result:hit` and `make test-catalog` cache-aside test; Meilisearch: search UI/API + `search.index.lag` metric and `POST /api/search/books/reindex` (scenario 4); MinIO: upload cover/e-book on a book detail page and `GET /api/catalog/books/{id}/cover`; Mailpit UI `/mailpit/`; scenarios 2-4 |
| **CQRS read model** | Search service consumes `catalog.events` into Meilisearch; `IndexLagMetrics` exposes `search.index.lag`; rebuild endpoint | `scripts/tour.sh 4` (Playwright `search.spec.ts`): create a book, watch it lag, reindex, see it become searchable; `curl http://localhost:8000/api/search/actuator/metrics/search.index.lag`; `GET /api/search/books/reindex`; `make test-search` |
| **Crypto & envelope encryption** | Vault Transit `members-pii` KEK wraps per-record AES-256-GCM DEKs (`pii_wrapped_key`); ciphertext columns in `members`; Vault dev mode seeded by `make seed-vault` | `scripts/tour.sh 5`: `make test-vault-pii` rotates the key, disables the old version (profile read → `503`), restores it (`200`); `psql -U postgres -d members -c "select username, pii_wrapped_key, email_ciphertext from members"` shows ciphertext; `/api/members/me` returns decrypted PII; `make test-members` |
| **Hash-chained audit log** | Circulation `audit_record` SHA-256 chain, verifier `/api/circulation/audit/verify`, daily MinIO anchor | `scripts/tour.sh 5` tampers the latest row payload via SQL, sees `valid=false` with position/message, restores it and sees `valid=true`; UI `/audit` Verify integrity + Write MinIO anchor; anchors in MinIO bucket `audit-anchors`; `make test-circulation` covers tamper/verify |
| **Supply-chain security** | Trivy scan, Syft SBOM, cosign signing (CI, `.github/workflows/ci.yml`), Kyverno `verifyImages` admission, SOPS+age bootstrap secrets | `scripts/tour.sh 9` runs the Kyverno signed/unsigned admission scenario once ticket 24's supply-chain layer is deployed; `cosign verify`, SBOM artifacts and encrypted secret files are the evidence; check `scripts/tour.sh check` for the layer state |
| **Observability** | `platform/observability` (OTel Collector, Prometheus, Grafana, Loki, Tempo, kafka-exporter), dashboards `library-red-mesh` and `library-trace-logs`, `scripts/observability-instrument.sh`, `scripts/observability-up.sh --profile lean|full`, alerts (`scripts/alerts-up.sh`) | Enable the layer, then open Grafana (port-forward `svc/grafana` in `observability`, or use the documented port-forward helper in `docs/observability.md`): RED metrics per service, mesh topology/mTLS panel, one borrow trace spanning Kong → BFF → Circulation → Catalog (gRPC) → Fines → Kafka consumer in Tempo, logs in Loki linked by trace id, alerts in Alertmanager routed to Mailpit (`scripts/alerts-scenario.sh borrow-saga`, `docs/observability-alerts-tour.md`). Gateway metrics: `/api/catalog/actuator/metrics`; scenario 8 |
| **Resilience patterns** | Circulation → Fines Resilience4j timeout/retries/circuit breaker with `503` fallback, Istio fault injection (`platform/resilience/fault-fines-*.yaml`), destination rules, pod kill, HPA + k6 (`platform/resilience/autoscaling/`, `tests/k6/load.js`) | `scripts/tour.sh 8`: `scripts/resilience-fault-injection.sh all` injects HTTP 500 and a 2s delay, proves graceful `503`/compensation with stock restored and circuit state metric; `scripts/resilience-pod-kill.sh catalog`; `scripts/autoscaling-demo.sh` with k6 watches HPAs scale up and settle; `docs/resilience.md`, `docs/autoscaling.md` |
| **Progressive delivery** | Argo Rollouts `Rollout catalog` + Istio VirtualService weights (`platform/delivery/canary/`) | Scenario 7 second half: 10% → 50% → 100% traffic mix visible in responses/weights and abort reverts to v1; skipped cleanly until the Argo Rollouts layer is installed (ticket 23) |
| **GitOps** | ArgoCD app-of-apps, dev/staging/prod overlays and profiles (`platform/gitops/`), `scripts/gitops-up.sh`, `gitops-sync.sh`, `gitops-drift-proof.sh` | `scripts/tour.sh 10`: ArgoCD applications `micro-demo-dev/staging/prod` Synced/Healthy; out-of-band `kubectl scale` shows OutOfSync and ArgoCD sync reverts it; rollback via ArgoCD restores the previous revision; ArgoCD UI via `kubectl -n argocd port-forward svc/argocd-server 8080:443`; skipped until ArgoCD is installed |
| **Internal developer platform** | Backstage host Node process (Catalog, Scaffolder, TechDocs) in `platform/backstage/`, catalog entities for every service, golden-path Reviews template, `scripts/scaffold-reviews.sh`, `scripts/backstage-up.sh` | `scripts/tour.sh 11` (after `scripts/backstage-up.sh --detach`): portal at `http://localhost:3000` lists all components with owner/lifecycle/dashboard/ArgoCD docs links; run the Reviews template; inspect generated repo/CI/ArgoCD app/catalog-info/TechDocs; skipped until the host portal is started |
| **Contracts & API docs** | OpenAPI 3.1 via springdoc, Avro schemas, protobuf, Pact contracts | `/api/*/v3/api-docs` and Swagger UI; `contracts/avro/*.avsc`; `contracts/proto/catalog.proto`; `contracts/pact/*.json`; `make test-contracts`; `make check-event-schema` |
| **Testing & CI quality gates** | Per-service unit + Testcontainers integration tests (JaCoCo ≥ 80%), Playwright E2E, k6 load, contract tests, CI workflow | `make test-services`, `make test-contracts`, `make test-e2e`, `scripts/k6-load.sh`, `.github/workflows/ci.yml` (coverage, contract, OpenAPI diff, Avro compatibility, E2E, load smoke, Trivy, Syft, cosign, image push) |
| **Portability & resource budgets** | Kustomize profiles `platform/portability/`, free-tier cloud swaps (GKE zonal, GCS, Cloud SQL, Grafana Cloud) | `scripts/portability-profiles.sh list/render/status`; `scripts/portability-check.sh` renders and asserts all profiles offline; docs/portability.md; layer toggles fit the 16 GB host |
| **Domain & architecture vocabulary** | [GLOSSARY.md](../GLOSSARY.md), [docs/adr/](adr/), [docs/architecture.md](architecture.md) | Glossary defines Book/Copy/Loan/Hold/Fine/Member, borrow saga, outbox, circuit breaker, etc.; ADRs record the major decisions |

## The eleven scenarios as a story

The same flow the acceptance checklist uses (details and status in
[docs/tour-scenarios.md](tour-scenarios.md)):

1. **Borrow saga and compensation** (`scripts/tour.sh 1`). A member borrows a
   book through Kong → BFF → Circulation, which verifies the member, reserves a
   copy via gRPC `ReserveCopies`, and records the loan; an unpaid fine or
   suspended member makes the saga compensate by releasing the copy.
2. **Return → fine → notification** (`scripts/tour.sh 2`). Returning a late
   loan accrues ₹5/day, writes `fines.events`, and Notifications choreographs
   an inbox row and Mailpit email.
3. **Holds/waitlist** (`scripts/tour.sh 3`). Zero-copy titles queue FIFO under
   a Redis distributed lock; a return makes the next hold READY with a 3-day
   pickup window and notification; expiry passes the copy on.
4. **CQRS search** (`scripts/tour.sh 4`). Catalog writes flow through
   `catalog.events` into Meilisearch; the lag metric is visible and a rebuild
   catches the index up.
5. **PII, Vault and audit** (`scripts/tour.sh 5`). Member PII is ciphertext at
   rest; disabling the Vault Transit key version fails decryption (`503`) and
   restoring it recovers (`200`); tampering an audit row breaks the SHA-256
   hash chain until restored.
6. **OIDC, JWT and gateway policies** (`scripts/tour.sh 6`). PKCE login,
   JWT validation at Kong and inside services, role checks (`401`/`403`), API
   keys for the partner route, and `429` on the rate-limit burst.
7. **mTLS and progressive delivery** (`scripts/tour.sh 7`). A non-mesh pod is
   denied while a mesh pod succeeds under STRICT mTLS; when the Argo Rollouts
   layer is deployed, Catalog v2 shifts traffic 10% → 50% → 100%.
8. **Resilience and autoscaling** (`scripts/tour.sh 8`). Fines fault injection
   opens the circuit breaker and triggers the fallback with stock
   compensation; killing a Catalog pod reroutes with zero failed requests;
   HPA scales under k6 load when the autoscaling layer is installed.
9. **Supply chain** (`scripts/tour.sh 9`). Kyverno admits the signed image and
   rejects an unsigned one; SBOM, cosign and SOPS evidence are inspectable.
   Skipped cleanly until the supply-chain layer is deployed.
10. **GitOps** (`scripts/tour.sh 10`). ArgoCD syncs dev/staging/prod overlays;
    manual drift becomes OutOfSync and is reverted; rollback restores the prior
    revision. Skipped cleanly until ArgoCD is installed.
11. **Internal developer platform** (`scripts/tour.sh 11`). Backstage lists
    every service with docs and links; the golden-path template scaffolds the
    Reviews service, its CI, ArgoCD app and catalog entry. Skipped cleanly
    until the host portal is started.

## Optional layers and graceful skips

The core stack alone is the default and fits the hosted Podman machine. The
observability, GitOps and IDP layers are separate Kustomize profiles/components
(`docs/portability.md`). When a scenario's optional layer is not deployed the
tour prints `[skip]` with the exact enable command instead of failing; the
core scenarios still run against the live stack. `scripts/tour.sh check` shows
which layers are currently present.

| Layer | Enable | Verify | Disable |
|---|---|---|---|
| Observability (lean/full) | `scripts/observability-up.sh --profile lean` (or `full`), `scripts/observability-instrument.sh` | Grafana dashboards, Tempo trace for a borrow, Prometheus `search.index.lag`, Loki logs (`docs/observability.md`) | `scripts/observability-down.sh` |
| Alerts | `scripts/alerts-up.sh`, then `scripts/alerts-scenario.sh all` | Alertmanager firing, Mailpit alert email, clear after fault (`docs/observability-alerts-tour.md`) | `scripts/alerts-down.sh` |
| Canary (ticket 23) | `scripts/canary-up.sh`, then `scripts/canary-scenario.sh` | `scripts/tour.sh 7` | abort/revert rollout |
| Autoscaling (ticket 26) | `scripts/autoscaling-install.sh` | `scripts/autoscaling-verify.sh`, `scripts/tour.sh 8` | delete HPAs/metrics-server |
| Supply chain (ticket 24) | Kyverno + policy per ticket 24 | `scripts/tour.sh 9` | remove policy |
| GitOps (ticket 22) | `scripts/gitops-up.sh --wait` | `scripts/gitops-drift-proof.sh`, `scripts/tour.sh 10` | delete `argocd` namespace |
| IDP (tickets 28/29) | `scripts/backstage-install.sh` then `scripts/backstage-up.sh --detach` | `http://localhost:3000`, `scripts/tour.sh 11` | `scripts/backstage-status.sh` / stop process |

## Quick reference: URLs and commands

- SPA: `http://localhost:8000/` (pages: `/loans`, `/holds`, `/fines`, `/notifications`, `/audit`, `/members`, `/profile`)
- BFF: `http://localhost:8000/api/bff/home`, `/api/bff/books/{id}`
- Kong probe: `http://localhost:8000/probe`; partner API: `/partner/catalog/books` with `X-API-Key`
- Keycloak: `http://localhost:8000/auth/realms/library/.well-known/openid-configuration`
- Mailpit: `http://localhost:8000/mailpit/`; OpenAPI docs: `/api/<service>/v3/api-docs`
- Backstage (when started): `http://localhost:3000`
- Commands: `make doctor`, `make up`, `make smoke`, `make build`, `make deploy`, `make test-services`, `make test-e2e`, `make test-contracts`, `make test-mesh`, `make test-vault-pii`, `make check-event-schema`, `make inspect-dlq`, `scripts/tour.sh`, `scripts/portability-profiles.sh`, `scripts/portability-check.sh`
