# Observability baseline (ticket 21)

A lean, memory-capped and toggleable observability layer: OpenTelemetry
Collector, Prometheus, Grafana, Loki, Tempo and a small kafka-exporter for DLQ
metrics. Everything lives in the `observability` namespace, which is
deliberately **outside** the ambient mesh (no `istio.io/dataplane-mode` label)
so scraping, OTLP ingest and SMTP never cross a waypoint.

```
Services (OTLP traces/metrics/logs, W3C traceparent)
   │  Kong / BFF / Circulation / Catalog(gRPC) / Fines / Notifications / Search / Members
   ▼
OTel Collector  ──traces──▶ Tempo :3200/4317
  :4317/:4318   ──metrics─▶ :8889 (Prometheus exporter) ◀── scrape ── Prometheus :9090
  filelog       ──logs────▶ Loki :3100                         │
                                                               ├─ rules (alerts layer)
                                                               └─ alerting → Alertmanager :9093
Grafana :3000 ── Prometheus + Loki (trace_id derived field) + Tempo (tracesToLogsV2)
```

## Artifacts

| Path | Purpose |
|---|---|
| `platform/observability/base/` | Namespace, OTel Collector, Prometheus + RBAC, Grafana + provisioned datasources/dashboards, Loki, Tempo, kafka-exporter, dashboard JSON |
| `platform/observability/kustomization.yaml` | Default layer (= `profiles/full`) |
| `platform/observability/profiles/full/` | Full profile: collector + Prometheus + Grafana + Loki + Tempo + kafka-exporter |
| `platform/observability/profiles/lean/` | Metrics-only profile: removes Loki/Tempo, replaces collector config with metrics-only pipeline and Grafana datasources with Prometheus only |
| `platform/observability/instrumentation/` | Kustomize Component (strategic patches) adding OTLP/metrics/logging env + Prometheus scrape annotations to the seven dev service Deployments |
| `platform/observability/grafana-cloud/` | Optional second OTel pipeline to Grafana Cloud free tier (not applied by default) |
| `platform/observability/alerts/` | Alertmanager + Prometheus rules + fault-injection manifest (ticket 27, see `docs/observability-alerts-tour.md`) |
| `scripts/observability-up.sh` | Apply `full` (default) or `lean` profile; creates `grafana-admin` secret if missing; waits for rollouts |
| `scripts/observability-down.sh` | Toggle the layer off by deleting the `observability` namespace |
| `scripts/observability-instrument.sh` | Additive patch to dev Deployments (env + pod annotations); `--undo`, `--dry-run` |
| `scripts/alerts-up.sh` / `alerts-down.sh` / `alerts-scenario.sh` | Deploy/toggle alerts and run the induced-failure scenario |
| `tests/observability_test.sh` / `tests/alerts_test.sh` | Cluster-free behavior + manifest assertions |

## Memory budget

Every component has explicit CPU/memory requests and limits, with runtime
memory limits too (`GOMEMLIMIT`, collector `memory_limiter` at 96 MiB,
Prometheus TSDB capped at 128 MB / 6h, Loki 24h retention, Tempo 1h retention).

| Component | Requests | Limits |
|---|---|---|
| otel-collector | 100m / 50Mi | 500m / 128Mi |
| prometheus | 100m / 128Mi | 500m / 256Mi |
| grafana | 50m / 64Mi | 500m / 192Mi |
| loki | 50m / 64Mi | 500m / 192Mi |
| tempo | 50m / 64Mi | 500m / 192Mi |
| kafka-exporter | 25m / 32Mi | 100m / 64Mi |
| **Full profile total** | **375m / 402Mi** | **2600m / 1024Mi (1.00 GiB)** |
| **Lean profile total** (no Loki/Tempo) | 275m / 274Mi | 1600m / 640Mi |
| Alertmanager (alerts layer) | 25m / 32Mi | 250m / 96Mi |
| **Full + alerts** | **400m / 434Mi** | **2850m / 1120Mi (1.09 GiB)** |
| Optional Grafana Cloud collector | 50m / 64Mi | 250m / 128Mi |
| Full + alerts + cloud pipeline | 450m / 498Mi | 3100m / 1248Mi |

**Documented budget:** the default full stack plus alerts must stay at or below
**1.25 GiB (1280 MiB) of container memory limits**; even with the optional
Grafana Cloud pipeline the total is 1248 MiB. `tests/observability_test.sh`
computes the limits from the rendered manifests and fails if the budget is
exceeded.

## Profiles and toggles

```bash
bash scripts/observability-up.sh                  # full profile (default)
bash scripts/observability-up.sh --profile lean   # metrics-only, omits Loki/Tempo
bash scripts/observability-down.sh                # remove the whole layer
OBSERVABILITY_PROFILE=lean bash scripts/observability-up.sh
```

Raw Kustomize rendering also works: `kubectl kustomize platform/observability`,
`kubectl kustomize platform/observability/profiles/full`,
`kubectl kustomize platform/observability/profiles/lean`.

Access (the layer is not exposed through Kong):

```bash
kubectl -n observability port-forward svc/grafana 3000:3000
kubectl -n observability get secret grafana-admin -o jsonpath='{.data.admin-password}' | base64 -d
kubectl -n observability port-forward svc/prometheus 9090:9090
```

Grafana has everything provisioned as code: Prometheus (default), Loki with a
derived field that extracts `trace_id` from JSON logs and links to Tempo, and
Tempo with `tracesToLogsV2` linking back to Loki for the same trace. The
dashboards are `Library RED metrics and mesh mTLS` (`library-red-mesh`) and
`Library traces and correlated logs` (`library-trace-logs`):

- RED per service: request rate, 5xx ratio, p95 latency.
- Mesh topology and mTLS: `istio_requests_total` grouped by source workload,
  destination service and `connection_security_policy` (L7 waypoint), the
  ztunnel `istio_tcp_connections_opened_total` L4 view, and an mTLS traffic
  share stat.
- Scrape targets up and DLQ offsets from kafka-exporter.

The lean profile keeps the metrics dashboards and rules working; Loki/Tempo
panels and trace-log correlation require the full profile.

## Instrumentation and traceparent wiring

The shared service files (`services/*/pom.xml`, `services/*/src/main/resources/application.yml`,
`services/*/k8s/*.yaml`, `platform/kong.yaml`) are owned by other workers and
were **not** edited here. Apply instrumentation additively in either of two ways:

1. `bash scripts/observability-instrument.sh` patches the seven dev
   Deployments (`catalog search members circulation fines notifications bff`)
   with the OTel/metrics/logging env vars and Prometheus pod annotations;
   `--undo` removes them. This triggers a rollout of each Deployment.
2. Include `platform/observability/instrumentation` as a Kustomize Component in
   a kustomization that owns those dev Deployments.

The env patch sets:

- `OTEL_SERVICE_NAME`, `OTEL_RESOURCE_ATTRIBUTES` (includes `k8s.pod.name` via `POD_NAME`),
  `OTEL_EXPORTER_OTLP_ENDPOINT=http://otel-collector.observability.svc.cluster.local:4318`,
  `OTEL_EXPORTER_OTLP_PROTOCOL=http/protobuf`, OTLP exporters for traces/metrics/logs,
  `OTEL_PROPAGATORS=tracecontext,baggage`.
- Spring Boot/Micrometer: `MANAGEMENT_OTLP_TRACING_ENDPOINT=.../v1/traces`,
  `MANAGEMENT_TRACING_SAMPLING_PROBABILITY=1.0`,
  `MANAGEMENT_METRICS_TAGS_APPLICATION=<service>`,
  `MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE=health,info,metrics,prometheus`.
- `LOGGING_STRUCTURED_FORMAT_CONSOLE=ecs` for structured JSON logs.
- Pod annotations `prometheus.io/scrape=true`, `prometheus.io/port=8080`,
  `prometheus.io/path=/api/<service>/actuator/prometheus` for the `services`
  scrape job (the same series are also exported over OTLP to the collector).

For the env patch to have an effect, add these dependencies to each service
pom (shared-file integration lines for the owner of `services/pom.xml` /
service poms — Spring Boot 4.2.1 manages the versions):

```xml
<dependency>
  <groupId>org.springframework.boot</groupId>
  <artifactId>spring-boot-starter-actuator</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-registry-prometheus</artifactId>
</dependency>
<dependency>
  <groupId>io.micrometer</groupId>
  <artifactId>micrometer-tracing-bridge-otel</artifactId>
</dependency>
<dependency>
  <groupId>io.opentelemetry</groupId>
  <artifactId>opentelemetry-exporter-otlp</artifactId>
</dependency>
```

Equivalent `application.yml` defaults (optional if the env patch is applied):

```yaml
management:
  tracing:
    sampling:
      probability: 1.0
  otlp:
    tracing:
      endpoint: http://otel-collector.observability.svc.cluster.local:4318/v1/traces
  metrics:
    tags:
      application: ${spring.application.name}
  endpoints:
    web:
      exposure:
        include: health,info,metrics,prometheus
logging:
  structured:
    format:
      console: ecs
```

**traceparent propagation.** The W3C `traceparent` header is already forwarded
by BFF (`BffController` copies `traceparent` to downstream calls) and stored in
every outbox event envelope (`traceparent` column and Avro field). With the
OTel tracing bridge/agent enabled:

- HTTP: Spring MVC/HTTP client instrumentation propagates `traceparent` from
  Kong/BFF to Circulation, Fines, Members, Catalog, Notifications and Search.
  Kong should also be instrumented at the edge by enabling Kong's
  `opentelemetry` plugin (`platform/kong.yaml`, shared-file integration line:
  plugin `opentelemetry` with `endpoint: http://otel-collector.observability.svc.cluster.local:4318/v1/traces`,
  `propagation: {extract: [w3c], inject: [w3c], default_format: w3c}` and
  `sampling_rate: 1.0`; W3C propagation carries `traceparent`) so the trace
  starts at the gateway.
- gRPC: the OTel gRPC instrumentation propagates the trace context on the
  Circulation → Catalog `ReserveCopies`/`ReleaseCopies` channel.
- Kafka: outbox events carry `traceparent`; consumers should continue the trace
  by extracting that header into the current OTel context (for example
  `W3CTraceContextPropagator` / `Span.current()` parent from the envelope's
  `traceparent` field) before handling the record, so the Fines/Notifications
  consumer spans and logs share the same trace id.
- Logs: with `logging.structured.format.console=ecs` and OTel tracing, each
  JSON line carries `trace_id`/`span_id` (or ECS trace fields) which the Loki
  datasource's derived field turns into a Tempo link.

### Following one borrow request end to end

1. Borrow a book through the SPA/Kong (`POST /api/bff/circulation/loans` or the
   SPA borrow action) with a client-generated `traceparent` header or via Kong's
   OTel plugin.
2. In Grafana → Explore → Tempo, search `service.name = circulation` (or paste
   the trace id); the single trace contains the Kong/BFF/Circulation spans, the
   Catalog gRPC spans, the Fines HTTP call, Circulation's outbox/Kafka publish
   and the Fines/Notifications consumer span (`span.kind=consumer`).
3. Click from a span/log to Loki (or open a log line and click `trace_id`) to
   see the JSON logs for that trace: `{namespace="dev"} |= "<trace-id>"`.
4. The RED dashboard shows the matching request rate/error/latency and the mesh
   panels show the `dev` waypoint and ztunnel `mutual_tls` flows for the call.

## Optional second OTel pipeline to Grafana Cloud free tier

Not applied by default. `platform/observability/grafana-cloud/` contains a
separate memory-capped collector (64Mi request / 128Mi limit) that receives
OTLP and exports via `otlphttp/grafana_cloud` with basic auth from a Secret:

```bash
kubectl -n observability create secret generic grafana-cloud-otel \
  --from-literal=GRAFANA_CLOUD_OTLP_ENDPOINT='https://otlp-gateway-<zone>.grafana.net/otlp' \
  --from-literal=GRAFANA_CLOUD_INSTANCE_ID='<stack-instance-id>' \
  --from-literal=GRAFANA_CLOUD_API_TOKEN='<access-policy-token>'
kubectl apply -k platform/observability/grafana-cloud
```

Point services/agents at `otel-collector-grafana-cloud.observability.svc.cluster.local:4318`
(alongside or instead of the local collector), or fan out from an edge
collector. The free tier accepts OTLP traces/metrics/logs; local Prometheus,
Loki, Tempo and dashboards remain the primary demo path.

## Verification (static)

This worker did not run `make deploy`/`kubectl apply` against the local
cluster (parallel workers share it). Verified without a cluster:

```bash
bash tests/observability_test.sh   # scripts with stubbed kubectl, kustomize render, YAML/JSON/budget assertions
bash tests/alerts_test.sh          # alert rules, Alertmanager config, scenario scripts
```

Both suites render the Kustomize overlays with `kubectl kustomize` and parse the
YAML/JSON. Live verification after integration:

```bash
bash scripts/observability-up.sh
bash scripts/observability-instrument.sh    # after actuator/micrometer deps are in the jars
bash scripts/alerts-up.sh
make smoke
```

Then use the Grafana port-forward above to confirm datasources, both
dashboards and one borrow trace.
