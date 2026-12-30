# ADR-0001: Local-first single-node kind cluster on local Podman with Kustomize profiles

- Status: Accepted
- Date: 2026-12-30

## Context

The showcase must run on a ~16 GB Windows laptop with a ~10 GB Podman WSL2
machine, use free/open-source software only, and still demonstrate a
production-shaped platform (mesh, gateway, identity, event bus, GitOps,
observability, IDP). A single multi-node cluster or paid cloud would break the
machine budget and offline requirement.

## Decision

Run a single-node kind cluster with the Podman provider on the Windows host,
with `dev`, `staging` and `prod` namespaces on that one cluster. Fold the
canonical manifests into Kustomize profiles under `platform/portability/`
(`core`, `observability`, `gitops`, `idp`, `full`) so optional layers can be
toggled for memory, and keep the `gke` cloud overlay as a documented
free-tier alternative with config-only swaps (GCS, Cloud SQL, Grafana Cloud).

## Consequences

- One cluster is enough for all eleven scenarios; environment overlays differ
  by image tag, replicas and config rather than by cluster.
- Layer toggles stay explicit and offline-checkable (`scripts/portability-check.sh`);
  profiles reuse root manifests via `--load-restrictor=LoadRestrictionsNone`.
- Production posture (multiple clusters, HA control planes, one DB per service)
  is documented but intentionally out of scope.
