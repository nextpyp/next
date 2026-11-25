#!/bin/sh
# Write SHA256SUMS for a release directory, or check one.
# Usage: release-checksums.sh [--expect <list>] <release-directory>
#        release-checksums.sh --check [--expect <list>] <release-directory>
#
# --expect <list> names the files of the release, one path per line, relative to the
# directory. With it the manifest is exactly that list: a listed file that is missing or
# unreadable fails, and so does any file in the directory that the list does not name.
# Without it every file found in the directory is hashed, as before; use that only for a
# directory that was not built by release-version.sh.
set -e
mode=write
expect=""
while [ $# -gt 0 ]; do
	case $1 in
		--check) mode=check ;;
		--expect)
			[ $# -ge 2 ] || { echo "release-checksums.sh: --expect needs a file" >&2; exit 2; }
			expect=$2
			shift
			;;
		--expect=*) expect=${1#--expect=} ;;
		*) break ;;
	esac
	shift
done
dir=${1:-}
if [ -z "$dir" ] || [ ! -d "$dir" ]; then
	echo "Usage: release-checksums.sh [--expect <list>] <release-directory>" >&2
	echo "       release-checksums.sh --check [--expect <list>] <release-directory>" >&2
	exit 2
fi
if [ -n "$expect" ]; then
	[ -f "$expect" ] || { echo "release-checksums.sh: no file list at $expect" >&2; exit 2; }
	expect=$(cd "$(dirname "$expect")" && pwd)/$(basename "$expect")
fi
dir=$(cd "$dir" && pwd)
tmp=$dir/SHA256SUMS.new

# Every file in the directory that a release could serve, one path per line. The manifest
# and its signature are not release files; docs is a link to a tree published separately.
present_files() {
	find . \( -name docs -o -name '.staging' \) -prune -o \( -type f -o -type l \) \
		! -name SHA256SUMS ! -name SHA256SUMS.asc ! -name SHA256SUMS.new ! -name '*.partial' -print \
		| sed 's|^\./||' \
		| LC_ALL=C sort
}

# The file list is the release. Check its names, that each file is there and readable, and
# that the directory holds nothing else. Prints the list, sorted.
expected_files() {
	bad=0
	sorted=$(mktemp)
	LC_ALL=C sort -u "$expect" | sed '/^$/d' > "$sorted"
	while IFS= read -r name; do
		case $name in
			/* | -* | *..* | *[!A-Za-z0-9._/-]*)
				echo "release-checksums.sh: not a release file name: $name" >&2
				bad=1
				continue
				;;
		esac
		if [ -L "$name" ] || [ ! -f "$name" ]; then
			echo "release-checksums.sh: listed file is missing or not a regular file: $name" >&2
			bad=1
		elif [ ! -r "$name" ]; then
			echo "release-checksums.sh: listed file cannot be read: $name" >&2
			bad=1
		fi
	done < "$sorted"
	found=$(mktemp)
	present_files > "$found"
	stray=$(LC_ALL=C comm -13 "$sorted" "$found")
	if [ -n "$stray" ]; then
		printf '%s\n' "$stray" | sed 's|^|release-checksums.sh: in the directory but not in the file list: |' >&2
		bad=1
	fi
	rm -f "$found"
	if [ "$bad" = 1 ]; then
		rm -f "$sorted"
		exit 1
	fi
	cat "$sorted"
	rm -f "$sorted"
}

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

# Marks only. The numbers beside them are bytes, not a file count.
byte_bar() { # bytes read, file size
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
	printf '[%s%s]' "$bar" "$pad"
}

# sha256sum prints nothing until the file has been read. A container is large
# enough that a check looks stopped after the previous file's OK line.
hash_large() { # path, size in bytes -> hash on stdout; progress on stderr
	name=$1
	bytes=$2
	out=$(mktemp)
	sha256sum "$name" > "$out" &
	pid=$!
	report_hash() {
		readb=$1
		if [ "$readb" -gt "$bytes" ]; then
			readb=$bytes
		fi
		progress_line "$(byte_bar "$readb" "$bytes") hashing $name: $(human_bytes "$readb") of $(human_bytes "$bytes")"
	}
	report_hash 0
	while kill -0 "$pid" 2>/dev/null; do
		sleep "${HASH_PROGRESS_SLEEP:-1}"
		kill -0 "$pid" 2>/dev/null || break
		readb=0
		if [ -r "/proc/$pid/io" ]; then
			# rchar counts read() calls. read_bytes stays 0 when the file is in cache.
			readb=$(awk '/^rchar:/ { print $2 }' "/proc/$pid/io" 2>/dev/null || echo 0)
			[ -n "$readb" ] || readb=0
		fi
		report_hash "$readb"
	done
	wait "$pid"
	awk '{ print $1; exit }' "$out"
	rm -f "$out"
	progress_done "$(byte_bar "$bytes" "$bytes") hashed $name"
}

# Check SHA256SUMS. Small files print "name: OK" as soon as they finish.
# A large file keeps a progress line on the screen until its OK line.
verify_sums() {
	sums=SHA256SUMS
	[ -f "$sums" ] || {
		echo "missing $sums" >&2
		exit 1
	}
	min=${HASH_PROGRESS_MIN:-104857600}
	while IFS= read -r line || [ -n "$line" ]; do
		case $line in
			"" | \#*) continue ;;
		esac
		expected=${line%%[[:space:]]*}
		name=${line#"$expected"}
		name=${name#"${name%%[![:space:]]*}"}
		[ -n "$expected" ] || continue
		[ -n "$name" ] || continue
		if [ ! -f "$name" ]; then
			echo "missing $name" >&2
			exit 1
		fi
		bytes=$(stat -c '%s' "$name")
		if [ "$bytes" -lt "$min" ]; then
			got=$(sha256sum "$name" | awk '{ print $1; exit }')
		else
			got=$(hash_large "$name" "$bytes")
		fi
		if [ "$got" != "$expected" ]; then
			echo "checksum mismatch for $name" >&2
			echo "expected $expected" >&2
			echo "got $got" >&2
			exit 1
		fi
		printf '%s: OK\n' "$name"
	done < "$sums"
}

if [ "$mode" = "check" ]; then
	(
		cd "$dir"
		verify_sums
		if [ -n "$expect" ]; then
			# The manifest must name exactly the files of the list, and nothing else may be there.
			want=$(mktemp)
			have=$(mktemp)
			expected_files > "$want" || { rm -f "$want" "$have"; exit 1; }
			sed 's/^[^[:space:]]*[[:space:]]*//' SHA256SUMS | sed '/^$/d' | LC_ALL=C sort > "$have"
			if ! cmp -s "$want" "$have"; then
				echo "release-checksums.sh: SHA256SUMS does not name exactly the files of the release:" >&2
				LC_ALL=C comm -3 "$want" "$have" | sed 's|^|  |' >&2
				rm -f "$want" "$have"
				exit 1
			fi
			rm -f "$want" "$have"
		fi
	)
	exit 0
fi

list=$(mktemp)
(
	cd "$dir"
	if [ -n "$expect" ]; then
		expected_files
	else
		# The sums file doubles as the installer's download list, so the published
		# docs tree and any partial downloads must not appear in it.
		find . \( -name docs -o -name '.staging' \) -prune -o -type f \
			! -name SHA256SUMS ! -name SHA256SUMS.asc ! -name SHA256SUMS.new ! -name '*.partial' -print \
			| sed 's|^\./||' \
			| LC_ALL=C sort
	fi
) > "$list" || { rm -f "$list"; exit 1; }
total=$(wc -l < "$list" | tr -d ' ')
[ "$total" -gt 0 ] || { echo "release-checksums.sh: no files to hash in $dir" >&2; rm -f "$list"; exit 1; }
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
