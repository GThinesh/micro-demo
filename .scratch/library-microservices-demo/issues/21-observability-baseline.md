# 21: Observability baseline: OTel, Prometheus, Grafana, Loki, Tempo, dashboards

**What to build:** A lean, memory-capped observability stack where every service's traffic, logs, and traces are visible and one borrow request can be followed end to end across HTTP, gRPC, and Kafka.

**Blocked by:** 20 BFF aggregation + Pact contracts + SPA via BFF, 08 Event backbone: Redpanda, schema registry & Catalog outbox, 06 Istio ambient mesh & STRICT mTLS

**Status:** ready-for-agent

- [ ] OTel Collector, Prometheus, Grafana, Loki, and Tempo are deployed memory-capped as a toggleable Kustomize layer
- [ ] Services emit OpenTelemetry traces, RED metrics, and structured JSON logs; `traceparent` propagates over HTTP, gRPC, and Kafka headers
- [ ] Grafana dashboards show RED metrics per service and mesh topology/mTLS status
- [ ] One borrow request produces a single trace spanning Kong, BFF, Circulation, Catalog (gRPC), Fines, and the async Kafka consumer; logs in Loki correlate to that trace
- [ ] A second optional OTel pipeline to Grafana Cloud free tier is documented (config, not required to run)
- [ ] Total observability memory footprint stays within the documented budget
