# 20: BFF aggregation + Pact contracts + SPA via BFF

**What to build:** A Backend-for-Frontend that aggregates Catalog, Circulation, Fines, and Notifications into the payloads the SPA needs, with consumer-driven contract tests across service boundaries and the SPA talking only to the BFF.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 15 Fines + borrow failure path & compensations, 16 Notifications: inbox, Mailpit, choreography, 17 Holds/waitlist with Redis lock, FIFO queue & hold-ready notification

**Status:** resolved

- [x] BFF (Spring Boot) exposes aggregated endpoints behind Kong: a home/dashboard payload and a Book detail payload combining availability, the member's loans/holds/fines, and recent notifications from at least three services
- [x] BFF validates JWTs and forwards the member identity to downstream services over the mesh
- [x] The SPA calls only BFF endpoints through Kong (no direct service calls remain)
- [x] Pact consumer-driven contract tests exist for BFF→services REST calls and the Circulation→Catalog gRPC call, and run in CI
- [x] Playwright journeys pass against the BFF-backed SPA


## Comments

- 2026-12-30: Added `services/bff` (Spring Boot 4.2.1 / Java 25, context path `/api/bff`, Maven module, Dockerfile, `services/bff/k8s/bff.yaml`): `GET /api/bff/home` aggregates catalog books plus (authenticated) member loans/holds from Circulation, fines from Fines and notifications from Notifications; `GET /api/bff/books/{id}` aggregates book + availability + member loans/holds filtered to the book + fines + 5 recent notifications. `BffAuth` validates optional/required bearer tokens against Keycloak JWKS/issuer (invalid -> 401; writes require valid token); BFF proxies all remaining SPA calls under `/api/bff/{catalog,search,members,circulation,fines,notifications}/**` forwarding Authorization, Content-Type, Accept, Idempotency-Key, X-Correlation-ID and traceparent over the ambient mesh, blocks `/internal/**`, disables servlet multipart so cover/e-book uploads pass through raw, and rewrites downstream `/api/<service>/` JSON URLs to `/api/bff/<service>/`.
- SPA: `frontend/src/api.ts` now calls only `/api/bff/...` endpoints; media E2E uses BFF paths; `make build` packages `bff`; `deploy.sh` builds/pushes `micro-demo/bff`, applies the manifest and waits for rollout; Kong adds the `bff` service/route `/api/bff` (rate-limited 20/s, 600/min; BFF handles JWT validation so public reads stay anonymous).
- Contracts: `contracts/pact/bff-*-service.json` (Catalog, Search, Members, Circulation, Fines, Notifications) and `contracts/pact/circulation-catalog-grpc.json`; `BffPactContractTest` verifies the BFF downstream client against contracted mock-provider interactions (method/path/headers/response) and `CatalogGrpcPactContractTest` checks the gRPC contract against `catalog.proto` plus real `CatalogInventoryClient` ReserveCopies/ReleaseCopies calls. `make test-contracts` / `scripts/test-contracts.sh`; CI adds `bff` to the service matrix and a dedicated `contracts` job.
- Verification: BFF unit/integration tests 4/4 pass (aggregation, URL rewriting, proxy auth/header forwarding, invalid tokens, internal block); `make test-contracts` passes; frontend `tsc`/vite build clean; local Podman build+deploy rolled out `bff` + all services, `make smoke` PASS, live `/api/bff/home` (anonymous + authenticated keys) and `/api/bff/books/{id}` verified; full Playwright suite 18/20 on first pass with two BFF-path/transient-rollout failures fixed and re-run green (`holds.spec.ts` and `media.spec.ts` both pass against BFF).
