# ADR-0003: Transactional outbox, Avro envelopes and orchestrated borrow saga

- Status: Accepted
- Date: 2026-12-30

## Context

Async communication must be reliable and traceable: a domain change and its
event cannot diverge, consumers must be idempotent under duplicate delivery,
incompatible schema changes must fail CI, and borrow spans several services
that can fail halfway (unpaid fines, suspended member, unavailable Fines,
insufficient stock).

## Decision

Each producer writes a transactional outbox row in the same database
transaction as the domain change; a poller frames the event with the schema
registry wire header using the standard envelope (`eventId`, `occurredAt`,
`actor`, `correlationId`, `traceparent`, `schemaVersion`, payload) and
publishes to the service's topic. Schemas are Avro with BACKWARD compatibility
enforced in the registry/CI. Consumers keep a dedup inbox (`processed_event`
or unique source ids) and Fines adds retry topics plus a DLQ.

Borrow is an orchestrated saga in Circulation with persisted state transitions
(`STARTED` → `MEMBER_VERIFIED` → `COPIES_RESERVED` → `LOAN_CREATED` →
`COMPLETED`, or `FAILED` / `COMPENSATING` → `COMPENSATED`) and compensations
that release reserved copies; return→fine→notification and hold-ready flows are
choreographed.

## Consequences

- Event delivery and the domain outcome are atomic; duplicate delivery is
  harmless; poison messages never block healthy ones (DLQ).
- Saga state is inspectable (`GET /api/circulation/sagas/{id}`) and failures
  are visible as compensation with stock restored.
- Choreography relies on idempotent consumers and avoids a central workflow
  engine (out of scope).
