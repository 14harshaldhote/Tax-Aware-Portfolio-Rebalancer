# Supply chain: SBOMs and signed images

Every CI run (`.github/workflows/supply-chain.yml`) builds the four images (api, quant, web,
backup) and writes:

- **An SBOM per image:** SPDX 2.3 JSON by Syft, listing every OS package, jar, wheel and Go
  module. Feed it to a scanner when a new CVE comes out to see at once which images carry it.
- **`manifest.txt`:** one line per image with its image id (the sha256 of its config) and the
  sha256 of its SBOM.
- **`manifest.txt.sig` and `manifest.txt.ed25519.sig`:** a hybrid signature over the manifest, as
  the app signs its records: **ML-DSA-65** (post-quantum) and **Ed25519** (classical), made with
  OpenSSL 3.5. The manifest is good only if both are, so one signature pair covers every image and
  every SBOM, and a forger would have to break both. A key made before the hybrid change (one PEM
  block) still works, ML-DSA only.

All of it is kept as the run's `supply-chain` artifact.

## Turning on the real key

Until the key is set up, CI signs with a throwaway key on each run. That proves the signing path
works but doesn't vouch for anything.

1. `ops/supply-chain/sign-manifest.sh keygen ops/supply-chain` makes `release.key` and
   `release.pub` (each two PEM blocks: ML-DSA-65, then Ed25519).
2. Save the contents of `release.key` as the repository secret `RELEASE_SIGNING_KEY`, then delete
   the file.
3. Commit `ops/supply-chain/release.pub`.

From then on CI signs with that key and checks the signature against the committed public key.

## Publishing images (off until you turn it on)

Set the repository variable `PUBLISH_IMAGES` to `true` and every push to `main` (or a manual run of
the workflow on `main`) also:

- pushes the same images to `ghcr.io/<owner>/<repo>/<name>:<commit>` and `:latest`, where they show
  under the repository's Packages;
- signs each one with **cosign** keyless. The signature names this workflow and commit, and there
  is no long-lived key to leak;
- attaches each SBOM to its image as a signed attestation.

This is off by default because it publishes. cosign's keyless signatures are written to Sigstore's
public transparency log, where they stay for good.

cosign's keyless signatures are ECDSA today: classical, so a large quantum computer could forge
them. Sigstore is adding ML-DSA support but it isn't the default yet. The hybrid signed manifest
names each image by its id, so checking an image against it (below) is the quantum-safe check in the
meantime; treat the cosign signature as a convenience for tools that expect one.

## Checking a release

```sh
# The manifest and SBOMs from a run's supply-chain artifact, against the committed key:
ops/supply-chain/sign-manifest.sh verify ops/supply-chain/release.pub supply-chain/
# Then compare a pulled image's id with its line in manifest.txt:
docker image inspect --format '{{.Id}}' ghcr.io/<owner>/<repo>/api:<commit>
# And the cosign signature (once publishing is on):
cosign verify ghcr.io/<owner>/<repo>/api:<commit> \
  --certificate-oidc-issuer https://token.actions.githubusercontent.com \
  --certificate-identity-regexp 'https://github.com/<owner>/<repo>/.github/workflows/supply-chain.yml@.*'
```
