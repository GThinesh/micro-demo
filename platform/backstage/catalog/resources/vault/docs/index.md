# Vault

Vault dev server providing Transit KEK and dynamic database credentials.

## Ownership and lifecycle

- **Owner:** `platform-team`
- **System:** `library-platform`
- **Kind:** `Resource`
- **Type:** `secrets`

## Endpoints and links

- In-cluster endpoint: http://vault.dev.svc.cluster.local:8200

- Grafana dashboard: http://localhost:3000/d/micro-demo-services?var-service=vault
- ArgoCD application: http://localhost:8080/applications/vault

## Operations notes

Provisioned by the platform manifests under `platform/` and rolled out by `make deploy` or ArgoCD. The local deployment is a documented demo tradeoff (shared single-node instances, memory-capped).
