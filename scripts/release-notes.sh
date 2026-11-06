#!/bin/sh
# Append one release note to the cumulative releases.toml.
# Usage:
#   release-notes.sh <releases.toml> --version <ver> --summary <text> \
#     [--breaking] [--before <text>] [--bundle-dir <version-dir>]
# --bundle-dir also writes that directory's own releases.toml for an offline bundle.
set -e

file=""
version=""
summary=""
before=""
breaking=false
bundle=""

usage() {
	echo "Usage: release-notes.sh <releases.toml> --version <ver> --summary <text> [--breaking] [--before <text>] [--bundle-dir <dir>]" >&2
	exit 2
}

one_line() { # text
	printf '%s' "$1" | tr -d '\000-\011\013\014\016-\037\177' | tr '\n' ' '
}

file=${1:-}
[ -n "$file" ] || usage
shift
while [ $# -gt 0 ]; do
	case "$1" in
		--version)
			shift
			version=${1:-}
			;;
		--summary)
			shift
			summary=${1:-}
			;;
		--before)
			shift
			before=${1:-}
			;;
		--breaking)
			breaking=true
			;;
		--bundle-dir)
			shift
			bundle=${1:-}
			;;
		*)
			echo "Unknown option: $1" >&2
			usage
			;;
	esac
	shift
done

[ -n "$version" ] && [ -n "$summary" ] || usage
printf '%s' "$version" | grep -Eq '^[0-9A-Za-z][0-9A-Za-z._+-]*$' || {
	echo "Version is not usable: $version" >&2
	exit 2
}
summary=$(one_line "$summary")
before=$(one_line "$before")
case "$summary$before" in
	*'"'*)
		echo "Notes cannot contain a double quote." >&2
		exit 2
		;;
esac

if [ -f "$file" ] && grep -Eq "^[[:space:]]*version[[:space:]]*=[[:space:]]*\"$version\"" "$file"; then
	echo "Version $version is already in $file" >&2
	exit 2
fi

block=$(
	printf '%s\n' '[[release]]'
	printf 'version = "%s"\n' "$version"
	printf 'summary = "%s"\n' "$summary"
	printf 'breaking = %s\n' "$breaking"
	if [ -n "$before" ]; then
		printf 'before_upgrade = "%s"\n' "$before"
	fi
)

if [ ! -f "$file" ]; then
	printf '%s\n' '# Cumulative nextPYP release notes. One [[release]] block per version.' > "$file"
fi
printf '\n%s\n' "$block" >> "$file"

if [ -n "$bundle" ]; then
	mkdir -p "$bundle"
	printf '%s\n' '# Release notes for this version.' > "$bundle/releases.toml"
	printf '\n%s\n' "$block" >> "$bundle/releases.toml"
fi

echo "Appended $version to $file"
