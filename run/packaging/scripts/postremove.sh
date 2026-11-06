#!/bin/sh
# Storage, the database, and /opt/nextpyp are left in place.
if command -v systemctl >/dev/null 2>&1; then
  systemctl daemon-reload || true
fi
