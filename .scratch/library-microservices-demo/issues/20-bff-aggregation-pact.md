# 20: BFF aggregation + Pact contracts + SPA via BFF

**What to build:** A Backend-for-Frontend that aggregates Catalog, Circulation, Fines, and Notifications into the payloads the SPA needs, with consumer-driven contract tests across service boundaries and the SPA talking only to the BFF.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 15 Fines + borrow failure path & compensations, 16 Notifications: inbox, Mailpit, choreography, 17 Holds/waitlist with Redis lock, FIFO queue & hold-ready notification

**Status:** ready-for-agent

- [ ] BFF (Spring Boot) exposes aggregated endpoints behind Kong: a home/dashboard payload and a Book detail payload combining availability, the member's loans/holds/fines, and recent notifications from at least three services
- [ ] BFF validates JWTs and forwards the member identity to downstream services over the mesh
- [ ] The SPA calls only BFF endpoints through Kong (no direct service calls remain)
- [ ] Pact consumer-driven contract tests exist for BFF→services REST calls and the Circulation→Catalog gRPC call, and run in CI
- [ ] Playwright journeys pass against the BFF-backed SPA
