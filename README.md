# micro-demo — Library Microservices Showcase

A local-first teaching demo of microservices architecture on a library domain. Every concept is shown through something observable: a trace, a dashboard panel, a killed pod, a canary rollout, a rejected image.

The full design lives in [the spec](.scratch/library-microservices-demo/spec.md), with the work broken into tickets under [`.scratch/library-microservices-demo/issues/`](.scratch/library-microservices-demo/issues/). A seed architecture summary is in [docs/architecture.md](docs/architecture.md).

## Toolchain

`make doctor` verifies the required tools are installed and resolvable on `PATH`:

| Tool | Purpose |
|---|---|
| Temurin JDK 25 | Java 25 LTS runtime for Spring Boot 4.2.1 services |
| kubectl, helm, kind | Kubernetes cluster, packaging, local kind cluster |
| istioctl | Istio ambient mesh installation and inspection |
| argocd | ArgoCD CLI (GitOps) |
| k6 | Load testing for HPA and canary scenarios |
| sops, age | Encrypted bootstrap secrets in Git |
| cosign, syft, trivy | Image signing, SBOM, vulnerability scanning |
| GNU make | Entry point for make targets (`make doctor` today; `make up`, `make deploy` and scenario targets as later tickets land) |

Run `make test-doctor` to exercise the doctor script's behavior tests.

## WSL memory sizing

The platform runs in kind inside WSL Ubuntu on Podman. The host has ~16 GB RAM, so WSL is sized to 10 GB and the remainder is left to Windows:

```ini
# %USERPROFILE%\.wslconfig
[wsl2]
networkingMode=mirrored
dnsTunneling=true
processors=4
memory=10GB
swap=4GB

[experimental]
autoMemoryReclaim=dropcache
```

After changing `.wslconfig`, run `wsl --shutdown` and confirm:

```bash
wsl -d Ubuntu -- free -h   # Mem total should be ~9.7 GiB
```

If the host has less than 16 GB, pick the largest value that still leaves at least 4 GB for Windows.

## Quickstart

Current state (ticket 01):

```bash
make doctor
make test-doctor
```

Cluster bring-up targets (`make up`, `make deploy`) arrive with tickets 02 and 03; this section will be extended as each phase lands.

## Repository layout

| Area | Contents |
|---|---|
| `services/` | Spring Boot backend services (Catalog, Members, Circulation, Fines, Notifications, Search, BFF) |
| `frontend/` | React + Vite + TypeScript single-page app |
| `platform/` | Kubernetes manifests and charts (kind, Istio, Kong, Keycloak, data stores, observability, Vault, Kyverno, ArgoCD, Backstage) |
| `contracts/` | OpenAPI, proto, and Avro schemas |
| `gitops/` | ArgoCD applications and environment overlays |
| `scenarios/` | Guided demo scenario scripts |
| `scripts/` | Developer scripts and `doctor.sh` |
| `tests/` | Cross-cutting tests such as the doctor behavior tests |
| `docs/` | Architecture overview, agent setup, ADRs |
| `.scratch/` | Spec and implementation tickets (local markdown issue tracker) |

## Working the tickets

This repo tracks work as local markdown files:

- Spec: `.scratch/<feature>/spec.md`
- Tickets: `.scratch/<feature>/issues/<NN>-<slug>.md`, each with a `Status:` line

Agent and tooling conventions are in [CLAUDE.md](CLAUDE.md) and `docs/agents/`.
