#!/bin/sh
# Record the installed version and refuse a downgrade. No network.
prefix=${NP_PACKAGE_ROOT:-}
new=__VERSION__
toml=$prefix/opt/nextpyp/installed.toml
prevdir=$prefix/var/lib/nextpyp
old=""
if [ -f "$toml" ]; then
  old=$(sed -n 's/^version = "//p' "$toml" | sed 's/"$//')
  mkdir -p "$prevdir"
  printf '%s\n' "$old" > "$prevdir/previous-version"
fi
if [ -n "$old" ] && [ "$old" != "$new" ]; then
  newer=$(printf '%s\n%s\n' "$old" "$new" | sort -V | tail -n 1)
  if [ "$newer" = "$old" ]; then
    echo "ERROR: $new is older than installed $old."
    echo "Database migrations are forward-only. Use nextpyp rollback."
    echo "Set PYP_ALLOW_DOWNGRADE=true to force."
    if [ "${PYP_ALLOW_DOWNGRADE:-}" != "true" ]; then
      exit 1
    fi
  fi
fi
