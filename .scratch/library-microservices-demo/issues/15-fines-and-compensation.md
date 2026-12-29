# 15: Fines + borrow failure path & compensations

**What to build:** The Fines bounded context and the borrow saga's failure semantics: overdue fines accrue, stop a member from borrowing, and when a borrow is refused the saga compensates so stock is never leaked.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 11 Members service with Vault Transit PII envelope encryption

**Status:** ready-for-agent

- [ ] Fines service tracks fines at ₹5 per overdue day per item (configurable), records payments, and emits fine events
- [ ] An overdue Loan accrues fines; paying clears the balance; an unpaid balance above ₹200 marks the Member `DELINQUENT` (via Members) and publishes the status change
- [ ] Borrowing is refused with a clear reason for a Member who is suspended, delinquent, or has unpaid fines; the borrow saga compensates (releases the reserved Copy, cancels the Loan) with no orphan stock
- [ ] Rules (loan period, fine rate, max active loans, delinquency threshold) come from per-environment configuration
- [ ] SPA shows a member's fines and a Pay action; Playwright failure-path journey passes
- [ ] Unit tests cover fine calculation and compensation branches; integration tests cover the service end to end
