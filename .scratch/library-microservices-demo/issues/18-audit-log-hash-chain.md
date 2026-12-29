# 18: Tamper-evident audit log with MinIO anchor

**What to build:** A hash-chained audit trail of circulation activity with an integrity verifier and a daily anchor in object storage, plus a librarian-facing view — and a scenario showing tampering is detected.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 13 MinIO + cover/e-book uploads + librarian catalog UI

**Status:** ready-for-agent

- [ ] Every circulation event (borrow, return, hold change, payment) appends an AuditRecord whose hash chains the previous record's hash and canonical content (SHA-256)
- [ ] A verifier endpoint recomputes the chain and reports valid, or identifies the tampered record and position
- [ ] A daily anchor of the chain head is written to MinIO
- [ ] SPA librarian audit view lists records and lets the librarian run verification
- [ ] Tampering with a stored record makes verification fail (covered by scenario test); unit tests cover chain and anchor logic
