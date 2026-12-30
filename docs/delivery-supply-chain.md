# Supply chain: Trivy, Syft SBOM, cosign signing, Kyverno admission

Ticket 24 covers image vulnerability scanning, SBOM generation and publishing,
key-based cosign signing, and Kyverno `verifyImages` admission that allows
signed images and rejects unsigned ones.

## Artifacts

```
platform/delivery/supply-chain/
  kyverno-policy.yaml                 # ClusterPolicy verify-micro-demo-images (verifyImages, Enforce)
  cosign-offline-signing-config.json  # offline signing config (no Rekor/TSA)
  namespace.yaml                      # supply-chain demo namespace
  keys/.gitignore                     # ignores local cosign.key/cosign.pub
  ci-supply-chain.yml                 # job snippet to merge into .github/workflows/ci.yml
scripts/
  supply-chain-scan.sh   # Trivy scan + Syft CycloneDX/SPDX SBOM + optional SBOM attach
  supply-chain-gate.sh   # scan -> SBOM -> sign -> verify for one/many images
  cosign-keygen.sh       # local key pair in git-ignored keys dir
  cosign-sign.sh         # key-based signing (local path or env://COSIGN_PRIVATE_KEY)
  cosign-verify.sh       # offline verification with public key
  kyverno-install.sh     # Kyverno v1.20.0 + cosign-pub Secret + ClusterPolicy
  kyverno-verify.sh      # proves signed admitted / unsigned rejected
  supply-chain-demo.sh   # end-to-end local demo
```

## CI (GitHub Actions)

Merge the `supply-chain` job from
`platform/delivery/supply-chain/ci-supply-chain.yml` into
`.github/workflows/ci.yml`. It runs after the existing `services` and
`frontend` jobs on pushes to `main`, in a matrix over the 8 images, and:

1. installs cosign, Trivy and Syft;
2. runs `scripts/supply-chain-gate.sh ghcr.io/<owner>/micro-demo/<service>:<sha>`:
   - `syft` generates `sbom-<image>.cdx.json` (CycloneDX) and
     `sbom-<image>.spdx.json` (SPDX JSON);
   - `trivy image --severity CRITICAL,HIGH --ignore-unfixed --exit-code 1`
     writes `trivy-<image>.json` and fails the job on any fixable CRITICAL or
     HIGH vulnerability;
   - `cosign attach sbom --sbom ... --type cyclonedx --registry-referrers-mode=legacy`
     publishes the SBOM alongside the image in GHCR (retrieve any time with
     `cosign download sbom <image>`);
   - `cosign sign --key env://COSIGN_PRIVATE_KEY --signing-config
     platform/delivery/supply-chain/cosign-offline-signing-config.json
     --registry-referrers-mode=legacy <image>` signs the image;
   - `cosign verify --key ... --rekor-threshold=0 <image>` checks the signature;
3. uploads `supply-chain-artifacts/` as an artifact named
   `supply-chain-<service>` (scan result + CycloneDX/SPDX SBOM per image).

Repository secrets required:

| Secret | Contents |
|---|---|
| `COSIGN_PRIVATE_KEY` | contents of `platform/delivery/supply-chain/keys/cosign.key` |
| `COSIGN_PASSWORD` | password protecting the private key |
| `COSIGN_PUBLIC_KEY` | optional: contents of `cosign.pub`, for bootstrapping Kyverno in another cluster |

Create the key pair locally (see below) then:

```bash
gh secret set COSIGN_PRIVATE_KEY < platform/delivery/supply-chain/keys/cosign.key
gh secret set COSIGN_PASSWORD      # paste the password
gh secret set COSIGN_PUBLIC_KEY < platform/delivery/supply-chain/keys/cosign.pub
```

**Documented failure threshold:** the gate fails on any fixable vulnerability of
severity CRITICAL or HIGH (`TRIVY_SEVERITY=CRITICAL,HIGH`,
`TRIVY_IGNORE_UNFIXED=1`, `TRIVY_EXIT_CODE=1` in the CI job env). To change it,
set `TRIVY_SEVERITY` / `TRIVY_IGNORE_UNFIXED` / `TRIVY_EXIT_CODE` in the job or
pass `--no-fail` for an advisory scan.

## Local offline signing path

1. Export a password for the encrypted private key and generate the key pair
   into `platform/delivery/supply-chain/keys/` (ignored by the nested
   `.gitignore`; never commit it):

   ```bash
   export COSIGN_PASSWORD='choose-a-strong-password'
   bash scripts/cosign-keygen.sh
   # -> platform/delivery/supply-chain/keys/cosign.key (mode 600) + cosign.pub
   ```

2. Sign and verify a local image offline (no Rekor/TSA network calls; the
   offline signing config has empty `rekorTlogConfig`/`tsaConfig`):

   ```bash
   bash scripts/cosign-sign.sh localhost:5001/micro-demo/catalog:v1
   bash scripts/cosign-verify.sh localhost:5001/micro-demo/catalog:v1
   ```

   The scripts add `--allow-http-registry --allow-insecure-registry` for
   `localhost` images and use `--registry-referrers-mode=legacy` so the
   signature is stored as the classic `.sig` OCI tag that Kyverno verifies.
   `cosign-sign.sh` accepts `--key env://COSIGN_PRIVATE_KEY` (CI path) and
   `cosign-verify.sh` accepts `COSIGN_PUB_KEY` / `--key`.

3. Scan + SBOM + sign in one step:

   ```bash
   COSIGN_PASSWORD='choose-a-strong-password' \
     bash scripts/supply-chain-gate.sh localhost:5001/micro-demo/catalog:v1
   # SBOM is attached to the image:
   cosign download sbom --allow-http-registry --allow-insecure-registry \
     localhost:5001/micro-demo/catalog:v1 > sbom.cdx.json
   ```

   Outputs land in `supply-chain-artifacts/` (`trivy-<slot>.json`,
   `sbom-<slot>.cdx.json`, `sbom-<slot>.spdx.json`).

## Kyverno admission policy

`platform/delivery/supply-chain/kyverno-policy.yaml` is a `ClusterPolicy`
named `verify-micro-demo-images`:

- matches Pods;
- `verifyImages` applies to `localhost:5001/micro-demo/*` and
  `ghcr.io/*/micro-demo/*`;
- `validationFailureAction: Enforce` and `failureAction: Enforce`,
  `failurePolicy: Fail`, `required: true`, `mutateDigest: true`,
  `verifyDigest: true`;
- key attestor reads `publicKeys: k8s://kyverno/cosign-pub` (Secret `kyverno/cosign-pub`,
  key `cosign.pub`), with `rekor.ignoreTlog: true` because signatures are made
  offline with a key pair;
- `imageRegistryCredentials.allowInsecureRegistry: true` for the plain-HTTP
  kind registry at `localhost:5001`.

Install Kyverno v1.20.0 and the policy:

```bash
bash scripts/kyverno-install.sh
# uses COSIGN_PUB_KEY or --pub-key FILE (default platform/delivery/supply-chain/keys/cosign.pub)
```

The script applies the pinned Kyverno release manifest, waits for the
admission controller, syncs the public key into Secret `kyverno/cosign-pub` (so
the key material is not committed in the policy), applies the `supply-chain`
namespace and the ClusterPolicy, and waits for the policy `Ready` condition.

## Demo: signed admitted, unsigned rejected

```bash
export COSIGN_PASSWORD='choose-a-strong-password'
bash scripts/supply-chain-demo.sh --with-scan
```

The demo generates the local key if missing, builds `signed-demo` and
`unsigned-demo` images from `nginx:1.30.9-alpine` and pushes them to
`localhost:5001/micro-demo/`, signs and verifies `signed-demo`, optionally scans
it and attaches its SBOM, installs Kyverno/policy, then runs
`scripts/kyverno-verify.sh`:

- `kubectl -n supply-chain run signed-check --image=localhost:5001/micro-demo/signed-demo:latest`
  is admitted by Kyverno (digest-mutated) and becomes Ready -> PASS;
- `kubectl -n supply-chain run unsigned-check --image=localhost:5001/micro-demo/unsigned-demo:latest`
  fails with a Kyverno signature verification denial and no Pod is created ->
  PASS.

To use a real service image instead of the demo image, sign it first
(`bash scripts/cosign-sign.sh localhost:5001/micro-demo/catalog:<tag>`), then
pass it as `--signed-image` to `kyverno-verify.sh`; the unsigned image must
match the policy's image references to be denied (for example push an unsigned
copy as `localhost:5001/micro-demo/unsigned-demo:latest`).

## Suggested Makefile targets (shared file, not edited by this ticket)

```make
test-supply-chain:
	@bash tests/supply_chain_test.sh
supply-chain-demo:
	@bash scripts/supply-chain-demo.sh
supply-chain-gate:
	@bash scripts/supply-chain-gate.sh "$(IMAGE)"
```

## CI note

`.github/workflows/ci.yml` was not edited by this ticket to avoid conflicts with
the shared-file owner; merge `platform/delivery/supply-chain/ci-supply-chain.yml`
as shown above and add `bash tests/supply_chain_test.sh` as a lightweight test
step.

## Verification

`tests/supply_chain_test.sh` runs without a cluster using stubbed
`trivy`/`syft`/`cosign`/`podman`/`kubectl`: it exercises `cosign-keygen.sh`
(idempotence/force with a stubbed cosign), `cosign-sign.sh` (key, offline config,
local insecure flags, CI `env://` key), `cosign-verify.sh`,
`supply-chain-scan.sh` (SBOM formats, Trivy threshold flags, publish attach),
`supply-chain-gate.sh` ordering, `kyverno-install.sh` (install skip, secret,
policy, wait), `kyverno-verify.sh` (admitted and rejected paths) and
`supply-chain-demo.sh`, and asserts the policy YAML fields. Live registry
signing and Kyverno admission require a running cluster and are not executed by
this static/stubbed suite.
