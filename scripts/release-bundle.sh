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
mkdir -p "$dest"
take() {
  if [ -f "$src/$1" ]; then
    mkdir -p "$dest/$(dirname "$1")"
    cp -f "$src/$1" "$dest/$1"
  else
    echo "WARN: $1 is not in $src"
  fi
}
# Everything the signed manifest lists, except the compute container. The installer takes its
# file list from the manifest, so a bundle that lacks a listed file cannot be installed.
[ -f "$src/SHA256SUMS" ] || { echo "ERROR: $src has no SHA256SUMS" >&2; exit 2; }
take SHA256SUMS
take SHA256SUMS.asc
while read -r _hash name; do
  [ -n "$name" ] || continue
  [ "$name" = "pyp.sif" ] && continue
  take "$name"
done < "$src/SHA256SUMS"
# The public keyring, so the signature can be checked where the bundle is unpacked:
#   gpg --no-default-keyring --keyring ./nextpyp-archive-keyring.gpg --verify SHA256SUMS.asc SHA256SUMS
# It sits beside the release directories, one level above a release.
keyring=$(dirname "$(CDPATH= cd -- "$src" && pwd)")/nextpyp-archive-keyring.gpg
if [ -f "$keyring" ]; then
  cp -f "$keyring" "$dest/nextpyp-archive-keyring.gpg"
else
  echo "WARN: no nextpyp-archive-keyring.gpg beside $src; the bundle carries no keyring"
fi
if [ -f "$dest/pyp.sif" ]; then
  echo "ERROR: pyp.sif was copied into the bundle." >&2
  exit 1
fi
out=$(CDPATH= cd -- "$src/.." && pwd)/nextpyp-$version-dist.tar.gz
tar -C "$stage" -czf "$out" "nextpyp-$version"
echo "Wrote $out"
echo "Place pyp.sif next to the unpacked directory. Do not untar a 40 GB container."
