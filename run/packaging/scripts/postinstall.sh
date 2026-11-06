#!/bin/sh
# No network. No service start. nextpyp configure does both.
if command -v systemd-sysusers >/dev/null 2>&1; then
  systemd-sysusers /usr/lib/sysusers.d/nextpyp.conf || true
fi
if command -v systemd-tmpfiles >/dev/null 2>&1; then
  systemd-tmpfiles --create /usr/lib/tmpfiles.d/nextpyp.conf || true
fi
if command -v systemctl >/dev/null 2>&1; then
  systemctl daemon-reload || true
fi
if command -v getenforce >/dev/null 2>&1 && [ "$(getenforce 2>/dev/null)" = "Enforcing" ]; then
  if command -v restorecon >/dev/null 2>&1; then
    restorecon -v /usr/bin/nextpyp /usr/bin/nextpyp-host-processor || true
  fi
fi
echo "Run sudo nextpyp configure to choose storage and start the download."
echo "Watch it with: nextpyp fetch-status --watch"
echo "After the website starts, the Setup tab is at http://127.0.0.1:8080/#/setup"
