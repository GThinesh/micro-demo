# 14: Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return

**What to build:** Borrowing and returning a Book end to end: a member clicks Borrow in the SPA, the Circulation saga reserves a Copy from Catalog over gRPC, checks the Member, creates a Loan, and returning closes it.

**Blocked by:** 11 Members service with Vault Transit PII envelope encryption

**Status:** ready-for-agent

- [ ] Circulation service owns Loans and holds a persisted saga state machine; state transitions are persisted and queryable
- [ ] Catalog exposes gRPC `ReserveCopies` and `ReleaseCopies`, with proto contract tests on both server and client sides
- [ ] Borrowing an available Book runs the saga: verify Member is ACTIVE (Members REST), reserve a Copy (Catalog gRPC), create a Loan; the copy stock is decremented and the Loan appears in the member's "my loans"
- [ ] Returning a Book closes the Loan and makes the Copy available again
- [ ] SPA has Borrow and Return actions and a "my loans" screen; Playwright borrow-and-return journey passes
- [ ] Circulation writes its outbox records and emits `circulation.events`; unit tests cover saga state machine transitions
