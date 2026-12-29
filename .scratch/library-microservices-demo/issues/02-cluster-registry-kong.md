# 02: Cluster, local registry & Kong edge (`make up`)

**What to build:** A local single-node Kubernetes platform that comes up with one command and proves traffic can enter through Kong and images can flow through the local registry.

**Blocked by:** 01 Tooling, WSL sizing & standalone repo bootstrap

**Status:** ready-for-agent

- [ ] `make up` creates the kind cluster (Podman runtime inside WSL Ubuntu), starts the local container registry, creates the `dev`, `staging`, and `prod` namespaces, and installs Kong Gateway OSS in DB-less declarative mode
- [ ] Pushing a test image to the local registry and pulling it inside the cluster succeeds
- [ ] A probe route configured in Kong returns HTTP 200 from the host
- [ ] `make down` tears everything down cleanly and `make up` is repeatable
- [ ] Memory footprint of the core platform is measured and stays within the documented budget
