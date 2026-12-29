# 26: Autoscaling: HPA + k6 load

**What to build:** Horizontal autoscaling demonstrated under real load: HPA scales replicas up as a k6 load script hits the API and scales back down when load stops.

**Blocked by:** 20 BFF aggregation + Pact contracts + SPA via BFF

**Status:** ready-for-agent

- [ ] metrics-server is installed and HPAs target BFF and Catalog with defined CPU/memory targets
- [ ] Resource requests and limits are set for the targeted services
- [ ] A k6 load script drives traffic through Kong at a level that triggers scale-up; replicas increase within minutes and settle back after load stops
- [ ] Scenario is runnable via a make target and observed through HPA status / `kubectl top`
