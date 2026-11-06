#!/bin/sh
# Write nextpyp-<version>-dist.tar.gz beside a release directory.
# pyp.sif is not inside the tarball. Place that file next to the unpacked directory.
set -e
if [ $# -lt 1 ]; then
  echo "Usage: release-bundle.sh <release-directory> [version]" >&2
  exit 2
fi
src=$1
version=${2:-}
if [ ! -d "$src" ]; then
  echo "ERROR: Release directory not found: $src" >&2
  exit 2
fi
if [ -z "$version" ]; then
  version=$(basename "$src")
fi
stage=$(mktemp -d)
trap 'rm -rf "$stage"' EXIT
dest=$stage/nextpyp-$version
mkdir -p "$dest/lib" "$dest/workflows" "$dest/templates"
take() {
  if [ -f "$src/$1" ]; then
    mkdir -p "$dest/$(dirname "$1")"
    cp -f "$src/$1" "$dest/$1"
  else
    echo "WARN: $1 is not in $src"
  fi
}
take install
take install-cli
take SHA256SUMS
take SHA256SUMS.asc
take nextPYP.sif
take nextpyp
take host-processor
take user-processor
take uninstall
take install-rprox
take nextpyp-config
take lib/nextpyp-ops.sh
take lib/nextpyp-phase2.sh
take workflows/spr_tutorial.toml
take workflows/tomo_tutorial.toml
take workflows/class_tutorial.toml
take templates/default.peb
if [ -f "$dest/pyp.sif" ]; then
  echo "ERROR: pyp.sif was copied into the bundle." >&2
  exit 1
fi
out=$(CDPATH= cd -- "$src/.." && pwd)/nextpyp-$version-dist.tar.gz
tar -C "$stage" -czf "$out" "nextpyp-$version"
echo "Wrote $out"
echo "Place pyp.sif next to the unpacked directory. Do not untar a 40 GB container."
