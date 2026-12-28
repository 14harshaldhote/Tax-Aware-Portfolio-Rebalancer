#!/bin/sh
# Sign or check the release manifest with ML-DSA-65 (FIPS 204), the same post-quantum signature
# the app uses for records. OpenSSL 3.5 or later does it; this runs it in python:3.11-slim
# (Debian 13, OpenSSL 3.5) so the host's OpenSSL doesn't matter.
#   sign-manifest.sh sign   PRIVATE_KEY.pem DIR    -> DIR/manifest.txt.sig
#   sign-manifest.sh verify PUBLIC_KEY.pem  DIR    -> exit 0 only if the signature is good
#   sign-manifest.sh keygen OUT_DIR                -> OUT_DIR/release.key (keep secret), release.pub
set -eu
OPENSSL_IMAGE=${OPENSSL_IMAGE:-python:3.11-slim}
ossl() { docker run --rm -u "$(id -u):$(id -g)" -v "$PWD:/w" -w /w "$OPENSSL_IMAGE" openssl "$@"; }
rel() { realpath --relative-to="$PWD" "$1"; }

case "${1:-}" in
  keygen)
    dir=$(rel "${2:?OUT_DIR}")
    ossl genpkey -algorithm ML-DSA-65 -out "$dir/release.key"
    ossl pkey -in "$dir/release.key" -pubout -out "$dir/release.pub"
    chmod 600 "$dir/release.key"
    echo "Keep $dir/release.key secret (a repository secret); commit $dir/release.pub." ;;
  sign)
    key=$(rel "${2:?PRIVATE_KEY}"); dir=$(rel "${3:?DIR}")
    ossl pkeyutl -sign -rawin -inkey "$key" -in "$dir/manifest.txt" -out "$dir/manifest.txt.sig"
    echo "signed $dir/manifest.txt ($(wc -c < "$dir/manifest.txt.sig") byte ML-DSA-65 signature)" ;;
  verify)
    key=$(rel "${2:?PUBLIC_KEY}"); dir=$(rel "${3:?DIR}")
    ossl pkey -pubin -in "$key" -noout -text | grep "ML-DSA-65" >/dev/null \
      || { echo "verify: $key is not an ML-DSA-65 public key" >&2; exit 1; }
    ossl pkeyutl -verify -rawin -pubin -inkey "$key" -in "$dir/manifest.txt" -sigfile "$dir/manifest.txt.sig"
    for f in "$dir"/sbom-*.spdx.json; do
      name=$(basename "$f" .spdx.json); name=${name#sbom-}
      want=$(awk -v n="$name" '$1 == n {print $3}' "$dir/manifest.txt")
      [ "$want" = "sbom:sha256:$(sha256sum "$f" | cut -d' ' -f1)" ] \
        || { echo "verify: $f does not match the signed manifest" >&2; exit 1; }
    done
    echo "verify: manifest signature and every SBOM are good" ;;
  *) echo "usage: sign-manifest.sh keygen|sign|verify ..." >&2; exit 2 ;;
esac
