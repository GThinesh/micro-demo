# 17: Holds/waitlist with Redis lock, FIFO queue & hold-ready notification

**What to build:** Holds and waitlists: a member can queue for a title with no available Copies, sees their position, and when a Copy returns the next hold becomes ready and the member is notified — with expiry passing to the next in line.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 16 Notifications: inbox, Mailpit, choreography, 10 Redis cache-aside for Catalog

**Status:** resolved

- [x] Placing a Hold on a title with no available Copies appends to a FIFO queue protected by a Redis distributed lock; concurrent placement is safe
- [x] SPA shows the member's Holds and their queue position
- [x] A return event marks the next Hold READY, reserves the Copy, and triggers a notification via choreography
- [x] A READY hold has a 3-day pickup window; expiry releases the Copy and makes the next Hold READY with notification
- [x] Collecting a ready hold converts it into a Loan through the borrow flow
- [x] Tests cover queue ordering, lock contention, expiry, and the E2E hold journey


## Comments

- 2026-12-30: Implemented holds/waitlist in Circulation (`V3__create_holds.sql`; `Hold`, `HoldStatus`, `HoldPolicy`, `HoldRepository`, `RedisLock`, `HoldService`, `HoldController`, `HoldResponse`/`HoldRequest`/`ExpiryRunResponse`). Placement (`POST /api/circulation/holds`) requires an ACTIVE member and a Catalog title with zero available copies, appends to the FIFO queue (`queue_seq`) under Redis lock `circulation:holds:lock:<bookId>` (SET NX PX + compare-and-delete Lua; lock timeout/Redis failure returns 503), rejects duplicate active holds (partial unique index + check) and computes 1-based positions; `GET /holds` lists own holds (staff see all), `GET /holds/{id}` owner/staff, `POST /holds/{id}/collect` owner-only converts a READY hold into a loan through the borrow flow checks and saga (`STARTED -> MEMBER_VERIFIED -> COPIES_RESERVED -> LOAN_CREATED -> COMPLETED`), emitting `loan.borrowed` and marking the hold FULFILLED.
- Return promotion: `returnLoan` releases the copy then promotes the first WAITING hold for the title with `FOR UPDATE SKIP LOCKED`, reserves a copy via Catalog gRPC, sets `readyAt`/`expiresAt` (3-day pickup window, `CIRCULATION_HOLD_PICKUP_DAYS`) and writes `hold.ready` to the outbox. Expiry runs on a scheduler (`CIRCULATION_HOLD_EXPIRY_POLL_INTERVAL_MS`, default 60s) and librarian/admin ops trigger `POST /holds/expiry/run?asOf=...`: releases the reserved copy via Catalog gRPC, marks the hold EXPIRED with `hold.expired`, then promotes the next WAITING hold with `hold.ready` (or leaves the copy available when none wait).
- Event contract/notifications: `contracts/avro/circulation-event.avsc` payload gained optional `holdId`/`expiresAt` (null defaults, BACKWARD compatible); Notifications decodes and renders `hold.ready` ("Hold ready for pickup" with pickup deadline) and `hold.expired` ("Hold expired") into inbox + Mailpit email.
- SPA: added **Holds** nav link + `/holds` page listing book, status, queue position, pickup deadline and **Collect** for READY holds; Book detail shows **Place hold** when zero copies are available and the assigned queue position. Playwright `frontend/e2e/holds.spec.ts` covers borrow-all -> place hold position 1 -> return -> hold-ready inbox notification -> collect into loan -> active loan/FULFILLED hold -> notification visible.
- Tests: `make test-circulation` 31/31 pass (17 integration incl. FIFO ordering/roles/validation, Redis lock contention 503->201, concurrent placement positions 1/2, return promotion + hold.ready Avro event, collect borrow checks/failure, expiry copy release + pass-to-next + hold.expired/hold.ready events; plus domain tests incl. HoldPolicyTest), JaCoCo >= 80%; `make test-notifications` 15/15 (renderer + integration incl. hold.ready/hold.expired inbox + Mailpit emails), coverage met; frontend build clean; `make deploy` on the local Podman cluster rolled out, `make smoke` PASS, holds E2E passed.
