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
| GNU make | Entry point for make targets (`make doctor`, `make up`, `make smoke`, `make down` today; `make deploy` and scenario targets as later tickets land) |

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

Run make targets from Git Bash. Verify the toolchain:

```bash
make doctor
make test-doctor
```

Platform bring-up runs kind inside WSL Ubuntu with Podman. One-time WSL packages (enter your Ubuntu password when prompted in a WSL terminal or via `wsl -d Ubuntu -- ...`):

```bash
sudo apt-get update
sudo apt-get install -y podman uidmap slirp4netns fuse-overlayfs git tar gzip ca-certificates
```

Then:

```bash
make up      # kind cluster, local registry on 127.0.0.1:5001, dev/staging/prod namespaces, Kong (DB-less)
make smoke   # checks namespaces, Kong probe route (http://localhost:8000/probe), registry push + in-cluster pull
make down    # removes the cluster and local registry
```

`make up` installs `kind` and `kubectl` into WSL's `~/.local/bin` if they are missing. Kong exposes the probe route on the host at `http://localhost:8000/probe`. The local registry listens on `127.0.0.1:5001` and is mirrored inside the cluster for `localhost:5001` image references. More targets arrive with later tickets.

For catalog tests, install Maven and JDK 25 in WSL too (Testcontainers runs against the rootless Podman socket):

```bash
sudo apt-get install -y openjdk-25-jdk maven
systemctl --user enable --now podman.socket
```

## Catalog slice

```bash
make build          # package the catalog jar (Java 25) and build the SPA (pnpm)
make deploy         # build images, push to the local registry, roll Postgres + catalog + frontend + Kong routes into dev
make test-catalog   # unit + Testcontainers integration tests (run in WSL)
make test-e2e       # Playwright journeys against the deployed platform
```

Host URLs through Kong:

| URL | What |
|---|---|
| `http://localhost:8000/` | React SPA: catalog browse and book detail with copy availability |
| `http://localhost:8000/api/catalog/books` | Catalog REST API (list, create, edit books and copies) |
| `http://localhost:8000/api/catalog/v3/api-docs` | OpenAPI 3.1 document |
| `http://localhost:8000/api/catalog/swagger-ui/index.html` | Swagger UI |
| `http://localhost:8000/api/catalog/actuator/health/readiness` | Readiness probe |

The Catalog service owns books and copies in the `catalog` database on the in-cluster PostgreSQL StatefulSet; Flyway migrations create the schema and seed four sample books with copies. New books get 3 default copies (`catalog.default-copies`), and ISBNs are checksum-validated (ISBN-10 or ISBN-13). `make test-catalog` enforces JaCoCo line coverage of at least 80%. Dev database credentials are generated on first deploy and stored as Kubernetes Secrets, never committed; later tickets replace them with Vault-issued dynamic credentials and SOPS-encrypted bootstrap secrets.

### Platform resource footprint

Core platform memory (measured with `podman stats --no-stream` on Windows 11 / WSL Ubuntu, single-node kind cluster running Kong and the probe workload, before application services were added):

| Container | Memory |
|---|---|
| micro-demo-control-plane | ~985 MB |
| kind-registry | ~17 MB |
| **Total** | **~1.0 GB** |

Budget: the core platform stays within **1.5 GB** of container memory, leaving the rest of the 10 GB WSL limit for application services and observability.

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
