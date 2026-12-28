#!/bin/sh
# Sign or check the release manifest with a hybrid signature, as the app signs its records:
# ML-DSA-65 (FIPS 204, post-quantum) and Ed25519 (classical), both over the same manifest, and the
# manifest is good only if both are. A key file holds two PEM blocks, ML-DSA-65 first. A key file
# with only the ML-DSA-65 block (made before the hybrid change) still works, ML-DSA only.
# OpenSSL 3.5 or later does it; this runs it in python:3.11-slim (Debian 13, OpenSSL 3.5) so the
# host's OpenSSL doesn't matter.
#   sign-manifest.sh sign   PRIVATE_KEY.pem DIR    -> DIR/manifest.txt.sig (+ manifest.txt.ed25519.sig)
#   sign-manifest.sh verify PUBLIC_KEY.pem  DIR    -> exit 0 only if every signature is good
#   sign-manifest.sh keygen OUT_DIR                -> OUT_DIR/release.key (keep secret), release.pub
set -eu
OPENSSL_IMAGE=${OPENSSL_IMAGE:-python:3.11-slim}
ossl() { docker run --rm -u "$(id -u):$(id -g)" -v "$PWD:/w" -w /w "$OPENSSL_IMAGE" openssl "$@"; }
rel() { realpath --relative-to="$PWD" "$1"; }
# halves FILE: FILE.half1 (ML-DSA-65) and, for a hybrid key, FILE.half2 (Ed25519); prints the count.
halves() {
  awk '/-----BEGIN /{n++} {print > (FILENAME ".half" n)}' "$1"
  ls "$1".half* | wc -l | tr -d ' '
}

case "${1:-}" in
  keygen)
    dir=$(rel "${2:?OUT_DIR}")
    umask 077
    ossl genpkey -algorithm ML-DSA-65 -out "$dir/release.key.half1"
    ossl genpkey -algorithm ED25519 -out "$dir/release.key.half2"
    ossl pkey -in "$dir/release.key.half1" -pubout -out "$dir/release.pub.half1"
    ossl pkey -in "$dir/release.key.half2" -pubout -out "$dir/release.pub.half2"
    cat "$dir/release.key.half1" "$dir/release.key.half2" > "$dir/release.key"
    cat "$dir/release.pub.half1" "$dir/release.pub.half2" > "$dir/release.pub"
    rm -f "$dir"/release.key.half* "$dir"/release.pub.half*
    chmod 600 "$dir/release.key"; chmod 644 "$dir/release.pub"
    echo "Keep $dir/release.key secret (a repository secret); commit $dir/release.pub." ;;
  sign)
    key=$(rel "${2:?PRIVATE_KEY}"); dir=$(rel "${3:?DIR}")
    n=$(halves "$key")
    ossl pkey -in "$key.half1" -noout -text | grep "ML-DSA-65" >/dev/null \
      || { rm -f "$key".half*; echo "sign: the first key in $key is not ML-DSA-65" >&2; exit 1; }
    ossl pkeyutl -sign -rawin -inkey "$key.half1" -in "$dir/manifest.txt" -out "$dir/manifest.txt.sig"
    rm -f "$dir/manifest.txt.ed25519.sig"
    if [ "$n" = 2 ]; then
      ossl pkeyutl -sign -rawin -inkey "$key.half2" -in "$dir/manifest.txt" -out "$dir/manifest.txt.ed25519.sig"
    fi
    rm -f "$key".half*
    echo "signed $dir/manifest.txt (ML-DSA-65$([ "$n" = 2 ] && echo ' + Ed25519'))" ;;
  verify)
    key=$(rel "${2:?PUBLIC_KEY}"); dir=$(rel "${3:?DIR}")
    n=$(halves "$key")
    trap 'rm -f "$key".half*' EXIT
    ossl pkey -pubin -in "$key.half1" -noout -text | grep "ML-DSA-65" >/dev/null \
      || { echo "verify: $key is not an ML-DSA-65 public key" >&2; exit 1; }
    ossl pkeyutl -verify -rawin -pubin -inkey "$key.half1" -in "$dir/manifest.txt" -sigfile "$dir/manifest.txt.sig"
    if [ "$n" = 2 ]; then
      # A hybrid key: the Ed25519 signature must be there and good too.
      ossl pkey -pubin -in "$key.half2" -noout -text | grep "ED25519" >/dev/null \
        || { echo "verify: the second key in $key is not Ed25519" >&2; exit 1; }
      [ -f "$dir/manifest.txt.ed25519.sig" ] || { echo "verify: the Ed25519 signature is missing" >&2; exit 1; }
      ossl pkeyutl -verify -rawin -pubin -inkey "$key.half2" -in "$dir/manifest.txt" \
        -sigfile "$dir/manifest.txt.ed25519.sig"
    fi
    for f in "$dir"/sbom-*.spdx.json; do
      name=$(basename "$f" .spdx.json); name=${name#sbom-}
      want=$(awk -v n="$name" '$1 == n {print $3}' "$dir/manifest.txt")
      [ "$want" = "sbom:sha256:$(sha256sum "$f" | cut -d' ' -f1)" ] \
        || { echo "verify: $f does not match the signed manifest" >&2; exit 1; }
    done
    echo "verify: manifest signature and every SBOM are good" ;;
  *) echo "usage: sign-manifest.sh keygen|sign|verify ..." >&2; exit 2 ;;
esac
