# 06: Istio ambient mesh & STRICT mTLS

**What to build:** Zero-trust east-west networking: all service traffic is mTLS-protected by an ambient service mesh, and a probe proves that a pod outside the mesh is denied while in-mesh calls succeed.

**Blocked by:** 03 Walking skeleton: Catalog + Postgres + SPA via Kong

**Status:** ready-for-agent

- [ ] Istio ambient mode is installed on the kind cluster and the workloads namespace is enrolled with a waypoint proxy for L7 features
- [ ] STRICT PeerAuthentication is enforced: a pod without mesh identity cannot call Catalog, while mesh-internal calls succeed
- [ ] mTLS identity and traffic are observable (via ztunnel/waypoint metrics or istioctl)
- [ ] A proof script asserts both the denied and accepted cases and runs through a make target
- [ ] Mesh memory footprint is measured and stays within the documented budget
