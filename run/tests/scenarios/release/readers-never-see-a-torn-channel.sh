#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=300
# While releases switch the channel twenty times, two readers keep downloading from it: one
# on the file system and one over HTTP with the real curl. Neither may ever find the channel
# missing, a file that is half written, or a manifest that does not match the files beside
# it. That mismatch is what users of the test channel met daily. (E1)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/release.sh"
npt_test
npt_release_world

npt_release
npt_rc 0 "the first release"
npt_httpd "$REL_ROOT"

# A reader on the file system: resolve the channel once, as one download run does, then check
# every file of that build against its manifest.
cat > "$NPT_W/reader-fs" << 'EOF2'
#!/bin/bash
channel=$1 log=$2
rounds=0
while [ ! -e "$log.stop" ]; do
	if [ ! -e "$channel/SHA256SUMS" ]; then
		echo "round $rounds: the channel or its manifest is missing" >> "$log"
	fi
	build=$(readlink -f "$channel")
	if ! out=$(cd "$build" 2>&1 && sha256sum --check --quiet --strict SHA256SUMS 2>&1); then
		echo "round $rounds: $build does not match its manifest: $out" >> "$log"
	fi
	rounds=$((rounds + 1))
	echo "$rounds" > "$log.rounds"
done
EOF2

# A reader over HTTP: manifest, every file, manifest again. When the manifest is the same
# before and after, every file fetched in between must match it. When it changed, the channel
# was republished during the download: that is detected, not a failure.
cat > "$NPT_W/reader-http" << 'EOF2'
#!/bin/bash
url=$1 log=$2 tmp=$3
rounds=0 republished=0
mkdir -p "$tmp"
get() { curl --silent --show-error --fail --max-time 20 -o "$2" "$url/$1"; }
while [ ! -e "$log.stop" ]; do
	rounds=$((rounds + 1))
	echo "$rounds $republished" > "$log.rounds"
	if ! get SHA256SUMS "$tmp/before"; then
		echo "round $rounds: the manifest could not be fetched" >> "$log"
		continue
	fi
	bad=""
	while read -r sum name; do
		if ! get "$name" "$tmp/file"; then
			bad="$bad $name(not served)"
			continue
		fi
		[ "$(sha256sum < "$tmp/file" | cut -d ' ' -f 1)" = "$sum" ] || bad="$bad $name"
	done < "$tmp/before"
	if ! get SHA256SUMS "$tmp/after"; then
		echo "round $rounds: the manifest could not be fetched again" >> "$log"
		continue
	fi
	if cmp -s "$tmp/before" "$tmp/after"; then
		[ -z "$bad" ] || echo "round $rounds: files do not match an unchanged manifest:$bad" >> "$log"
	else
		republished=$((republished + 1))
	fi
done
echo "$rounds $republished" > "$log.rounds"
EOF2
chmod +x "$NPT_W/reader-fs" "$NPT_W/reader-http"
: > "$NPT_W/fs.log"
: > "$NPT_W/http.log"
"$NPT_W/reader-fs" "$REL_ROOT/test" "$NPT_W/fs.log" < /dev/null > /dev/null 2>&1 &
disown
"$NPT_W/reader-http" "$NPT_HTTPD_URL/test" "$NPT_W/http.log" "$NPT_W/http-tmp" < /dev/null > /dev/null 2>&1 &
disown

flips=0
previous=$(npt_channel_build)
while [ "$flips" -lt 20 ]; do
	flips=$((flips + 1))
	echo "# release $flips" >> "$REL_NEXT/run/nextpyp"
	echo "payload of release $flips" > "$REL_NEXT/run/host-processor"
	npt_release
	npt_rc 0 "release $flips"
	now=$(npt_channel_build)
	[ "$now" != "$previous" ] || npt_fail "release $flips did not switch the channel"
	previous=$now
done

: > "$NPT_W/fs.log.stop"
: > "$NPT_W/http.log.stop"
sleep 1
npt_eq "$(cat "$NPT_W/fs.log")" "" "what the file-system reader found wrong"
npt_eq "$(cat "$NPT_W/http.log")" "" "what the HTTP reader found wrong"
fs_rounds=$(cat "$NPT_W/fs.log.rounds")
read -r http_rounds http_republished < "$NPT_W/http.log.rounds"
printf 'file-system reader: %s rounds. HTTP reader: %s rounds, %s of them saw a republish.\n' \
	"$fs_rounds" "$http_rounds" "$http_republished"
[ "$fs_rounds" -ge 20 ] || npt_fail "the file-system reader made only $fs_rounds rounds: the test proved little"
[ "$http_rounds" -ge 20 ] || npt_fail "the HTTP reader made only $http_rounds rounds: the test proved little"
npt_channel_is_whole

npt_kill_world
npt_done
