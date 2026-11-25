#!/bin/sh
# Fail when a PYP_* setting or a nextpyp command is missing from the docs, or a documentation
# link the installer prints has no page.
#
# The names come from the program's own source: every PYP_* it reads (src/cli, and the
# bootstrap run/install), and the list of commands "nextpyp help" is built from.
# Internal names below are set by nextpyp itself or only switch a developer path.
set -e
root=$(CDPATH= cd -- "$(dirname "$0")/.." && pwd)
docs=$(CDPATH= cd -- "$root/../pyp/docs" && pwd)
missing=0

skip() {
	case "$1" in
		PYP_CONFIG_HOST | PYP_HOSTPROCESSOR_OFF | PYP_SRC | PYP_WIZARD | PYP_WIZARD_DONE | PYP_NONINTERACTIVE) return 0 ;;
	esac
	return 1
}

say_missing() {
	echo "docs-coverage: $1 is not in $docs" >&2
	missing=1
}

vars=$(grep -h -oE '(^|[^A-Za-z0-9_])PYP_[A-Z][A-Z0-9_]*' \
	"$root"/src/cli/src/*.rs "$root/run/install" | sed 's/.*\(PYP_[A-Z0-9_]*\)/\1/' | sort -u)
for name in $vars; do
	skip "$name" && continue
	grep -q -F -r --include='*.rst' "$name" "$docs" || say_missing "$name"
done

# The commands: the array "nextpyp help" and "did you mean" are built from.
cmds=$(sed -n '/^const COMMANDS: &\[&str\] = &\[/,/^\];/s/^\t"\([a-z][a-z0-9-]*\)",$/\1/p' "$root/src/cli/src/main.rs" | sort -u)
[ -n "$cmds" ] || { echo "docs-coverage: could not read the command list from src/cli/src/main.rs" >&2; exit 1; }
for name in $cmds; do
	[ "$name" = help ] && continue
	grep -q -F -r --include='*.rst' "nextpyp $name" "$docs" || say_missing "nextpyp $name"
done

# Every documentation page the program points people to exists (as a page, or as a redirect
# the docs configuration declares).
links=$(grep -h -oE 'https://nextpyp\.app/docs/[A-Za-z0-9_/.-]+\.html' \
	"$root"/src/cli/src/*.rs "$root/run/install" "$root/run/uninstall" "$root/run/nextpyp" | sort -u)
for link in $links; do
	page=${link#https://nextpyp.app/docs/}
	page=${page%.html}
	if [ ! -f "$docs/$page.rst" ] && ! grep -q -F "\"$page\"" "$docs/conf.py" 2>/dev/null \
		&& ! grep -q -F "'$page'" "$docs/conf.py" 2>/dev/null \
		&& ! grep -q -F "$page.rst" "$docs/conf.py" 2>/dev/null; then
		say_missing "the page $page (printed as $link)"
	fi
done

if [ "$missing" = 1 ]; then
	exit 1
fi
echo "docs-coverage: every installer setting, nextpyp command and printed link is in the docs"
