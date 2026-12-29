# 08: Event backbone: Redpanda, schema registry & Catalog outbox

**What to build:** A Kafka-compatible event backbone plus the transactional outbox: Book and Copy changes in Catalog reliably become Avro `catalog.events` messages that can be observed on the bus.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** ready-for-agent

- [ ] Redpanda single node and its schema registry run in-cluster with memory capped
- [ ] Creating or updating a Book/Copy writes an outbox row in the same database transaction as the change; a rolled-back transaction leaves no outbox row or event
- [ ] An outbox poller publishes Avro-encoded `catalog.events` (envelope: `eventId`, `occurredAt`, `actor`, `correlationId`, `traceparent`, `schemaVersion`) and marks rows published
- [ ] A verification CLI or consumer shows the event emitted after a catalog change; redelivering an outbox row does not break the poller
- [ ] Avro schemas are registered with the schema registry and a BACKWARD-compatibility check fails on an incompatible change
- [ ] Integration tests use Testcontainers for Redpanda and Postgres
