# Mailpit

SMTP sink and web inbox capturing outgoing notification emails.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `smtp`

## Endpoints and links

- Web UI: http://localhost:8000/mailpit/
- SMTP (in-cluster): mailpit.mailpit.svc.cluster.local:1025

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=mailpit
- ArgoCD application: http://localhost:8080/applications/mailpit

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
