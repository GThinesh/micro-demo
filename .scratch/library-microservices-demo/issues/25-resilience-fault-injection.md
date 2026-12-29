# 25: Resilience: timeouts, retries, circuit breaker fallback, fault injection, pod kill

**What to build:** Visible resilience behavior: the Circulation→Fines call is protected by timeouts, retries, and a circuit breaker with a fallback; injecting faults into Fines makes the breaker open and the borrow flow degrade gracefully, and killing a pod shows traffic rerouting.

**Blocked by:** 15 Fines + borrow failure path & compensations, 06 Istio ambient mesh & STRICT mTLS

**Status:** ready-for-agent

- [ ] Circulation calls Fines through Resilience4j with timeout, limited retries, and a circuit breaker with a defined fallback outcome
- [ ] Istio fault injection (HTTP 500 and 2-second delay) into Fines opens the circuit breaker and the borrow flow returns the fallback response; circuit state is exposed as a metric
- [ ] Killing a service pod results in no failed user requests (traffic reroutes to healthy replicas)
- [ ] Scenario scripts exercise all three effects and run via make targets
- [ ] Unit tests cover timeout, retry, and fallback behavior
