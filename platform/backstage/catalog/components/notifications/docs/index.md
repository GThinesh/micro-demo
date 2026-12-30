# Notifications Service

Member notification inbox, email delivery via Mailpit and event-driven choreography.

## Ownership and lifecycle

- **Owner:** `library-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- OpenAPI 3.1: http://localhost:8000/api/notifications/v3/api-docs
- Readiness: http://localhost:8000/api/notifications/actuator/health/readiness
- Inbox API: http://localhost:8000/api/notifications/me

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=notifications
- ArgoCD application: http://localhost:8080/applications/notifications

## Running and verifying locally

Use `make test-notifications` and `make deploy`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
