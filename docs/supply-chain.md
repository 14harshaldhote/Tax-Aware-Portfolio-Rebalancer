# Supply chain: SBOMs and signed images

Every CI run (`.github/workflows/supply-chain.yml`) builds the four images (api, quant, web,
backup) and writes:

- **An SBOM per image:** SPDX 2.3 JSON by Syft, listing every OS package, jar, wheel and Go
  module. Feed it to a scanner when a new CVE comes out to see at once which images carry it.
- **`manifest.txt`:** one line per image with its image id (the sha256 of its config) and the
  sha256 of its SBOM.
- **`manifest.txt.sig`:** an **ML-DSA-65** signature over the manifest, the same post-quantum
  algorithm as the app's signed records, made with OpenSSL 3.5. One signature covers every image
  and every SBOM.

All of it is kept as the run's `supply-chain` artifact.

## Turning on the real key

Until the key is set up, CI signs with a throwaway key on each run. That proves the signing path
works but doesn't vouch for anything.

1. `ops/supply-chain/sign-manifest.sh keygen ops/supply-chain` makes `release.key` and
   `release.pub`.
2. Save the contents of `release.key` as the repository secret `RELEASE_SIGNING_KEY`, then delete
   the file.
3. Commit `ops/supply-chain/release.pub`.

From then on CI signs with that key and checks the signature against the committed public key.

## Publishing images (off until you turn it on)

Set the repository variable `PUBLISH_IMAGES` to `true` and every push to `main` also:

- pushes the same images to `ghcr.io/<owner>/<repo>/<name>:<commit>`;
- signs each one with **cosign** keyless. The signature names this workflow and commit, and there
  is no long-lived key to leak;
- attaches each SBOM to its image as a signed attestation.

This is off by default because it publishes. cosign's keyless signatures are written to Sigstore's
public transparency log, where they stay for good.

cosign's keyless signatures are ECDSA today, not post-quantum. Sigstore is adding ML-DSA support
but it isn't the default yet. The ML-DSA signed manifest is the quantum-safe check in the meantime.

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
