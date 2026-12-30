# Alerts tour (ticket 27)

Alerting is a separately toggled layer on top of the observability baseline
(`docs/observability.md`): Alertmanager routes Prometheus rule notifications to
the existing **Mailpit** sink, visible at `http://localhost:8000/mailpit` (all
alerts are addressed to `alerts@library.test`).

## Prerequisites

```bash
bash scripts/observability-up.sh     # Prometheus + observability namespace
bash scripts/alerts-up.sh            # Alertmanager + rules ConfigMap; restarts Prometheus/Alertmanager
bash scripts/observability-instrument.sh   # service RED metrics/traces env (after actuator deps)
```

For `CircuitBreakerOpen`, ticket 25's Resilience4j circuit breaker must be in
Circulation and exposing `resilience4j_circuitbreaker_state{name,state}`
(fallback metric names `resilience4j_circuitbreaker_states{state="open"}`,
`circulation_fines_circuit_open` or `circulation_circuit_breaker_open` are
also matched).

## Rules (defined as code in `platform/observability/alerts/prometheus-rules.yaml`)

| Alert | Signal / threshold | `for` | Severity |
|---|---|---|---|
| `BorrowSagaFailureRateHigh` | 5xx ratio on `POST` loan endpoints (`uri=~"(.*/)?loans"`) > 10% over 1m | 30s | critical |
| `CircuitBreakerOpen` | Resilience4j circuit breaker state `open` == 1 | 15s | critical |
| `BorrowSagaErrorBudgetBurn` | 99% borrow-saga availability SLO (30d, 1% budget); 2m error ratio / 0.01 > 14.4 (fast burn) | 30s | critical |
| `ServiceDown` | `up{job=~"services\|otel-collector\|kafka-exporter"} == 0` | 1m | critical |
| `HighHttpErrorRate` | per-service 5xx ratio > 5% over 5m | 5m | warning |
| `HighRequestLatencyP95` | per-service p95 > 1s over 5m | 5m | warning |
| `DlqMessagesDetected` | `increase(kafka_topic_partition_current_offset{topic=~".*[.]dlq"}[2m]) > 0` | 1m | warning |
| `ConsumerLagHigh` | `kafka_consumergroup_lag > 100` | 5m | warning |

Alertmanager config (`alertmanager.yaml` in the alerts layer) routes by
`alertname`, `service`, `severity` to the `mailpit` receiver:
`mailpit.mailpit.svc.cluster.local:1025` (no TLS/auth, `send_resolved: true`),
subject `[FIRING] <alertname> (<severity>)` / `[RESOLVED] ...` and a body with
the summary, description and runbook link. Group wait is 5s so alerts appear in
the sink quickly during the demo.

### Inspecting the sink and state

```bash
# Mailpit UI (recipients: alerts@library.test)
open http://localhost:8000/mailpit

# Alertmanager UI/API
kubectl -n observability port-forward svc/alertmanager 9093:9093
curl -s http://localhost:9093/api/v2/alerts | python3 -m json.tool

# Prometheus rules/alerts
kubectl -n observability port-forward svc/prometheus 9090:9090
curl -s http://localhost:9090/api/v1/rules | grep -o '"name":"[A-Za-z]*"'
curl -s http://localhost:9090/api/v1/alerts

# Scenario helper (starts its own port-forwards)
bash scripts/alerts-scenario.sh status
```

If `alerts-up.sh` was not run, Prometheus has no rules loaded (its rules
ConfigMap mount is optional so the observability base starts independently).
`alerts-up.sh` applies the layer and restarts both Alertmanager and Prometheus;
`alerts-down.sh` deletes the layer and restarts Prometheus.

## Induced-failure scenario

`bash scripts/alerts-scenario.sh <command>` drives the borrow path through Kong
while injecting an HTTP 500 fault into Fines via the dev waypoint:

- Fault: `platform/observability/alerts/scenarios/fines-fault-500.yaml`
  (`VirtualService` `fines-fault-500` in `dev`, hosts `fines`, abort 100% /
  HTTP 500, attached to the `waypoint` gateway).
- The script obtains a `member1` token from Kong
  (`/auth/realms/library/protocol/openid-connect/token`, dev demo password),
  resolves a book id from `/api/bff/catalog/books` (or `BOOK_ID`), applies the
  fault, loops `POST /api/bff/circulation/loans` with unique
  `Idempotency-Key`s, and polls Alertmanager (`/api/v2/alerts`) and the Mailpit
  search API (`/mailpit/api/v1/search`) for the expected `[FIRING]` email.
- It then removes the fault, stops traffic, and polls until the alert is gone
  from Alertmanager and the `[RESOLVED]` email is visible in Mailpit. A trap
  removes the fault if the script fails/times out.

```bash
bash scripts/alerts-scenario.sh borrow-saga   # BorrowSagaFailureRateHigh
bash scripts/alerts-scenario.sh circuit-open  # CircuitBreakerOpen
bash scripts/alerts-scenario.sh slo-burn      # BorrowSagaErrorBudgetBurn
bash scripts/alerts-scenario.sh all           # all three with one fault
bash scripts/alerts-scenario.sh status        # active alerts + sink messages
bash scripts/alerts-scenario.sh cleanup       # delete the fault if left behind
```

Tunables: `KONG_URL`, `ALERTS_ALERTMANAGER_URL`, `ALERTS_PROMETHEUS_URL`,
`ALERTS_MAILPIT_URL`, `ALERTS_SINK_EMAIL`, `BOOK_ID`, `MEMBER_TOKEN`,
`ALERTS_POLL_INTERVAL_SECONDS` (5), `ALERTS_ALERT_TIMEOUT_SECONDS` (420),
`ALERTS_TRAFFIC_INTERVAL_SECONDS` (1), `ALERTS_FAULT_SETTLE_SECONDS` (5).

Expected behavior: with 500s on Fines, Circulation returns `503` for borrow
requests and compensates the reserved copy; the failure ratio exceeds 10%,
the Resilience4j breaker to Fines opens after repeated failures, and the 2m
error-budget burn crosses 14.4x. Removing the fault lets the rate windows decay
and the alerts resolve; `send_resolved: true` delivers the `[RESOLVED]` email.

## Per-alert tour

### Borrow-saga failure rate

<a id="borrow-saga-failure-rate"></a>
- **Rule:** `BorrowSagaFailureRateHigh` — 5xx ratio on loan POSTs > 10% (1m
  rate, 30s `for`).
- **Trigger:** `bash scripts/alerts-scenario.sh borrow-saga`, or manually apply
  `platform/observability/alerts/scenarios/fines-fault-500.yaml` in `dev` and
  send repeated `POST /api/bff/circulation/loans` requests through Kong.
- **Observe:** Alertmanager `/api/v2/alerts` shows `BorrowSagaFailureRateHigh`
  with `severity=critical`, `service=circulation`; Mailpit receives
  `[FIRING] BorrowSagaFailureRateHigh (critical)` to `alerts@library.test`.
- **Clear:** delete the VirtualService (`scripts/alerts-scenario.sh cleanup`)
  and stop traffic; the 1m window decays below 10% and the alert resolves.

### SLO error-budget burn

<a id="slo-error-budget-burn"></a>
- **Rule:** `BorrowSagaErrorBudgetBurn` — 99% borrow-saga availability SLO,
  1% error budget over 30 days; error ratio / 0.01 > 14.4 over a 2m window
  (fast burn) for 30s.
- **Trigger:** same induces failure as above (`slo-burn` or `all`).
- **Observe:** Alertmanager shows `BorrowSagaErrorBudgetBurn`; Mailpit receives
  `[FIRING] BorrowSagaErrorBudgetBurn (critical)` with the current burn rate
  (`100x` at 100% failures).
- **Clear:** remove the fault and stop the failing traffic; the 2m window
  decays below 14.4x and the `[RESOLVED]` email arrives.

### Circuit open

<a id="circuit-open"></a>
- **Rule:** `CircuitBreakerOpen` — Resilience4j circuit breaker state `open`
  metric == 1 for 15s.
- **Trigger:** `bash scripts/alerts-scenario.sh circuit-open` (or `all`);
  repeated 500s from Fines open the Circulation → Fines breaker.
- **Observe:** Prometheus graph/query
  `resilience4j_circuitbreaker_state{state="open"}` is 1; Alertmanager shows
  `CircuitBreakerOpen`; Mailpit receives
  `[FIRING] CircuitBreakerOpen (critical)`.
- **Clear:** remove the fault, wait for the breaker's half-open/closed
  transitions and metric to drop to 0; the alert resolves and the
  `[RESOLVED]` email arrives.

### Service down

<a id="service-down"></a>
- **Rule:** `ServiceDown` — `up{job=~"services|otel-collector|kafka-exporter"} == 0`
  for 1m.
- **Trigger:** `kubectl -n observability scale deployment/kafka-exporter --replicas=0`
  (or stop/break a scrape target, e.g. kill a service pod behind a scrape
  annotation).
- **Observe:** Alertmanager `ServiceDown` with the job/instance labels; Mailpit
  `[FIRING] ServiceDown (critical)`.
- **Clear:** restore the target; `up` returns to 1 and the alert resolves.

### High error rate and latency

<a id="high-error-rate-and-latency"></a>
- **Rules:** `HighHttpErrorRate` (per-service 5xx ratio > 5% over 5m) and
  `HighRequestLatencyP95` (per-service p95 > 1s over 5m).
- **Trigger:** apply a sustained HTTP 500 fault (`fines-fault-500.yaml`) for
  error rate, or an Istio delay fault (e.g. 2s abort/delay VirtualService on
  Fines) for latency, while generating traffic.
- **Observe:** Alertmanager shows the warning with `application=<service>`;
  Mailpit receives `[FIRING] HighHttpErrorRate (warning)` /
  `[FIRING] HighRequestLatencyP95 (warning)`.
- **Clear:** remove the fault; both resolve after the 5m windows decay.

### DLQ

<a id="dlq"></a>
- **Rules:** `DlqMessagesDetected` (new `*.dlq` topic offsets in the last 2m)
  and `ConsumerLagHigh` (consumer lag > 100 for 5m).
- **Trigger:** produce a poison message onto `circulation.events` (see ticket
  19's DLQ scenario/test) so Fines retries and routes it to
  `circulation.events.dlq`.
- **Observe:** kafka-exporter exposes `kafka_topic_partition_current_offset{topic="circulation.events.dlq"}`;
  Alertmanager shows `DlqMessagesDetected` and Mailpit receives
  `[FIRING] DlqMessagesDetected (warning)`. Inspect with
  `make inspect-dlq`.
- **Clear:** replay/drain the DLQ messages; once no new offsets arrive over
  2m the alert resolves.

## Troubleshooting

- **No rules in Prometheus:** `curl -s localhost:9090/api/v1/rules` after
  `bash scripts/alerts-up.sh`; the script restarts Prometheus so the optional
  `prometheus-alert-rules` ConfigMap is mounted. Check
  `kubectl -n observability get configmap prometheus-alert-rules`.
- **Alert fires but no email:** check Mailpit is running in namespace
  `mailpit` (`kubectl -n mailpit get deployment mailpit`), check Alertmanager
  logs (`kubectl -n observability logs deployment/alertmanager`), and look for
  the alert at `http://localhost:8000/mailpit` (recipient
  `alerts@library.test`).
- **Fault has no effect on borrow:** confirm the VirtualService is applied
  (`kubectl -n dev get virtualservice fines-fault-500`) and that the dev
  waypoint has programmed it; the `dev` namespace uses ambient mode with
  Gateway `waypoint`. Delete it with `scripts/alerts-scenario.sh cleanup`.
- **Borrow failures do not produce metrics:** service JARs must include
  `micrometer-registry-prometheus` / `micrometer-tracing-bridge-otel` /
  `opentelemetry-exporter-otlp` and the instrumentation env (see
  `docs/observability.md`); RED metric names are
  `http_server_requests_seconds_count` / `_bucket` with `application`, `uri`,
  `method`, `status` tags.
- **Circuit alert never fires:** ticket 25's Resilience4j breaker must expose
  its state metric; the rule also accepts the fallback gauge names listed
  above.

## Static verification status

`tests/alerts_test.sh` validates without a cluster: the alerts Kustomize
render, the three required rules plus supporting rules, Alertmanager routing
to Mailpit with `send_resolved`, Prometheus's optional rule mount/alertmanager
target, the fault manifest, and the scenario scripts against stubbed
`kubectl`/`curl` (firing, Mailpit visibility, fault removal, resolution). The
live induced-failure run against the kind cluster was **not** executed by this
worker (shared cluster owned by the coordinator/parallel workers).
