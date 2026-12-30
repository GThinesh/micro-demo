# 18: Tamper-evident audit log with MinIO anchor

**What to build:** A hash-chained audit trail of circulation activity with an integrity verifier and a daily anchor in object storage, plus a librarian-facing view — and a scenario showing tampering is detected.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 13 MinIO + cover/e-book uploads + librarian catalog UI

**Status:** resolved

- [x] Every circulation event (borrow, return, hold change, payment) appends an AuditRecord whose hash chains the previous record's hash and canonical content (SHA-256)
- [x] A verifier endpoint recomputes the chain and reports valid, or identifies the tampered record and position
- [x] A daily anchor of the chain head is written to MinIO
- [x] SPA librarian audit view lists records and lets the librarian run verification
- [x] Tampering with a stored record makes verification fail (covered by scenario test); unit tests cover chain and anchor logic


## Comments

- 2026-12-30: Added the tamper-evident audit log to Circulation (`V4__create_audit_log.sql`, `AuditRecord`, `AuditChain`, `AuditRecordRepository`, `AuditService`, `AuditAnchorService`, `AuditController`, `FineEventAuditDecoder`, `FinePaymentAuditConsumer`, `AuditRecordResponse`, `AnchorResponse`). Each record stores contiguous `seq`, `event_type`, `aggregate_type`, `aggregate_id`, `actor`, `occurred_at`, canonical `payload`, `prev_hash`, `hash` and optional `source_event_id`; `hash = SHA-256(seq + prev_hash + event_type + aggregate_type + aggregate_id + actor + occurred_at + payload)` chained from a 64-zero genesis hash. Appends take a PostgreSQL transaction-scoped advisory lock and join the originating transaction.
- Recorded events: `loan.borrowed`/`loan.returned`/`hold.ready`/`hold.expired` via `OutboxWriter`, `hold.placed`/`hold.fulfilled` inside hold transactions, and `fine.paid` via `FinePaymentAuditConsumer` consuming `fines.events` (Avro `contracts/avro/fine-event.avsc`, dedup by unique `source_event_id`).
- Verifier `GET /api/circulation/audit/verify` (librarian/admin) reports valid with records checked or `{valid:false, tamperedPosition, tamperedRecordId, expectedHash, actualHash, message}`; `GET /api/circulation/audit` lists newest first; `POST /api/circulation/audit/anchors` writes `{"date","chainHead","recordCount","anchoredAt"}` to MinIO `audit-anchors/audit-anchors/<date>.json` (daily scheduler + ops trigger with optional `asOf`). MinIO/S3 config added to `services/circulation/k8s/circulation.yaml` from `minio-credentials`.
- SPA: **Audit** nav link + `/audit` page (librarian/admin) lists records and has **Verify integrity** (valid count or tampered position/record/message) and **Write MinIO anchor** buttons. Playwright `frontend/e2e/audit.spec.ts` lists a borrow record, verifies valid and writes an anchor.
- Tests: `AuditChainTest` (4 unit tests: deterministic SHA-256, genesis/prev linking, tampered payload/prev-hash/sequence-gap/hash detection with positions, anchor keys); `make test-circulation` 36/36 pass incl. integration suite with Testcontainers MinIO 2025.4.22 asserting chain over loan/hold/fine.paid events, fine consumer dedup, API roles, verify valid, anchor written/read from MinIO and SQL tamper detection at position 3; JaCoCo >= 80%; frontend build clean; `make deploy` on local Podman rolled out, `make smoke` PASS, audit E2E passed.
