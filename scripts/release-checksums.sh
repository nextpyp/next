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

# Twenty marks. The count is files finished, so a long container stays on one mark
# while its own byte count advances.
progress_bar() { # finished, total
	done=$1
	total=$2
	width=20
	filled=0
	if [ "$total" -gt 0 ]; then
		filled=$(( done * width / total ))
	fi
	if [ "$filled" -gt "$width" ]; then
		filled=$width
	fi
	empty=$(( width - filled ))
	bar=$(printf '%*s' "$filled" '' | tr ' ' '#')
	pad=$(printf '%*s' "$empty" '' | tr ' ' '-')
	printf '[%s%s] %s/%s' "$bar" "$pad" "$done" "$total"
}

# Rewrite one line. A container takes long enough that a new row every few
# seconds would fill the log. stderr, so the text is not written into SHA256SUMS.
progress_line() { # text
	awk -v msg="$1" 'BEGIN { printf "\r%-78s", msg; fflush() }' >&2
}

progress_done() { # text
	awk -v msg="$1" 'BEGIN { printf "\r%-78s\n", msg; fflush() }' >&2
}

# sha256sum prints the hash only after it has read the whole file. A container
# is large enough that the signing step looks stopped. Progress goes to stderr
# so it is not written into SHA256SUMS.
hash_file() { # path relative to the current directory, index, total
	name=$1
	index=$2
	total=$3
	bytes=$(stat -c '%s' "$name")
	if [ "$bytes" -lt 104857600 ]; then
		sha256sum "$name"
		printf '%s  %s (%s)\n' "$(progress_bar "$index" "$total")" "$name" "$(human_bytes "$bytes")" >&2
		return 0
	fi
	out=$(mktemp)
	sha256sum "$name" > "$out" &
	pid=$!
	while kill -0 "$pid" 2>/dev/null; do
		sleep 5
		kill -0 "$pid" 2>/dev/null || break
		readb=0
		if [ -r "/proc/$pid/io" ]; then
			# rchar counts read() calls. read_bytes stays 0 when the file is in cache.
			readb=$(awk '/^rchar:/ { print $2 }' "/proc/$pid/io" 2>/dev/null || echo 0)
			[ -n "$readb" ] || readb=0
		fi
		if [ "$readb" -gt "$bytes" ]; then
			readb=$bytes
		fi
		progress_line "$(progress_bar "$((index - 1))" "$total")  hashing $name: $(human_bytes "$readb") of $(human_bytes "$bytes")"
	done
	wait "$pid"
	cat "$out"
	rm -f "$out"
	progress_done "$(progress_bar "$index" "$total")  hashed $name"
}

list=$(mktemp)
(
	cd "$dir"
	# The sums file doubles as the installer's download list, so the published
	# docs tree and any partial downloads must not appear in it.
	find . \( -name docs -o -name '.staging' \) -prune -o -type f \
		! -name SHA256SUMS ! -name SHA256SUMS.asc ! -name SHA256SUMS.new ! -name '*.partial' -print \
		| sed 's|^\./||' \
		| LC_ALL=C sort
) > "$list"
total=$(wc -l < "$list" | tr -d ' ')
printf 'Hashing %s files\n' "$total" >&2
(
	cd "$dir"
	n=0
	while IFS= read -r file; do
		[ -n "$file" ] || continue
		n=$((n + 1))
		hash_file "$file" "$n" "$total"
	done < "$list"
) > "$tmp"
rm -f "$list"
mv -f "$tmp" "$dir/SHA256SUMS"
echo "Wrote $dir/SHA256SUMS"
