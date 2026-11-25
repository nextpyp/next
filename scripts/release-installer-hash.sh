#!/bin/sh
# Print the SHA-256 of the installer.
# Usage: release-installer-hash.sh [<release-directory> | <install file>]
#
# Give the published release directory (or its install file) to get the hash of the file
# people download: publishing stamps the version into it, so it differs from run/install.
# Publish this value on the documentation site, not on the file server
# that hosts the installer, so an admin can check the file before running it.
# With no argument the hash is that of run/install in this checkout, before stamping.
root=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd) || exit 1
target=${1:-}
if [ -z "$target" ]; then
	echo "release-installer-hash.sh: hashing run/install of this checkout, not a published file." >&2
	exec sha256sum "$root/run/install"
fi
[ -d "$target" ] && target=$target/install
if [ ! -f "$target" ]; then
	echo "release-installer-hash.sh: no installer at $target" >&2
	exit 1
fi
if grep -q '__TARGET_VERSION__' "$target"; then
	echo "release-installer-hash.sh: $target was not stamped with a version; it is not a published installer." >&2
	exit 1
fi
exec sha256sum "$target"
