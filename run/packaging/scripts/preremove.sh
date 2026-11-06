#!/bin/sh
# deb passes "upgrade" while replacing the package. Leave the website running then.
if [ "${1:-}" = "upgrade" ]; then
  exit 0
fi
if command -v systemctl >/dev/null 2>&1; then
  systemctl stop nextPYP nextPYP-fetch nextPYP-rprox 2>/dev/null || true
  systemctl disable nextPYP nextPYP-fetch nextPYP-rprox 2>/dev/null || true
fi
