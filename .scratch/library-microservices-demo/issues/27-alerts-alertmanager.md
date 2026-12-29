# 27: Alerts: Alertmanager rules with visible sink

**What to build:** Actionable alerting: rules for borrow-saga failure rate, circuit-open state, and SLO error-budget burn, firing into a visible notification sink and demonstrated by induced failure.

**Blocked by:** 21 Observability baseline: OTel, Prometheus, Grafana, Loki, Tempo, dashboards, 25 Resilience: timeouts, retries, circuit breaker fallback, fault injection, pod kill, 16 Notifications: inbox, Mailpit, choreography

**Status:** ready-for-agent

- [ ] Three alert rules are defined as code and loaded: borrow-saga failure-rate threshold, circuit-open, and SLO error-budget burn
- [ ] Alertmanager routes notifications to a visible sink (Mailpit or webhook receiver)
- [ ] An induced failure (fault injection or broken dependency) fires the expected alert, visible at the sink, and the alert clears when the fault is removed
- [ ] Scenario script and tour documentation cover how to trigger and observe each alert
