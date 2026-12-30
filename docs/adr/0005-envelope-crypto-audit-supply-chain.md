# ADR-0005: Envelope encryption via Vault Transit, hash-chained audit log and verified supply chain

- Status: Accepted
- Date: 2026-12-30

## Context

Member PII must be encrypted at rest with key control that can be proven,
audit records must be tamper-evident, secrets must never be committed in
plaintext, and cluster admission should only accept images from the trusted
build pipeline.

## Decision

- PII: application-layer AES-256-GCM per-record DEKs, wrapped by the Vault
  Transit key `members-pii` (`pii_wrapped_key`); a scoped token reaches Vault
  over the mesh. Vault dev mode is in-memory and re-seeded idempotently by
  `make seed-vault`. Disabling an older key version makes reads fail until the
  version is restored (`make test-vault-pii`).
- Audit: `circulation` appends `audit_record` rows in a SHA-256 hash chain
  under an advisory lock, writes daily anchors to object storage
  (`audit-anchors` bucket), and exposes `/api/circulation/audit/verify`
  reporting the tampered position/record on mismatch.
- Secrets: bootstrap material encrypted with SOPS + age in Git; dynamic
  PostgreSQL credentials from Vault Database secrets engine synced by External
  Secrets Operator (docs and roadmap; local dev uses generated Kubernetes
  Secrets and never commits plaintext).
- Supply chain: CI runs Trivy scan, Syft SBOM, cosign key-based signing and
  pushes to GHCR; Kyverno `verifyImages` admits only signed images and rejects
  unsigned ones.

## Consequences

- Ciphertext and wrapped keys are visible in PostgreSQL; plaintext PII never
  appears in logs, events or contracts.
- Audit integrity is verifiable at any time and tampering is detectable;
  anchor writes tie the chain head to object storage.
- Security controls are demonstrable through scripts/scenarios rather than
  merely present as YAML.
