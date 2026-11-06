#!/bin/bash
# Publish step after packageDistro. Signing and the public repository need the
# release key, which stays off this tree. This script prints the commands and,
# when the repotools image exists, runs createrepo_c on a local directory.
set -euo pipefail
root=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
echo "Sign the RPM with: rpmsign --addsign build/dist/nextpyp-*.rpm"
echo "The DEB stays unsigned. apt trusts the signed Release file."
echo "Copy packages to https://nextpyp.app/files/pyp/rpm/el9/x86_64/ and /files/pyp/deb/"
echo "Repo files: run/packaging/nextpyp.repo and run/packaging/nextpyp.sources"
echo "Build the repo tools image with: apptainer build run/packaging/repotools.sif run/packaging/repotools.def"
if [ -f "$root/run/packaging/repotools.sif" ] && [ -d "$root/build/dist/rpm" ]; then
  apptainer exec "$root/run/packaging/repotools.sif" createrepo_c --update "$root/build/dist/rpm"
  echo "Updated $root/build/dist/rpm"
else
  echo "createrepo_c and reprepro run inside run/packaging/repotools.sif."
  echo "gpg --detach-sign --armor repodata/repomd.xml"
  echo "reprepro includedeb stable build/dist/nextpyp_*.deb"
fi
