# 02: Cluster, local registry & Kong edge (`make up`)

**What to build:** A local single-node Kubernetes platform that comes up with one command and proves traffic can enter through Kong and images can flow through the local registry.

**Blocked by:** 01 Tooling, WSL sizing & standalone repo bootstrap

**Status:** resolved

- [x] `make up` creates the kind cluster (Podman runtime inside WSL Ubuntu), starts the local container registry, creates the `dev`, `staging`, and `prod` namespaces, and installs Kong Gateway OSS in DB-less declarative mode
- [x] Pushing a test image to the local registry and pulling it inside the cluster succeeds
- [x] A probe route configured in Kong returns HTTP 200 from the host
- [x] `make down` tears everything down cleanly and `make up` is repeatable
- [x] Memory footprint of the core platform is measured and stays within the documented budget

## Comments

- 2026-12-29: Implemented `make up`, `make smoke`, `make down` with kind 0.33.0 (Podman 5.7.0 in WSL Ubuntu, kind node image pulled, registry:3 on kind network, Kong 3.9.5 DB-less, nginx probe in dev). Verified: host probe HTTP 200; registry push + in-cluster pull OK; `make down` removes cluster and registry; `make up` repeatable and idempotent; footprint ~1.0 GB (kind node ~985 MB, registry ~17 MB) against a documented 1.5 GB budget.
