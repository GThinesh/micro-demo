# Redpanda Event Backbone

Kafka-compatible broker and schema registry carrying Avro domain events and retry/DLQ topics.

## Ownership and lifecycle

- **Owner:** `platform-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- Bootstrap (in-cluster): redpanda.redpanda.svc.cluster.local:9092
- Schema registry (in-cluster): http://redpanda.redpanda.svc.cluster.local:8081

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=redpanda
- ArgoCD application: http://localhost:8080/applications/redpanda

## Running and verifying locally

Use `make deploy` (Redpanda + schema registry).

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
