#!/bin/sh
# Write SHA256SUMS for every file in a release directory.
# Usage: release-checksums.sh <release-directory>
set -e
dir=${1:-}
if [ -z "$dir" ] || [ ! -d "$dir" ]; then
	echo "Usage: release-checksums.sh <release-directory>" >&2
	exit 2
fi
dir=$(cd "$dir" && pwd)
tmp=$dir/SHA256SUMS.new

human_bytes() { # integer byte count
	n=$1
	if [ "$n" -ge 1099511627776 ]; then
		printf '%s TiB' $(( (n + 549755813888) / 1099511627776 ))
	elif [ "$n" -ge 1073741824 ]; then
		printf '%s GiB' $(( (n + 536870912) / 1073741824 ))
	elif [ "$n" -ge 1048576 ]; then
		printf '%s MiB' $(( (n + 524288) / 1048576 ))
	elif [ "$n" -ge 1024 ]; then
		printf '%s KiB' $(( (n + 512) / 1024 ))
	else
		printf '%s B' "$n"
	fi
}

# sha256sum prints the hash only after it has read the whole file. A container
# is large enough that the signing step looks stopped. Progress goes to stderr
# so it is not written into SHA256SUMS.
hash_file() { # path relative to the current directory
	name=$1
	bytes=$(stat -c '%s' "$name")
	printf 'hashing %s (%s)\n' "$name" "$(human_bytes "$bytes")" >&2
	if [ "$bytes" -lt 104857600 ]; then
		sha256sum "$name"
		return 0
	fi
	out=$(mktemp)
	sha256sum "$name" > "$out" &
	pid=$!
	waited=0
	while kill -0 "$pid" 2>/dev/null; do
		if [ $((waited % 15)) -eq 0 ]; then
			readb=0
			if [ -r "/proc/$pid/io" ]; then
				readb=$(awk '/^read_bytes:/ { print $2 }' "/proc/$pid/io" 2>/dev/null || echo 0)
				[ -n "$readb" ] || readb=0
			fi
			if [ "$readb" -gt "$bytes" ]; then
				readb=$bytes
			fi
			printf 'hashing %s: %s of %s\n' "$name" "$(human_bytes "$readb")" "$(human_bytes "$bytes")" >&2
		fi
		sleep 1
		waited=$((waited + 1))
	done
	wait "$pid"
	cat "$out"
	rm -f "$out"
	printf 'hashed %s\n' "$name" >&2
}

(
	cd "$dir"
	# The sums file doubles as the installer's download list, so the published
	# docs tree and any partial downloads must not appear in it.
	find . \( -name docs -o -name '.staging' \) -prune -o -type f \
		! -name SHA256SUMS ! -name SHA256SUMS.asc ! -name SHA256SUMS.new ! -name '*.partial' -print \
		| sed 's|^\./||' \
		| LC_ALL=C sort \
		| while IFS= read -r file; do
			hash_file "$file"
		done
) > "$tmp"
mv -f "$tmp" "$dir/SHA256SUMS"
echo "Wrote $dir/SHA256SUMS"
