# 16: Notifications: inbox, Mailpit, choreography

**What to build:** A Notifications bounded context that reacts to domain events, stores a member inbox, and sends visible emails through Mailpit; the first choreography flow (return → fine accrual → notification) works end to end.

**Blocked by:** 15 Fines + borrow failure path & compensations

**Status:** ready-for-agent

- [ ] Notifications service consumes fine and circulation events/commands, records inbox entries per member, and sends email through Mailpit
- [ ] The choreography return → fine accrued → notification completes end to end and is asserted by scenario/E2E test
- [ ] SPA shows the member's notifications inbox
- [ ] Duplicate delivery of the same event does not create duplicate inbox entries or emails
- [ ] Unit and integration tests (Testcontainers Redpanda, Postgres, Mailpit) pass
