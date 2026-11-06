#!/bin/sh
# Fail when a PYP_* setting or a nextpyp command is missing from the docs.
# Internal names below are set by nextpyp itself or only switch a developer path.
set -e
root=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
docs=$(CDPATH= cd -- "$root/../pyp/docs" && pwd)
missing=0

skip() {
	case "$1" in
		PYP_AS_ADMIN | PYP_CONFIG_HOST | PYP_HOSTPROCESSOR_OFF | PYP_SRC | PYP_WIZARD | PYP_WIZARD_DONE) return 0 ;;
	esac
	return 1
}

say_missing() {
	echo "docs-coverage: $1 is not in $docs" >&2
	missing=1
}

vars=$(grep -h -oE '(^|[^A-Za-z0-9_])PYP_[A-Z][A-Z0-9_]*' \
	"$root/run/install" "$root/run/nextpyp" "$root/run/install-cli" \
	"$root/run/lib/nextpyp-ops.sh" | sed 's/.*\(PYP_[A-Z0-9_]*\)/\1/' | sort -u)
for name in $vars; do
	skip "$name" && continue
	grep -q -F -r --include='*.rst' "$name" "$docs" || say_missing "$name"
done

cmds=$(sed -n 's/^  \([a-z][a-z0-9-]*\))$/\1/p' "$root/run/nextpyp" | sort -u)
for name in $cmds; do
	grep -q -F -r --include='*.rst' "$name" "$docs" || say_missing "nextpyp $name"
done

if [ "$missing" = 1 ]; then
	exit 1
fi
echo "docs-coverage: every installer setting and nextpyp command is named in the docs"
