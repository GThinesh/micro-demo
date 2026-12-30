# ADR-0006: Free-tier cloud portability through config swaps, not cloud automation

- Status: Accepted
- Date: 2026-12-30

## Context

The demo should be portable to free cloud tiers without paid services, but
automating GCP provisioning, IAM and billing is out of scope and would depend
on accounts/credentials not available in the local-first setup.

## Decision

Provide a renderable GKE zonal free-tier Kustomize overlay and reusable swap
components under `platform/portability/cloud/`:

- GCS replaces MinIO via the S3-compatible XML API (`S3_ENDPOINT=https://storage.googleapis.com`,
  region `auto`, HMAC credentials secret `gcs-hmac-credentials`).
- Cloud SQL replaces the local PostgreSQL StatefulSet through the Cloud SQL
  Auth Proxy (`Deployment/cloud-sql-proxy` with Workload Identity) and the
  patched `postgres` Service, so application JDBC URLs stay unchanged.
- Grafana Cloud free-tier telemetry is a documented optional second OTel
  pipeline (`platform/observability/grafana-cloud`) with credentials in a
  Secret, not in Git.
- Images retag from `localhost:5001` to GHCR; the overlay keeps one replica
  per service and Kong as NodePort for a single-node zonal cluster.

## Consequences

- The overlay renders and is asserted offline (`scripts/portability-check.sh`);
  deployment remains a documented manual step with explicit placeholders
  (`PROJECT_ID:REGION:INSTANCE`, HMAC secret, DB secrets, bucket pre-creation).
- Cloud SQL has no perpetual free tier (smallest instance or trial credit) and
  GKE free tier covers one zonal cluster management fee; these limits are
  documented rather than hidden.
- Application code does not branch on cloud vs local; only configuration and
  infrastructure composition differ.
