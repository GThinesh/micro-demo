#!/usr/bin/env bash
# The eleven guided scenarios. Sourced by scripts/tour.sh; defines metadata
# arrays and run_scenario_1 .. run_scenario_11.
#
# Optional scenario script env overrides (for tests and for locating layer
# scripts once their tickets land):
#   TOUR_E2E_SCRIPT, TOUR_CANARY_SCRIPT, TOUR_FAULT_INJECTION_SCRIPT,
#   TOUR_POD_KILL_SCRIPT, TOUR_AUTOSCALING_SCRIPT, TOUR_SUPPLY_CHAIN_SCRIPT,
#   TOUR_GITOPS_SCRIPT, TOUR_IDP_SCRIPT, TOUR_VAULT_PROOF_SCRIPT.

SCENARIO_COUNT=11
SCENARIO_SLUGS=(
  borrow-saga
  return-fine-notify
  holds-waitlist
  search-cqrs
  pii-audit
  oidc-gateway
  mtls-canary
  resilience-scale
  supply-chain
  gitops-drift
  idp-scaffold
)
SCENARIO_TITLES=(
  "Borrow saga happy path + unpaid-fine/suspended compensation"
  "Return -> fine accrual -> notification"
  "Hold/waitlist FIFO, ready notification and expiry"
  "CQRS search index lag and rebuild"
  "PII ciphertext + Vault Transit key flow + audit tamper detection"
  "OIDC login, JWT validation at Kong/services, role checks, 429"
  "STRICT mTLS proof + Catalog v2 canary 10% -> 50% -> 100%"
  "Fault injection -> circuit breaker/fallback; pod kill reroute; HPA under k6"
  "Signed image admitted / unsigned rejected; SBOM; SOPS secrets"
  "GitOps overlay sync, drift OutOfSync and rollback"
  "Backstage scaffolder creates Reviews service; repo/CI/ArgoCD/catalog appear"
)
SCENARIO_PREREQS=(
  "cluster + Kong + SPA (core)"
  "cluster + Kong + Mailpit (core)"
  "cluster + Kong + Redis (core)"
  "cluster + Kong + Meilisearch (core)"
  "cluster + Kong + Vault + Postgres (core)"
  "cluster + Kong + Keycloak (core)"
  "core; Catalog v2 canary needs optional Argo Rollouts layer (ticket 23)"
  "core; HPA sub-step needs metrics-server/HPAs (ticket 26)"
  "optional Kyverno/supply-chain layer (ticket 24)"
  "optional ArgoCD/gitops layer (ticket 22)"
  "optional Backstage IDP host process (tickets 28/29)"
)
SCENARIO_STATUS=(
  "PASS - Playwright loans+fines journeys and circulation/fines integration suites verified in tickets 14-15/20"
  "PASS - Playwright notifications journey + Mailpit email verified in ticket 16"
  "PASS - Playwright holds journey + circulation FIFO/expiry tests verified in ticket 17"
  "PASS - Playwright search journey + search index-lag/rebuild tests verified in ticket 09"
  "PASS - live vault-pii-proof and audit tamper detection verified in tickets 11/18"
  "PASS - Playwright catalog/members journeys, 401/403 role checks and Kong 429 verified in tickets 05/07/20"
  "PARTIAL - mTLS proof PASS (make test-mesh); canary SKIP until the Argo Rollouts layer (ticket 23) is deployed"
  "PENDING - fault-injection/pod-kill scripts present (ticket 25); HPA under k6 SKIP until metrics-server/HPAs (ticket 26) are installed"
  "PENDING - supply-chain layer (Kyverno verifyImages, SBOM, SOPS; ticket 24) not deployed; tour skips with guidance"
  "PENDING - ArgoCD/gitops layer (ticket 22) not installed yet; platform/gitops overlays exist; tour skips until deployed"
  "PENDING - Backstage IDP/scaffolder (tickets 28/29) not verified running; tour skips until the host portal is started"
)
SCENARIO_DRY_RUN_HINTS=(
  "scripts/e2e.sh e2e/loans.spec.ts e2e/fines.spec.ts"
  "scripts/e2e.sh e2e/notifications.spec.ts"
  "scripts/e2e.sh e2e/holds.spec.ts"
  "scripts/e2e.sh e2e/search.spec.ts"
  "make test-vault-pii; mint librarian token; tamper latest audit_record payload via psql; GET /api/circulation/audit/verify; restore"
  "scripts/e2e.sh e2e/catalog.spec.ts e2e/members.spec.ts; anonymous POST catalog -> 401; member GET /api/fines -> 403; librarian -> 200"
  "scripts/mesh-proof.sh; scripts/canary-scenario.sh when Argo Rollouts layer is deployed"
  "scripts/resilience-fault-injection.sh all; scripts/resilience-pod-kill.sh catalog; scripts/autoscaling-demo.sh (needs HPAs)"
  "optional Kyverno supply-chain scenario script (ticket 24); CI Trivy/Syft/cosign + SOPS evidence"
  "scripts/gitops-drift-proof.sh when ArgoCD is installed (scripts/gitops-up.sh --wait)"
  "scripts/scaffold-reviews.sh when Backstage host portal is running (scripts/backstage-up.sh --detach)"
)

E2E_SCRIPT="${TOUR_E2E_SCRIPT:-$ROOT/scripts/e2e.sh}"

scenario_index_from_name() {
  local name="$1" i
  case "$name" in
    ''|*[!0-9]*) ;;
    *)
      if [ "$name" -ge 1 ] && [ "$name" -le "$SCENARIO_COUNT" ]; then
        printf '%s' "$name"
        return 0
      fi
      return 1 ;;
  esac
  for i in $(seq 1 "$SCENARIO_COUNT"); do
    if [ "${SCENARIO_SLUGS[$((i - 1))]}" = "$name" ]; then
      printf '%s' "$i"
      return 0
    fi
  done
  return 1
}

# --- Scenario 1 -------------------------------------------------------------
run_scenario_1() {
  local title="${SCENARIO_TITLES[0]}"
  scenario_begin 1 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -f "$E2E_SCRIPT" ]; then
      run_substep "Playwright: borrow/return happy path + unpaid-fine and suspended compensation journeys" \
        bash "$E2E_SCRIPT" e2e/loans.spec.ts e2e/fines.spec.ts
    else
      fail_substep "Playwright borrow/fines journeys" "scripts/e2e.sh not found"
    fi
    hint "UI: http://localhost:${KONG_HOST_PORT}/loans and /fines and book detail; API: GET /api/bff/home; saga: GET /api/circulation/sagas/{id}"
    hint "Events: make verify-circulation-events && make verify-fines-events"
  fi
  scenario_end 1 "$title"
}

# --- Scenario 2 -------------------------------------------------------------
run_scenario_2() {
  local title="${SCENARIO_TITLES[1]}"
  scenario_begin 2 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -f "$E2E_SCRIPT" ]; then
      run_substep "Playwright: return -> fine accrual -> notification inbox + Mailpit email" \
        bash "$E2E_SCRIPT" e2e/notifications.spec.ts
    else
      fail_substep "Playwright notifications journey" "scripts/e2e.sh not found"
    fi
    hint "Inbox UI: /notifications; Mailpit: $KONG/mailpit/; events: make verify-fines-events"
  fi
  scenario_end 2 "$title"
}

# --- Scenario 3 -------------------------------------------------------------
run_scenario_3() {
  local title="${SCENARIO_TITLES[2]}"
  scenario_begin 3 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -f "$E2E_SCRIPT" ]; then
      run_substep "Playwright: zero-copy hold -> FIFO position -> return promotes hold READY -> notification -> collect" \
        bash "$E2E_SCRIPT" e2e/holds.spec.ts
    else
      fail_substep "Playwright holds journey" "scripts/e2e.sh not found"
    fi
    hint "Holds UI: /holds; expiry trigger: POST /api/circulation/holds/expiry/run?asOf=<ISO>; events: make verify-circulation-events"
  fi
  scenario_end 3 "$title"
}

# --- Scenario 4 -------------------------------------------------------------
run_scenario_4() {
  local title="${SCENARIO_TITLES[3]}"
  scenario_begin 4 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -f "$E2E_SCRIPT" ]; then
      run_substep "Playwright: new catalog write lags search, reindex catches up" \
        bash "$E2E_SCRIPT" e2e/search.spec.ts
    else
      fail_substep "Playwright search journey" "scripts/e2e.sh not found"
    fi
    step_line "Search index-lag metric exposed on /api/search/actuator/metrics/search.index.lag"
    printf '%s     $ curl -fsS %s/api/search/actuator/metrics/search.index.lag%s\n' \
      "$C_DIM" "$KONG" "$C_OFF"
    curl -fsS --max-time "$TOUR_CURL_TIMEOUT" "$KONG/api/search/actuator/metrics/search.index.lag" >/dev/null 2>&1 \
      && pass_substep "search.index.lag metric endpoint responds" \
      || fail_substep "search.index.lag metric endpoint responds" "GET /api/search/actuator/metrics/search.index.lag failed"
    hint "Search API: GET /api/search/books?q=clean; rebuild: GET/POST /api/search/books/reindex; metric: search.index.lag"
  fi
  scenario_end 4 "$title"
}

# --- Scenario 5 -------------------------------------------------------------
audit_verify() {
  local token="$1"
  curl -fsS --max-time "$TOUR_CURL_TIMEOUT" -H "Authorization: Bearer $token" \
    "$KONG/api/circulation/audit/verify" 2>/dev/null
}

run_scenario_5() {
  local title="${SCENARIO_TITLES[4]}"
  scenario_begin 5 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -n "${TOUR_VAULT_PROOF_SCRIPT:-}" ]; then
      run_substep "Vault Transit key disable/restore proof (PII reads fail 503, then recover 200)" \
        bash "$TOUR_VAULT_PROOF_SCRIPT"
    else
      run_substep "Vault Transit key disable/restore proof (make test-vault-pii)" \
        make -C "$ROOT" test-vault-pii
    fi

    local token="" audit_count="" before tampered after
    if token="$(mint_token librarian1 librarian-demo-pass)"; then
      pass_substep "Minted librarian token for audit endpoints"
    else
      fail_substep "Mint librarian token for audit endpoints" "Keycloak token endpoint did not return an access token"
    fi
    if [ -n "$token" ]; then
      if before="$(audit_verify "$token")" && [ -n "$before" ]; then
        if [ "$(json_field valid <<<"$before")" = "true" ]; then
          pass_substep "Audit hash chain verifies clean ($(json_field recordsChecked <<<"$before") records)"
        else
          fail_substep "Audit hash chain verifies clean" "verify returned valid!=$(json_field valid <<<"$before")"
        fi
      else
        fail_substep "Audit hash chain verifies clean" "GET /api/circulation/audit/verify failed"
      fi

      audit_count="$(kubectl -n dev exec statefulset/postgres -- psql -U postgres -d circulation -tAc \
        "SELECT count(*) FROM audit_record" 2>/dev/null | tr -d '[:space:]\r' || true)"
      if [ -z "$audit_count" ] || [ "$audit_count" = "0" ]; then
        skip_substep "Live audit tamper/restore" "no audit rows yet (run scenario 1 or 2 first)"
      else
        if run_substep "Tamper the latest audit row payload in PostgreSQL" \
            kubectl -n dev exec statefulset/postgres -- psql -U postgres -d circulation -v ON_ERROR_STOP=1 \
            -c "UPDATE audit_record SET payload = payload || '-TAMPERED' WHERE seq = (SELECT max(seq) FROM audit_record)"; then
          if tampered="$(audit_verify "$token")" && [ -n "$tampered" ]; then
            if [ "$(json_field valid <<<"$tampered")" = "false" ]; then
              pass_substep "Verifier detects tampered row (position $(json_field tamperedPosition <<<"$tampered"): $(json_field message <<<"$tampered"))"
            else
              fail_substep "Verifier detects tampered row" "verify still reported valid after SQL tamper"
            fi
          else
            fail_substep "Verifier detects tampered row" "GET /api/circulation/audit/verify failed after tamper"
          fi
        fi
        if run_substep "Restore the tampered audit row" \
            kubectl -n dev exec statefulset/postgres -- psql -U postgres -d circulation -v ON_ERROR_STOP=1 \
            -c "UPDATE audit_record SET payload = left(payload, length(payload) - 9) WHERE seq = (SELECT max(seq) FROM audit_record)"; then
          if after="$(audit_verify "$token")" && [ -n "$after" ]; then
            if [ "$(json_field valid <<<"$after")" = "true" ]; then
              pass_substep "Audit chain verifies clean again after restore"
            else
              fail_substep "Audit chain verifies clean again after restore" "verify still reports a tamper"
            fi
          else
            fail_substep "Audit chain verifies clean again after restore" "GET /api/circulation/audit/verify failed"
          fi
        fi
      fi
    fi
    hint "PII store: members rows have pii_wrapped_key + email/phone/address_ciphertext (no plaintext); psql -U postgres -d members"
    hint "Audit UI: /audit; anchors: POST /api/circulation/audit/anchors -> MinIO/GCS audit-anchors/"
  fi
  scenario_end 5 "$title"
}

# --- Scenario 6 -------------------------------------------------------------
run_scenario_6() {
  local title="${SCENARIO_TITLES[5]}"
  scenario_begin 6 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    if [ -f "$E2E_SCRIPT" ]; then
      run_substep "Playwright: OIDC PKCE login, gateway/service JWT checks, role gates, partner API key and 429 burst" \
        bash "$E2E_SCRIPT" e2e/catalog.spec.ts e2e/members.spec.ts
    else
      fail_substep "Playwright catalog/members journeys" "scripts/e2e.sh not found"
    fi

    local code member_token librarian_token
    code="$(http_code GET "$KONG/api/catalog/books")"
    if [ "$code" = "200" ]; then
      pass_substep "Public catalog read is 200"
    else
      fail_substep "Public catalog read is 200" "got HTTP $code"
    fi

    code="$(http_code POST "$KONG/api/catalog/books" "" '{}')"
    if [ "$code" = "401" ]; then
      pass_substep "Anonymous catalog write rejected 401 at Kong"
    else
      fail_substep "Anonymous catalog write rejected 401 at Kong" "got HTTP $code"
    fi

    if member_token="$(mint_token member1 member-demo-pass)"; then
      code="$(http_code GET "$KONG/api/fines" "$member_token")"
      if [ "$code" = "403" ]; then
        pass_substep "Member token rejected 403 on librarian/admin fines list (service role check)"
      else
        fail_substep "Member token rejected 403 on fines list" "got HTTP $code"
      fi
      code="$(http_code GET "$KONG/api/fines" "not-a-valid-token")"
      if [ "$code" = "401" ]; then
        pass_substep "Invalid bearer token rejected 401"
      else
        fail_substep "Invalid bearer token rejected 401" "got HTTP $code"
      fi
    else
      fail_substep "Mint member1 token" "Keycloak token endpoint did not return an access token"
    fi

    if librarian_token="$(mint_token librarian1 librarian-demo-pass)"; then
      code="$(http_code GET "$KONG/api/fines" "$librarian_token")"
      if [ "$code" = "200" ]; then
        pass_substep "Librarian token accepted 200 on fines list"
      else
        fail_substep "Librarian token accepted 200 on fines list" "got HTTP $code"
      fi
    else
      fail_substep "Mint librarian1 token" "Keycloak token endpoint did not return an access token"
    fi
    hint "SPA sign-in (OIDC PKCE): http://localhost:${KONG_HOST_PORT}/; Kong JWT: catalog writes -> 401; Catalog service checks roles -> 403"
    hint "Rate limit: 60-request burst in catalog.spec.ts yields 429 then recovers; partner route needs X-API-Key"
  fi
  scenario_end 6 "$title"
}

# --- Scenario 7 -------------------------------------------------------------
run_scenario_7() {
  local title="${SCENARIO_TITLES[6]}"
  scenario_begin 7 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    local mesh_script="${TOUR_MESH_PROOF_SCRIPT:-$ROOT/scripts/mesh-proof.sh}"
    if [ -f "$mesh_script" ]; then
      run_substep "Istio ambient STRICT mTLS proof (non-mesh pod denied, mesh pod allowed, SPIFFE/mTLS metrics)" \
        bash "$mesh_script"
    else
      fail_substep "Istio ambient STRICT mTLS proof" "scripts/mesh-proof.sh not found"
    fi

    if layer_present canary; then
      local canary_script
      canary_script="$(resolve_script TOUR_CANARY_SCRIPT \
        scripts/canary-scenario.sh scripts/canary-proof.sh scripts/canary-demo.sh \
        scripts/canary-rollout.sh scripts/progressive-delivery.sh \
        scripts/argo-rollouts-demo.sh scripts/test-canary.sh \
        scenarios/canary.sh 2>/dev/null || true)"
      if [ -n "$canary_script" ]; then
        run_substep "Catalog v2 canary 10% -> 50% -> 100% traffic mix (and abort reverts to v1)" bash "$canary_script"
      else
        skip_substep "Catalog v2 canary 10% -> 50% -> 100% traffic mix" \
          "Argo Rollouts/Canary objects exist but no scenario script was found; see docs/tour-scenarios.md"
      fi
    else
      skip_substep "Catalog v2 canary 10% -> 50% -> 100% traffic mix" \
        "optional Argo Rollouts canary layer (ticket 23) is not deployed; run scripts/canary-up.sh and rerun scripts/tour.sh 7"
    fi
    hint "Mesh manual checks: istioctl ztunnel-config workloads; waypoint/ztunnel metrics; docs/architecture.md"
    hint "Canary objects when enabled: Rollout catalog + Istio VirtualService weights 10/50/100"
  fi
  scenario_end 7 "$title"
}

# --- Scenario 8 -------------------------------------------------------------
run_scenario_8() {
  local title="${SCENARIO_TITLES[7]}"
  scenario_begin 8 "$SCENARIO_COUNT" "$title"
  if tour_require_core; then
    local fault_script pod_kill_script autoscaling_script
    fault_script="$(resolve_script TOUR_FAULT_INJECTION_SCRIPT scripts/resilience-fault-injection.sh 2>/dev/null || true)"
    if [ -n "$fault_script" ]; then
      run_substep "Fault injection into Fines (HTTP 500 + 2s delay) -> timeout/retry/circuit open/fallback and stock compensation" \
        bash "$fault_script" all
    else
      skip_substep "Fault injection into Fines -> circuit breaker/fallback" \
        "resilience fault-injection script missing (ticket 25)"
    fi

    pod_kill_script="$(resolve_script TOUR_POD_KILL_SCRIPT scripts/resilience-pod-kill.sh 2>/dev/null || true)"
    if [ -n "$pod_kill_script" ]; then
      run_substep "Pod kill reroutes traffic to healthy replicas with zero failed requests" \
        bash "$pod_kill_script" catalog
    else
      skip_substep "Pod kill reroutes traffic with zero failed requests" \
        "resilience pod-kill script missing (ticket 25)"
    fi

    autoscaling_script="$(resolve_script TOUR_AUTOSCALING_SCRIPT scripts/autoscaling-demo.sh 2>/dev/null || true)"
    if [ -z "$autoscaling_script" ]; then
      skip_substep "k6 load -> HPA scales replicas up and settles back" \
        "scripts/autoscaling-demo.sh missing (ticket 26)"
    elif ! layer_present autoscaling; then
      skip_substep "k6 load -> HPA scales replicas up and settles back" \
        "metrics-server/HPAs not installed; run scripts/autoscaling-install.sh then rerun scripts/tour.sh 8"
    elif ! command -v k6 >/dev/null 2>&1 && [ "${TOUR_SKIP_K6_CHECK:-0}" != "1" ]; then
      skip_substep "k6 load -> HPA scales replicas up and settles back" \
        "k6 not found on PATH; install k6 and rerun scripts/tour.sh 8"
    else
      run_substep "k6 load -> HPA scales replicas up and settles back" bash "$autoscaling_script"
    fi
    hint "Metrics/evidence: kubectl -n dev get hpa; kubectl top pods; circuit-state metric; alerts via scripts/alerts-scenario.sh"
  fi
  scenario_end 8 "$title"
}

# --- Scenario 9 -------------------------------------------------------------
run_scenario_9() {
  local title="${SCENARIO_TITLES[8]}"
  scenario_begin 9 "$SCENARIO_COUNT" "$title"
  hint "CI supply-chain evidence: .github/workflows/ci.yml (Trivy scan, Syft SBOM, cosign sign, GHCR push); bootstrap secrets use SOPS+age (docs/architecture.md)"
  if layer_present kyverno; then
    local supply_script
    supply_script="$(resolve_script TOUR_SUPPLY_CHAIN_SCRIPT \
      scripts/supply-chain-proof.sh scripts/supply-chain-demo.sh scripts/kyverno-proof.sh \
      scripts/kyverno-demo.sh scripts/image-admission-proof.sh scripts/cosign-kyverno-proof.sh \
      scenarios/supply-chain.sh 2>/dev/null || true)"
    if [ -n "$supply_script" ]; then
      run_substep "Kyverno admits the signed image, rejects an unsigned image; SBOM and SOPS evidence" \
        bash "$supply_script"
    else
      skip_substep "Signed image admitted / unsigned rejected at admission" \
        "Kyverno is installed but no supply-chain scenario script was found; see docs/tour-scenarios.md"
    fi
  else
    skip_substep "Signed image admitted / unsigned rejected at admission (Kyverno verifyImages)" \
      "supply-chain layer (Kyverno + policy, ticket 24) is not deployed; install it and rerun scripts/tour.sh 9"
  fi
  if command -v cosign >/dev/null 2>&1 && command -v syft >/dev/null 2>&1 && command -v sops >/dev/null 2>&1; then
    pass_substep "Signing/SBOM/secrets tooling available on PATH (cosign, syft, sops)"
  elif [ "${TOUR_SKIP_TOOL_CHECK:-0}" != "1" ]; then
    skip_substep "Signing/SBOM/secrets tooling (cosign, syft, sops)" "not all tools are on PATH; CI still runs them"
  fi
  scenario_end 9 "$title"
}

# --- Scenario 10 ------------------------------------------------------------
run_scenario_10() {
  local title="${SCENARIO_TITLES[9]}"
  scenario_begin 10 "$SCENARIO_COUNT" "$title"
  if layer_present gitops; then
    local gitops_script
    gitops_script="$(resolve_script TOUR_GITOPS_SCRIPT \
      scripts/gitops-drift-proof.sh scripts/gitops-demo.sh scripts/gitops-proof.sh \
      scripts/gitops-sync.sh scripts/gitops-drift.sh scripts/argo-demo.sh \
      scripts/argo-sync.sh scripts/gitops-scenario.sh \
      scenarios/gitops.sh 2>/dev/null || true)"
    if [ -n "$gitops_script" ]; then
      run_substep "GitOps overlay change syncs via ArgoCD; manual drift shows OutOfSync; rollback restores prior state" \
        bash "$gitops_script"
    else
      skip_substep "ArgoCD sync, drift OutOfSync and rollback" \
        "ArgoCD is deployed but no gitops scenario script was found; see docs/tour-scenarios.md"
    fi
    hint "ArgoCD UI: port-forward argocd-server; apps: platform/gitops/apps/{dev,staging,prod}.yaml; task: kubectl get applications -n argocd"
  else
    skip_substep "ArgoCD sync, drift OutOfSync and rollback" \
      "gitops layer (ArgoCD, ticket 22) is not deployed; run scripts/gitops-up.sh --wait (see docs/portability.md and platform/gitops) and rerun scripts/tour.sh 10"
  fi
  scenario_end 10 "$title"
}

# --- Scenario 11 ------------------------------------------------------------
run_scenario_11() {
  local title="${SCENARIO_TITLES[10]}"
  scenario_begin 11 "$SCENARIO_COUNT" "$title"
  if layer_present idp; then
    local idp_script
    idp_script="$(resolve_script TOUR_IDP_SCRIPT \
      scripts/scaffold-reviews.sh scripts/scaffold-demo.sh scripts/reviews-scaffold.sh \
      scripts/golden-path.sh scripts/idp-demo.sh scripts/scaffolder-demo.sh \
      scripts/backstage-scaffold.sh scripts/backstage-demo.sh \
      scenarios/scaffold.sh 2>/dev/null || true)"
    if [ -n "$idp_script" ]; then
      run_substep "Backstage golden-path template scaffolds Reviews service (repo, CI, ArgoCD app, catalog entry, TechDocs)" \
        bash "$idp_script"
    else
      skip_substep "Backstage scaffolder creates the Reviews service" \
        "Backstage is running at $BACKSTAGE_URL but no scaffold demo script was found; run the template in the portal"
    fi
    hint "Portal: $BACKSTAGE_URL (catalog lists all services); template: golden-path Reviews; catalog-info + docs under platform/backstage/catalog"
  else
    skip_substep "Backstage scaffolder creates the Reviews service" \
      "IDP layer (Backstage host process, tickets 28/29) is not running; start it with scripts/backstage-up.sh --detach and rerun scripts/tour.sh 11"
  fi
  scenario_end 11 "$title"
}

# run_scenario_by_number <n>: resets the result and calls the runner.
run_scenario_by_number() {
  local number="$1" fn
  SCENARIO_RESULT=""
  fn="run_scenario_$number"
  if ! declare -F "$fn" >/dev/null 2>&1; then
    echo "tour: no runner for scenario $number" >&2
    return 1
  fi
  "$fn"
  [ -n "$SCENARIO_RESULT" ] || SCENARIO_RESULT="FAIL"
  return 0
}
