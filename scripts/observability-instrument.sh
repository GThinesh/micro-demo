#!/usr/bin/env bash
# Additive instrumentation patch for the dev service Deployments (no shared
# service files edited): injects the OpenTelemetry/Micrometer OTLP endpoints,
# W3C tracecontext propagation, structured JSON logging (ECS) and Prometheus
# scrape annotations. Requires the Actuator/Micrometer OTel dependencies from
# docs/observability.md in the service jars.
# Usage: observability-instrument.sh [--undo] [--dry-run]
set -euo pipefail

ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
cd "$ROOT"
export PATH="$HOME/.local/bin:$PATH"

MODE="apply"
DRY_RUN=0
while [ $# -gt 0 ]; do
  case "$1" in
    --undo) MODE="undo"; shift ;;
    --dry-run) DRY_RUN=1; shift ;;
    -h|--help)
      echo "usage: observability-instrument.sh [--undo] [--dry-run]"
      exit 0
      ;;
    *)
      echo "observability-instrument: unknown argument '$1'" >&2
      exit 2
      ;;
  esac
done

if ! command -v kubectl >/dev/null 2>&1; then
  echo "observability-instrument: kubectl not found; run make up first" >&2
  exit 1
fi

SERVICES=(catalog search members circulation fines notifications bff)
ENV_KEYS=(
  POD_NAME
  OTEL_SERVICE_NAME
  OTEL_EXPORTER_OTLP_ENDPOINT
  OTEL_EXPORTER_OTLP_PROTOCOL
  OTEL_TRACES_EXPORTER
  OTEL_METRICS_EXPORTER
  OTEL_LOGS_EXPORTER
  OTEL_PROPAGATORS
  OTEL_RESOURCE_ATTRIBUTES
  MANAGEMENT_OTLP_TRACING_ENDPOINT
  MANAGEMENT_TRACING_SAMPLING_PROBABILITY
  MANAGEMENT_METRICS_TAGS_APPLICATION
  MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE
  LOGGING_STRUCTURED_FORMAT_CONSOLE
)

apply_service() {
  local service="$1"
  local patch
  patch="$(cat <<EOF
{
  "spec": {
    "template": {
      "metadata": {
        "annotations": {
          "prometheus.io/scrape": "true",
          "prometheus.io/port": "8080",
          "prometheus.io/path": "/api/${service}/actuator/prometheus"
        }
      },
      "spec": {
        "containers": [
          {
            "name": "${service}",
            "env": [
              {"name": "POD_NAME", "valueFrom": {"fieldRef": {"fieldPath": "metadata.name"}}},
              {"name": "OTEL_SERVICE_NAME", "value": "${service}"},
              {"name": "OTEL_EXPORTER_OTLP_ENDPOINT", "value": "http://otel-collector.observability.svc.cluster.local:4318"},
              {"name": "OTEL_EXPORTER_OTLP_PROTOCOL", "value": "http/protobuf"},
              {"name": "OTEL_TRACES_EXPORTER", "value": "otlp"},
              {"name": "OTEL_METRICS_EXPORTER", "value": "otlp"},
              {"name": "OTEL_LOGS_EXPORTER", "value": "otlp"},
              {"name": "OTEL_PROPAGATORS", "value": "tracecontext,baggage"},
              {"name": "OTEL_RESOURCE_ATTRIBUTES", "value": "service.namespace=dev,deployment.environment=dev,k8s.namespace.name=dev,k8s.pod.name=\$(POD_NAME)"},
              {"name": "MANAGEMENT_OTLP_TRACING_ENDPOINT", "value": "http://otel-collector.observability.svc.cluster.local:4318/v1/traces"},
              {"name": "MANAGEMENT_TRACING_SAMPLING_PROBABILITY", "value": "1.0"},
              {"name": "MANAGEMENT_METRICS_TAGS_APPLICATION", "value": "${service}"},
              {"name": "MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE", "value": "health,info,metrics,prometheus"},
              {"name": "LOGGING_STRUCTURED_FORMAT_CONSOLE", "value": "ecs"}
            ]
          }
        ]
      }
    }
  }
}
EOF
)"
  if [ "$DRY_RUN" = 1 ]; then
    echo "dry-run: kubectl -n dev patch deployment/${service} --type=strategic --patch <instrumentation for ${service}>"
    return 0
  fi
  kubectl -n dev patch "deployment/${service}" --type=strategic --patch "$patch" >/dev/null
}

undo_service() {
  local service="$1"
  if [ "$DRY_RUN" = 1 ]; then
    echo "dry-run: kubectl -n dev set env deployment/${service} ${ENV_KEYS[*]/%/-}"
    echo "dry-run: kubectl -n dev patch deployment/${service} --type=strategic --patch <remove prometheus annotations>"
    return 0
  fi
  local removals=()
  local key
  for key in "${ENV_KEYS[@]}"; do
    removals+=("${key}-")
  done
  kubectl -n dev set env "deployment/${service}" "${removals[@]}" >/dev/null
  kubectl -n dev patch "deployment/${service}" --type=strategic --patch \
    '{"spec":{"template":{"metadata":{"annotations":{"prometheus.io/scrape":null,"prometheus.io/port":null,"prometheus.io/path":null}}}}}' >/dev/null
}

for service in "${SERVICES[@]}"; do
  if [ "$MODE" = "undo" ]; then
    undo_service "$service"
  else
    apply_service "$service"
  fi
done

if [ "$DRY_RUN" = 1 ]; then
  echo "observability-instrument: dry-run complete (${MODE})"
elif [ "$MODE" = "undo" ]; then
  echo "observability-instrument: removed instrumentation env and annotations from ${#SERVICES[@]} dev deployments"
else
  echo "observability-instrument: instrumented ${#SERVICES[@]} dev deployments for OTLP (collector observability:4318) and Prometheus scrape"
fi
