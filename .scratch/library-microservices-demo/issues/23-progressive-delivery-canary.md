# 23: Progressive delivery: Catalog v2 canary via Argo Rollouts + Istio

**What to build:** A progressive rollout of Catalog v2 through Argo Rollouts with Istio traffic shifting at 10% → 50% → 100%, observable per step and aborted cleanly on failure.

**Blocked by:** 22 GitOps: ArgoCD app-of-apps, dev/staging/prod overlays, drift & rollback, 06 Istio ambient mesh & STRICT mTLS

**Status:** ready-for-agent

- [ ] Argo Rollouts is installed and Catalog is deployed as a Rollout with an Istio VirtualService controlling traffic weights
- [ ] Catalog v2 is rolled out through canary steps 10% → 50% → 100%; a scenario script proves the traffic mix at each step (e.g., version reported by responses over repeated requests)
- [ ] Aborting or failing a canary reverts traffic to v1 automatically
- [ ] The scenario is runnable through a make target and documented in the guided tour
