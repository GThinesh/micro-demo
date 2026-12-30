# ArgoCD GitOps Controller

App-of-apps GitOps controller syncing dev, staging and prod overlays from this repository.

## Ownership and lifecycle

- **Owner:** `platform-team` (catalog group)
- **System:** `library-platform`
- **Lifecycle:** `production`
- **Kind:** `Component`

## Endpoints and links

- ArgoCD UI (port-forward): http://localhost:8080/applications

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=argocd
- ArgoCD application: http://localhost:8080/applications/argocd

## Running and verifying locally

Use Install/sync ArgoCD per ticket 22 / `docs/backstage-idp.md`.

## Operations notes

- Health probes, metrics and traces follow the standard `micro-demo` conventions (see `docs/architecture.md`).
- Deployments are memory-capped for the local kind cluster; observability signals flow through the OTel Collector into Prometheus, Loki and Tempo.
- TechDocs source lives next to this catalog entity (`mkdocs.yml` and `docs/index.md`) and is generated with the `techdocs-core` MkDocs plugin.
