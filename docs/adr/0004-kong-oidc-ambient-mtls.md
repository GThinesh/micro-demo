# ADR-0004: Kong at the edge, Istio ambient STRICT mTLS and per-service JWT validation

- Status: Accepted
- Date: 2026-12-30

## Context

Security requirements cover edge authentication and authorization, protection
of east-west traffic, and independently deployable services that cannot trust
the network implicitly. Sidecar-based service meshes would add a sidecar to
seven JVM workloads and strain the memory cap.

## Decision

Kong Gateway OSS runs DB-less in declarative mode at the edge: routing, JWT
validation on catalog writes, rate limiting, and API-key auth for the partner
route. Keycloak is the OIDC identity provider; the SPA uses Authorization Code
+ PKCE, and every service independently validates bearer tokens against the
Keycloak JWKS and enforces role/ownership rules.

Istio runs in ambient mode: ztunnel per node plus a `dev` waypoint for L7
policies, with the `dev` namespace enrolled in STRICT mTLS (`PeerAuthentication`)
and a non-mesh `default` namespace kept outside the mesh as the denial proof.

## Consequences

- Defense in depth: bad/missing tokens get `401` at Kong where configured and
  independently at services; wrong roles get `403`; rate limits yield `429`.
- Non-mesh pods calling `dev` services are denied; mesh traffic exposes
  `mutual_tls` SPIFFE identities in waypoint/ztunnel metrics.
- Ambient mesh avoids per-pod sidecars; the `redpanda` and `mailpit`
  namespaces stay outside the mesh for binary/plain SMTP traffic.
