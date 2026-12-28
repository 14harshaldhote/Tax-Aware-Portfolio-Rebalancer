#!/bin/sh
# SBOMs and a release manifest for the built images.
#   ops/supply-chain/sbom.sh OUT_DIR IMAGE...
# Writes OUT_DIR/sbom-<n>.spdx.json (SPDX 2.3, by Syft) for each image and OUT_DIR/manifest.txt:
# one line per image with its name, image id (sha256 of its config) and the SBOM's sha256.
# The manifest is what sign-manifest.sh signs with ML-DSA.
set -eu
SYFT_IMAGE=${SYFT_IMAGE:-docker.io/anchore/syft:v1.27.1}
out=${1:?usage: sbom.sh OUT_DIR IMAGE...}
shift
mkdir -p "$out"
: > "$out/manifest.tmp"
for image in "$@"; do
  name=$(echo "$image" | sed 's|.*/||; s|:.*||')
  docker run --rm -v /var/run/docker.sock:/var/run/docker.sock "$SYFT_IMAGE" \
    "docker:$image" -q -o spdx-json > "$out/sbom-$name.spdx.json"
  id=$(docker image inspect --format '{{.Id}}' "$image")
  sum=$(sha256sum "$out/sbom-$name.spdx.json" | cut -d' ' -f1)
  packages=$(grep -o '"SPDXID": *"SPDXRef-Package-' "$out/sbom-$name.spdx.json" | wc -l | tr -d ' ')
  echo "$name $id sbom:sha256:$sum" >> "$out/manifest.tmp"
  echo "sbom: $name: $packages packages"
done
sort "$out/manifest.tmp" > "$out/manifest.txt"
rm "$out/manifest.tmp"
