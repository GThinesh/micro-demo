# Observability Stack

Memory-capped OTel Collector, Prometheus, Grafana, Loki and Tempo toggleable layer.

## Ownership and lifecycle

- **Owner:** `platform-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- Grafana: http://localhost:3000
- Prometheus (port-forward): http://localhost:9090

- Grafana dashboard: http://localhost:3000/dashboards
- ArgoCD application: http://localhost:8080/applications/observability

## Running and verifying locally

Use Enable the observability layer per ticket 21 / `docs/backstage-idp.md`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
