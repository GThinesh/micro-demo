# 06: Istio ambient mesh & STRICT mTLS

**What to build:** Zero-trust east-west networking: all service traffic is mTLS-protected by an ambient service mesh, and a probe proves that a pod outside the mesh is denied while in-mesh calls succeed.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** resolved

- [x] Istio ambient mode is installed on the kind cluster and the workloads namespace is enrolled with a waypoint proxy for L7 features
- [x] STRICT PeerAuthentication is enforced: a pod without mesh identity cannot call Catalog, while mesh-internal calls succeed
- [x] mTLS identity and traffic are observable (via ztunnel/waypoint metrics or istioctl)
- [x] A proof script asserts both the denied and accepted cases and runs through a make target
- [x] Mesh memory footprint is measured and stays within the documented budget

## Comments

- 2026-12-29: Installed Istio 1.32.2 with the `ambient` profile (`istiod`, `istio-cni-node`, `ztunnel` in `istio-system`) plus Gateway API v1.7.0 CRDs on the existing kind cluster in place, keeping the Keycloak realm, Postgres data and generated dev Secrets intact. Added `platform/istio.yaml` (dev waypoint Gateway + namespace-wide STRICT `PeerAuthentication`), labeled `dev` and `kong` namespaces `istio.io/dataplane-mode=ambient` (`dev` also `istio.io/use-waypoint=waypoint`), and enrolled existing workloads by restarting them. Topology: `kong` is enrolled in ambient so Kong's outbound calls to `dev` are mTLS-authenticated, while `kong` has no STRICT policy so host -> Kong NodePort plaintext edge traffic still works (`http://localhost:8000/probe`, `/`, `/api/catalog/books`, `/auth/...` all return 200). `scripts/platform-up.sh` now installs `istioctl` and Istio ambient idempotently and applies the mesh manifests; `platform-smoke.sh` checks the Istio components, waypoint Gateway and rollout; `tests/platform_test.sh` covers the fresh-install Istio path (11 passed). Added `scripts/mesh-proof.sh` wired to `make test-mesh`: it asserts ztunnel workload `catalog` uses `HBONE` with identity `spiffe://cluster.local/ns/dev/sa/default` and policy `istio-system/istio_converted_static_strict`; a meshed pod in `dev` GETs Catalog successfully (JSON body), while an unmeshed pod in `default` is denied (exit 1, no payload); waypoint `istio_requests_total` shows `connection_security_policy="mutual_tls"` HTTP 200 from the dev service-account principal to Catalog, and ztunnel `istio_tcp_connections_opened_total` shows `mutual_tls` with the SPIFFE source principal. Verified live after two `make deploy` runs: `make test-mesh` all PASS; `make smoke`, `make test-platform`, `make test-doctor` pass; `make test-catalog` 12 tests with JaCoCo gate met; `make test-e2e` 5 Playwright journeys pass. Memory (kind node, `crictl stats` working set): istiod 45 MB, istio-cni 50 MB, ztunnel 8.7 MB, dev waypoint 31.8 MB = ~136 MB mesh total, inside the documented 0.25 GB mesh budget; combined platform+mesh budget documented as 1.75 GB (1.5 GB core + 0.25 GB mesh). Full live stack measured with `podman stats --no-stream`: node container ~3.6 GB, registry ~74 MB, WSL used ~3.5 GiB (within 10 GB limit; pre-mesh full stack was ~2.9 GB, difference includes app pod restarts and image/page cache).
