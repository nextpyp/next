#!/bin/sh
# Print the SHA-256 of run/install.
# Publish this value on the documentation site, not on the file server
# that hosts the installer, so an admin can check the file before running it.
root=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd) || exit 1
exec sha256sum "$root/run/install"
