#!/bin/sh
# Storage, the database, and /opt/nextpyp are left in place.
# The drop-ins nextpyp configure wrote go only when the package is removed, not upgraded.
# rpm passes 0 on removal and 1 on upgrade. deb passes remove, purge, or upgrade.
case "${1:-}" in
  0 | remove | purge)
    rm -rf /etc/systemd/system/nextPYP.service.d /etc/systemd/system/nextPYP-fetch.service.d
    ;;
esac
if command -v systemctl >/dev/null 2>&1; then
  systemctl daemon-reload || true
fi
