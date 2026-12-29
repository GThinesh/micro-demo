# 17: Holds/waitlist with Redis lock, FIFO queue & hold-ready notification

**What to build:** Holds and waitlists: a member can queue for a title with no available Copies, sees their position, and when a Copy returns the next hold becomes ready and the member is notified — with expiry passing to the next in line.

**Blocked by:** 14 Borrow saga happy path: Circulation + gRPC ReserveCopies + SPA borrow/return, 16 Notifications: inbox, Mailpit, choreography, 10 Redis cache-aside for Catalog

**Status:** ready-for-agent

- [ ] Placing a Hold on a title with no available Copies appends to a FIFO queue protected by a Redis distributed lock; concurrent placement is safe
- [ ] SPA shows the member's Holds and their queue position
- [ ] A return event marks the next Hold READY, reserves the Copy, and triggers a notification via choreography
- [ ] A READY hold has a 3-day pickup window; expiry releases the Copy and makes the next Hold READY with notification
- [ ] Collecting a ready hold converts it into a Loan through the borrow flow
- [ ] Tests cover queue ordering, lock contention, expiry, and the E2E hold journey
