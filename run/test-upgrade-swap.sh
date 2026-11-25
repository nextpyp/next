#!/bin/bash
# Exercises staged upgrade, crash undo, and rollback without Apptainer.
# Scratch lives under ${TMPDIR:-/tmp}, never in the repository.
set -euo pipefail

ROOT=$(cd "$(dirname "$0")" && pwd)
# shellcheck disable=SC1091
. "$ROOT/lib/nextpyp-ops.sh"

SCRATCH=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-upgrade.XXXXXX")
trap 'rm -rf "$SCRATCH"' EXIT

fail() {
	echo "FAIL: $*" >&2
	exit 1
}

assert_file() {
	[ -f "$1" ] || fail "missing file $1"
}

assert_eq() {
	[ "$1" = "$2" ] || fail "expected [$2] but got [$1]"
}

stage_release() {
	local dist=$1
	mkdir -p "$dist"
	printf 'web-%s' "$2" > "$dist/nextPYP.sif"
	printf 'host-%s' "$2" > "$dist/host-processor"
	printf 'user-%s' "$2" > "$dist/user-processor"
	printf '#!/bin/bash\necho nextpyp-%s\n' "$2" > "$dist/nextpyp"
	printf 'container-%s\n' "$2" > "$dist/pyp.sif"
	{
		sha256sum "$dist/nextPYP.sif" | awk '{print $1"  nextPYP.sif"}'
		sha256sum "$dist/pyp.sif" | awk '{print $1"  pyp.sif"}'
	} > "$dist/SHA256SUMS"
}

setup_tree() {
	NP_HERE=$SCRATCH/install
	NP_LOCAL=$SCRATCH/local
	NP_SHARED=$SCRATCH/shared
	NP_SHARED_EXEC=$SCRATCH/exec
	NP_CONTAINERS=$NP_SHARED_EXEC/containers
	mkdir -p "$NP_HERE" "$NP_LOCAL/db" "$NP_CONTAINERS"
	echo 'rows' > "$NP_LOCAL/db/mongod.lock"
	# Legacy layout: a regular file, the thing running jobs would have open.
	printf 'container-legacy\n' > "$NP_CONTAINERS/pyp.sif"
	printf 'web-old\n' > "$NP_HERE/nextPYP.sif"
	printf 'host-old\n' > "$NP_HERE/host-processor"
	printf 'user-old\n' > "$NP_HERE/user-processor"
	printf '#!/bin/bash\necho nextpyp-old\n' > "$NP_HERE/nextpyp"
}

echo "1. version ordering"
assert_eq "$(np_version_cmp "unknown-20200101T000000Z" "0.7.0")" "-1"
assert_eq "$(np_version_cmp "0.7.6" "0.7.5")" "1"
assert_eq "$(np_version_cmp "0.7.5" "0.7.5")" "0"
np_version_ge "0.7.6" "0.7.5"
np_version_ge "0.7.0" "unknown-20200101T000000Z"

echo "2. legacy file becomes a symlink, old bytes kept"
setup_tree
DIST=$SCRATCH/dist-new
stage_release "$DIST" new
PYP_DIST=$DIST
np_prefetch "1.2.0"
PYP_DIST=$DIST np_activate "1.2.0"
assert_eq "$(readlink "$NP_CONTAINERS/pyp.sif")" "pyp-1.2.0.sif"
assert_file "$NP_CONTAINERS/pyp-1.2.0.sif"
assert_eq "$(cat "$NP_CONTAINERS/pyp-1.2.0.sif")" "container-new"
# The legacy regular file was renamed, not truncated.
legacy=$(ls "$NP_CONTAINERS"/pyp-unknown-*.sif)
assert_eq "$(cat "$legacy")" "container-legacy"
assert_eq "$(cat "$NP_HERE/nextPYP.sif")" "web-new"
assert_eq "$(np_installed_get version)" "1.2.0"
snap=$(echo "$NP_LOCAL"/db.previous-*)
[ -d "$snap" ] || fail "missing database snapshot $snap"

echo "2b. activate publishes staged lib/nextpyp-ops.sh (and friends)"
LIBUP=$SCRATCH/lib-upgrade
mkdir -p "$LIBUP/install/lib" "$LIBUP/install/.staging/1.3.0/lib" \
	"$LIBUP/local/db" "$LIBUP/exec/containers"
echo 'rows' > "$LIBUP/local/db/mongod.lock"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$LIBUP/exec" > "$LIBUP/install/installed.toml"
printf 'old-ops\n' > "$LIBUP/install/lib/nextpyp-ops.sh"
printf 'old-phase2\n' > "$LIBUP/install/lib/nextpyp-phase2.sh"
printf 'old-config\n' > "$LIBUP/install/nextpyp-config"
printf 'web\n' > "$LIBUP/install/.staging/1.3.0/nextPYP.sif"
printf 'host\n' > "$LIBUP/install/.staging/1.3.0/host-processor"
printf 'user\n' > "$LIBUP/install/.staging/1.3.0/user-processor"
printf '#!/bin/bash\necho nextpyp\n' > "$LIBUP/install/.staging/1.3.0/nextpyp"
printf 'new-ops\n' > "$LIBUP/install/.staging/1.3.0/lib/nextpyp-ops.sh"
printf 'new-phase2\n' > "$LIBUP/install/.staging/1.3.0/lib/nextpyp-phase2.sh"
printf 'new-config\n' > "$LIBUP/install/.staging/1.3.0/nextpyp-config"
printf 'container\n' > "$LIBUP/exec/containers/pyp-1.3.0.sif"
NP_HERE=$LIBUP/install NP_LOCAL=$LIBUP/local NP_CONTAINERS=$LIBUP/exec/containers \
	NP_SHARED_EXEC=$LIBUP/exec np_activate "1.3.0" >/dev/null
cmp -s "$LIBUP/install/lib/nextpyp-ops.sh" <(printf 'new-ops\n') \
	|| fail "activate left the old nextpyp-ops.sh in place"
cmp -s "$LIBUP/install/lib/nextpyp-phase2.sh" <(printf 'new-phase2\n') \
	|| fail "activate left the old nextpyp-phase2.sh in place"
cmp -s "$LIBUP/install/nextpyp-config" <(printf 'new-config\n') \
	|| fail "activate left the old nextpyp-config in place"
cmp -s "$LIBUP/install/previous/1.2.0/lib/nextpyp-ops.sh" <(printf 'old-ops\n') \
	|| fail "activate did not stash the previous nextpyp-ops.sh"
[ ! -e "$LIBUP/install/.staging/1.3.0/lib/nextpyp-ops.sh" ] \
	|| fail "activate left the staged nextpyp-ops.sh behind"
# Restore the tree from test 2 for the same-version checks below.
NP_HERE=$SCRATCH/install
NP_LOCAL=$SCRATCH/local
NP_SHARED=$SCRATCH/shared
NP_SHARED_EXEC=$SCRATCH/exec
NP_CONTAINERS=$NP_SHARED_EXEC/containers

echo "3. a second run of the same version does nothing"
np_activate "1.2.0" | grep -q "nothing to do"

echo "3a. upgrading the recorded version hashes the installed container and does not download it again"
# Test 2 leaves PYP_DIST set. That turns off the "already installed" skip and
# this case then checksums the previous fixture instead of keeping the live file.
unset PYP_DIST
SKIPDL=$SCRATCH/skip-dl
mkdir -p "$SKIPDL/containers" "$SKIPDL/install/.staging/1.2.0"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$SKIPDL" > "$SKIPDL/install/installed.toml"
printf 'installed-container\n' > "$SKIPDL/containers/pyp-1.2.0.sif"
hash=$(sha256sum "$SKIPDL/containers/pyp-1.2.0.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "$hash" > "$SKIPDL/install/.staging/1.2.0/SHA256SUMS"
printf '#!/bin/sh\nprintf "%%s\\n" "$*" >> "$NP_WGET_LOG"\nexit 1\n' > "$SCRATCH/wget-refuse"
chmod 0755 "$SCRATCH/wget-refuse"
# NP_HEADERS blocks a real Content-Length from the release server, which would
# make these tiny fixtures look wrong-sized and force a re-download.
: > "$SCRATCH/no-remote-size"
NP_UPGRADE=1 NP_HERE=$SKIPDL/install NP_CONTAINERS=$SKIPDL/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-refuse.log \
	NP_HEADERS=$SCRATCH/no-remote-size \
	np_prefetch "1.2.0" >"$SCRATCH/skip-dl.out"
grep -q 'checksum ok: pyp.sif' "$SCRATCH/skip-dl.out" || fail "the installed container was not hashed: $(cat "$SCRATCH/skip-dl.out")"
grep -q 'does not download it' "$SCRATCH/skip-dl.out" || fail "an installed container was not kept: $(cat "$SCRATCH/skip-dl.out")"
grep -q "^match $hash " "$SKIPDL/containers/pyp-1.2.0.sif.sha256" || fail "the matching checksum was not recorded"
if [ -f "$SCRATCH/wget-refuse.log" ] && grep -q 'pyp.sif' "$SCRATCH/wget-refuse.log"; then
	fail "the recorded version downloaded pyp.sif: $(cat "$SCRATCH/wget-refuse.log")"
fi
printf '#!/bin/sh\nprintf called >> "%s"\nexit 1\n' "$SCRATCH/sha-again.log" > "$SCRATCH/sha-again"
chmod 0755 "$SCRATCH/sha-again"
rm -f "$SCRATCH/sha-again.log"
NP_UPGRADE=1 NP_HERE=$SKIPDL/install NP_CONTAINERS=$SKIPDL/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-again.log \
	NP_SHA256_CMD=$SCRATCH/sha-again \
	NP_HEADERS=$SCRATCH/no-remote-size \
	np_prefetch "1.2.0" >"$SCRATCH/skip-again.out"
grep -q 'checksum ok: pyp.sif' "$SCRATCH/skip-again.out" || fail "a recorded match was hashed again: $(cat "$SCRATCH/skip-again.out")"
[ ! -s "$SCRATCH/sha-again.log" ] || fail "a recorded match hashed the container again"
rm -f "$SCRATCH/wget-fetch.log"
NP_HERE=$SKIPDL/install NP_CONTAINERS=$SKIPDL/containers \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-fetch.log \
	NP_SHA256_CMD=$SCRATCH/sha-again \
	NP_HEADERS=$SCRATCH/no-remote-size \
	np_fetch_containers >"$SCRATCH/fetch-kept.out"
grep -q 'already installed' "$SCRATCH/fetch-kept.out" || fail "fetch-containers hashed a recorded match: $(cat "$SCRATCH/fetch-kept.out")"
if [ -f "$SCRATCH/wget-fetch.log" ] && grep -q 'pyp.sif' "$SCRATCH/wget-fetch.log"; then
	fail "fetch-containers downloaded a container that already matched"
fi

echo "3a1. fetch-containers keeps a legacy regular pyp.sif without re-downloading"
LEGF=$SCRATCH/legacy-fetch
mkdir -p "$LEGF/containers" "$LEGF/install/.staging/1.2.0" "$LEGF/install/logs"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$LEGF" > "$LEGF/install/installed.toml"
printf 'legacy-live-container\n' > "$LEGF/containers/pyp.sif"
leghash=$(sha256sum "$LEGF/containers/pyp.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "$leghash" > "$LEGF/install/.staging/1.2.0/SHA256SUMS"
rm -f "$SCRATCH/wget-legacy.log"
NP_HERE=$LEGF/install NP_CONTAINERS=$LEGF/containers \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-legacy.log \
	NP_HEADERS=$SCRATCH/no-remote-size \
	np_fetch_containers >"$SCRATCH/legacy-fetch.out"
grep -q 'already installed' "$SCRATCH/legacy-fetch.out" || fail "legacy pyp.sif was not kept: $(cat "$SCRATCH/legacy-fetch.out")"
if [ -f "$SCRATCH/wget-legacy.log" ] && grep -q 'pyp.sif' "$SCRATCH/wget-legacy.log"; then
	fail "legacy pyp.sif was downloaded again: $(cat "$SCRATCH/wget-legacy.log")"
fi
[ -f "$LEGF/containers/pyp-1.2.0.sif" ] || fail "legacy pyp.sif was not promoted to pyp-1.2.0.sif"
[ -L "$LEGF/containers/pyp.sif" ] || fail "pyp.sif was not retargeted to a symlink"
assert_eq "$(readlink "$LEGF/containers/pyp.sif")" "pyp-1.2.0.sif"
assert_eq "$(cat "$LEGF/containers/pyp-1.2.0.sif")" "legacy-live-container"

echo "3a1b. fetch-containers reuses a complete staged pyp.sif"
STAGEDF=$SCRATCH/staged-fetch
mkdir -p "$STAGEDF/containers/.staging/1.2.0" "$STAGEDF/install/.staging/1.2.0" "$STAGEDF/install/logs"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$STAGEDF" > "$STAGEDF/install/installed.toml"
printf 'already-staged-container\n' > "$STAGEDF/containers/.staging/1.2.0/pyp.sif"
stagehash=$(sha256sum "$STAGEDF/containers/.staging/1.2.0/pyp.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "$stagehash" > "$STAGEDF/install/.staging/1.2.0/SHA256SUMS"
# Remote size matches the staged file so skip_fetch accepts it.
printf 'Content-Length: %s\n' "$(wc -c < "$STAGEDF/containers/.staging/1.2.0/pyp.sif" | tr -d ' ')" > "$SCRATCH/staged-headers"
rm -f "$SCRATCH/wget-staged.log"
NP_HERE=$STAGEDF/install NP_CONTAINERS=$STAGEDF/containers \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-staged.log \
	NP_HEADERS=$SCRATCH/staged-headers \
	np_fetch_containers >"$SCRATCH/staged-fetch.out"
grep -q 'already staged' "$SCRATCH/staged-fetch.out" || fail "staged pyp.sif was not reused: $(cat "$SCRATCH/staged-fetch.out")"
if [ -f "$SCRATCH/wget-staged.log" ] && grep -q 'pyp.sif' "$SCRATCH/wget-staged.log"; then
	fail "a complete staged pyp.sif was downloaded again: $(cat "$SCRATCH/wget-staged.log")"
fi
[ -f "$STAGEDF/containers/pyp-1.2.0.sif" ] || fail "staged pyp.sif was not published"
assert_eq "$(cat "$STAGEDF/containers/pyp-1.2.0.sif")" "already-staged-container"
unset NP_HEADERS

echo "3a1c. fetch-containers repairs an unreadable staged SHA256SUMS and publishes"
PERM=$SCRATCH/sums-perm
mkdir -p "$PERM/containers/.staging/1.2.0" "$PERM/install/.staging/1.2.0" "$PERM/install/logs"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$PERM" > "$PERM/install/installed.toml"
printf 'perm-staged-container\n' > "$PERM/containers/.staging/1.2.0/pyp.sif"
permhash=$(sha256sum "$PERM/containers/.staging/1.2.0/pyp.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "$permhash" > "$PERM/install/.staging/1.2.0/SHA256SUMS"
# nobody:600 on root_squash is unreadable to the admin; mode 000 is the same for the owner.
chmod 000 "$PERM/install/.staging/1.2.0/SHA256SUMS"
printf 'Content-Length: %s\n' "$(wc -c < "$PERM/containers/.staging/1.2.0/pyp.sif" | tr -d ' ')" > "$SCRATCH/perm-headers"
rm -f "$SCRATCH/wget-perm.log"
NP_HERE=$PERM/install NP_CONTAINERS=$PERM/containers \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-perm.log \
	NP_HEADERS=$SCRATCH/perm-headers \
	np_fetch_containers >"$SCRATCH/perm-fetch.out"
[ -f "$PERM/containers/pyp-1.2.0.sif" ] || fail "unreadable SHA256SUMS blocked publish: $(cat "$SCRATCH/perm-fetch.out")"
[ -L "$PERM/containers/pyp.sif" ] || fail "unreadable SHA256SUMS left pyp.sif as a regular file"
[ -r "$PERM/install/.staging/1.2.0/SHA256SUMS" ] || fail "fetch did not repair SHA256SUMS mode"
unset NP_HEADERS

echo "3a1d. np_fetch_file makes SHA256SUMS world-readable"
SUMDEST=$SCRATCH/sums-fetch
mkdir -p "$SUMDEST" "$SCRATCH/sums-dist"
# Simulate a umask-0600 source the way mktemp leaves release checksums.
printf 'abc  pyp.sif\n' > "$SCRATCH/sums-dist/SHA256SUMS"
chmod 0600 "$SCRATCH/sums-dist/SHA256SUMS"
PYP_DIST=$SCRATCH/sums-dist np_fetch_file unused "$SUMDEST/SHA256SUMS" SHA256SUMS 1
mode=$(stat -c %a "$SUMDEST/SHA256SUMS")
case "$mode" in
	*4 | *5 | *6 | *7) ;; # last octal digit has other-read
	*) fail "SHA256SUMS mode is $mode, not world-readable" ;;
esac

echo "3a2. an installed container that does not match its checksum is downloaded again"
BADC=$SCRATCH/bad-container
mkdir -p "$BADC/containers" "$BADC/install/.staging/1.2.0" "$BADC/install/logs"
printf 'version = "1.2.0"\n' > "$BADC/install/installed.toml"
printf 'wrong-container\n' > "$BADC/containers/pyp-1.2.0.sif"
printf 'abc  pyp.sif\n' > "$BADC/install/.staging/1.2.0/SHA256SUMS"
printf '#!/bin/sh\ntouch "$NP_SPAWN_MARK"\n' > "$SCRATCH/spawn-mismatch"
chmod 0755 "$SCRATCH/spawn-mismatch"
rm -f "$SCRATCH/spawned-mismatch"
NP_HERE=$BADC/install NP_CONTAINERS=$BADC/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-mismatch.log \
	NP_FETCH_SPAWN=$SCRATCH/spawn-mismatch NP_SPAWN_MARK=$SCRATCH/spawned-mismatch \
	np_prefetch "1.2.0" >"$SCRATCH/mismatch.out"
grep -q 'does not match the release checksum' "$SCRATCH/mismatch.out" || fail "a bad container was kept: $(cat "$SCRATCH/mismatch.out")"
grep -q 'download again in the background' "$SCRATCH/mismatch.out" || fail "a bad container was not downloaded again: $(cat "$SCRATCH/mismatch.out")"
grep -q 'does not download it' "$SCRATCH/mismatch.out" && fail "a bad container was treated as installed: $(cat "$SCRATCH/mismatch.out")"
[ -f "$SCRATCH/spawned-mismatch" ] || fail "the replacement download was not started"
[ -f "$BADC/containers/.staging/1.2.0/pyp.sif.restage" ] || fail "a mismatched container was not marked for staging"
grep -q '^mismatch abc ' "$BADC/containers/pyp-1.2.0.sif.sha256" || fail "the failed checksum was not recorded"
rm -f "$SCRATCH/sha-again.log"
rc=0
NP_HERE=$BADC/install NP_CONTAINERS=$BADC/containers NP_SHA256_CMD=$SCRATCH/sha-again \
	np_installed_container_matches 1.2.0 "$BADC/install/.staging/1.2.0/SHA256SUMS" || rc=$?
[ "$rc" = 1 ] || fail "a recorded mismatch returned $rc"
[ ! -s "$SCRATCH/sha-again.log" ] || fail "a recorded mismatch hashed the container again"

echo "3a3. a wrong-size installed container skips the checksum"
SIZEC=$SCRATCH/size-skip
mkdir -p "$SIZEC/containers" "$SIZEC/install/.staging/1.2.0"
printf 'version = "1.2.0"\n' > "$SIZEC/install/installed.toml"
printf 'short-container\n' > "$SIZEC/containers/pyp-1.2.0.sif"
printf 'abc  pyp.sif\n' > "$SIZEC/install/.staging/1.2.0/SHA256SUMS"
printf 'Content-Length: 47244640256\n' > "$SCRATCH/size-headers"
rm -f "$SCRATCH/sha-again.log"
rc=0
out=$(
	NP_HERE=$SIZEC/install NP_CONTAINERS=$SIZEC/containers \
		NP_HEADERS=$SCRATCH/size-headers NP_SHA256_CMD=$SCRATCH/sha-again \
		np_installed_container_matches 1.2.0 "$SIZEC/install/.staging/1.2.0/SHA256SUMS" 2>&1
) || rc=$?
[ "$rc" = 1 ] || fail "a wrong-size container returned $rc"
printf '%s\n' "$out" | grep -q 'Skipping the checksum' || fail "a wrong-size container was still hashed: $out"
[ ! -s "$SCRATCH/sha-again.log" ] || fail "a wrong-size container hashed the file"
grep -q '^mismatch abc ' "$SIZEC/containers/pyp-1.2.0.sif.sha256" || fail "a wrong-size mismatch was not recorded"
unset NP_HEADERS

echo "3c. a missing container for the recorded version downloads in the background"
MISS=$SCRATCH/miss-dl
mkdir -p "$MISS/containers" "$MISS/install/.staging/1.2.0"
printf 'version = "1.2.0"\n' > "$MISS/install/installed.toml"
printf 'abc  pyp.sif\n' > "$MISS/install/.staging/1.2.0/SHA256SUMS"
printf '#!/bin/sh\ntouch "$NP_SPAWN_MARK"\n' > "$SCRATCH/spawn-fetch"
chmod 0755 "$SCRATCH/spawn-fetch"
: > "$SCRATCH/wget-miss.log"
NP_HERE=$MISS/install NP_CONTAINERS=$MISS/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-miss.log \
	NP_FETCH_SPAWN=$SCRATCH/spawn-fetch NP_SPAWN_MARK=$SCRATCH/spawned \
	np_prefetch "1.2.0" >"$SCRATCH/miss-dl.out"
grep -q 'download in the background' "$SCRATCH/miss-dl.out" || fail "a missing container stayed in the foreground: $(cat "$SCRATCH/miss-dl.out")"
i=0
while [ ! -f "$SCRATCH/spawned" ] && [ "$i" -lt 20 ]; do
	sleep 0.1
	i=$((i + 1))
done
[ -f "$SCRATCH/spawned" ] || fail "the background download was not started"
[ "${NP_CONTAINER_BACKGROUND:-}" = 1 ] || fail "the background download was not recorded"
if grep -q '/pyp.sif' "$SCRATCH/wget-miss.log"; then
	fail "the missing container was downloaded in the foreground: $(cat "$SCRATCH/wget-miss.log")"
fi

echo "3c2. a second container download is refused while one is running"
DUP=$SCRATCH/dup-fetch
mkdir -p "$DUP/containers" "$DUP/install/logs"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$DUP" > "$DUP/install/installed.toml"
mkdir -p "$DUP/containers/.fetch.lock.d"
printf '%s\n' "$$" > "$DUP/containers/.fetch.lock.d/pid"
printf '#!/bin/sh\ntouch "$NP_SPAWN_MARK"\n' > "$SCRATCH/spawn-dup"
chmod 0755 "$SCRATCH/spawn-dup"
rm -f "$SCRATCH/spawned-dup"
out=$(NP_HERE=$DUP/install NP_CONTAINERS=$DUP/containers \
	NP_FETCH_SPAWN=$SCRATCH/spawn-dup NP_SPAWN_MARK=$SCRATCH/spawned-dup \
	np_background_missing_container 1.2.0)
printf '%s\n' "$out" | grep -q 'already running' || fail "a busy download was not named: $out"
printf '%s\n' "$out" | grep -q 'fetch-status' || fail "a busy download did not say how to watch: $out"
[ ! -f "$SCRATCH/spawned-dup" ] || fail "a second background download was started"
rm -f "$SCRATCH/wget-dup.log"
out=$(NP_HERE=$DUP/install NP_CONTAINERS=$DUP/containers \
	NP_WGET=$SCRATCH/wget-refuse NP_WGET_LOG=$SCRATCH/wget-dup.log \
	np_fetch_containers || true)
printf '%s\n' "$out" | grep -q 'already running' || fail "fetch-containers did not refuse a busy download: $out"
if [ -f "$SCRATCH/wget-dup.log" ] && grep -q 'pyp.sif' "$SCRATCH/wget-dup.log"; then
	fail "fetch-containers downloaded while another download held the lock"
fi
# A stale lock from a dead pid is cleared so a new download can start.
mkdir -p "$DUP/containers/.fetch.lock.d"
printf '999999\n' > "$DUP/containers/.fetch.lock.d/pid"
rm -f "$SCRATCH/spawned-stale"
out=$(NP_HERE=$DUP/install NP_CONTAINERS=$DUP/containers \
	NP_FETCH_SPAWN=$SCRATCH/spawn-dup NP_SPAWN_MARK=$SCRATCH/spawned-stale \
	np_background_missing_container 1.2.0)
printf '%s\n' "$out" | grep -q 'download in the background' || fail "a stale fetch lock blocked a new download: $out"
i=0
while [ ! -f "$SCRATCH/spawned-stale" ] && [ "$i" -lt 20 ]; do
	sleep 0.1
	i=$((i + 1))
done
[ -f "$SCRATCH/spawned-stale" ] || fail "a stale fetch lock prevented starting a download"
rm -rf "$DUP/containers/.fetch.lock.d"

echo "3c3. a skipped nextPYP-fetch unit still starts the download"
SKIP=$SCRATCH/fetch-skip
mkdir -p "$SKIP/containers" "$SKIP/install/logs"
printf 'version = "1.2.0"\n' > "$SKIP/install/installed.toml"
cat > "$SCRATCH/systemctl-skip" << 'EOF'
#!/bin/sh
echo "$@" >> "$NP_SYSTEMCTL_LOG"
case "$*" in
	"start --no-block nextPYP-fetch") exit 0 ;;
	"show -p ConditionResult --value nextPYP-fetch") printf 'no\n'; exit 0 ;;
	*) exit 0 ;;
esac
EOF
chmod 0755 "$SCRATCH/systemctl-skip"
# Mode 644: adopted copies on root_squash often lose +x. bash must still run it.
cat > "$SCRATCH/nextpyp-skip" << 'EOF'
#!/bin/bash
case "${1:-}" in
	fetch-containers) touch "$NP_SPAWN_MARK" ;;
esac
EOF
chmod 0644 "$SCRATCH/nextpyp-skip"
rm -f "$SCRATCH/spawned-skip"
: > "$SCRATCH/systemctl-skip.log"
out=$(NP_HERE=$SKIP/install NP_CONTAINERS=$SKIP/containers \
	NP_SYSTEMCTL=$SCRATCH/systemctl-skip NP_SYSTEMCTL_LOG=$SCRATCH/systemctl-skip.log \
	NP_SCRIPT=$SCRATCH/nextpyp-skip NP_SPAWN_MARK=$SCRATCH/spawned-skip \
	np_background_missing_container 1.2.0 mismatch)
printf '%s\n' "$out" | grep -q 'download again in the background' || fail "a skipped unit hid the mismatch: $out"
i=0
while [ ! -f "$SCRATCH/spawned-skip" ] && [ "$i" -lt 20 ]; do
	sleep 0.1
	i=$((i + 1))
done
[ -f "$SCRATCH/spawned-skip" ] || fail "a skipped fetch unit did not fall back to starting the download"
grep -q 'start --no-block nextPYP-fetch' "$SCRATCH/systemctl-skip.log" || fail "the fetch unit was not tried first"
grep -q 'Background download log:' <<<"$out" || fail "a nohup fallback did not name its log: $out"

echo "3c4. a fetch unit that starts is not also spawned under nohup"
OKUNIT=$SCRATCH/fetch-unit-ok
mkdir -p "$OKUNIT/containers" "$OKUNIT/install/logs"
printf 'version = "1.2.0"\n' > "$OKUNIT/install/installed.toml"
cat > "$SCRATCH/systemctl-ok" << 'EOF'
#!/bin/sh
echo "$@" >> "$NP_SYSTEMCTL_LOG"
case "$*" in
	"start --no-block nextPYP-fetch") exit 0 ;;
	"show -p ConditionResult --value nextPYP-fetch") printf 'yes\n'; exit 0 ;;
	*) exit 0 ;;
esac
EOF
chmod 0755 "$SCRATCH/systemctl-ok"
rm -f "$SCRATCH/spawned-ok"
: > "$SCRATCH/systemctl-ok.log"
out=$(NP_HERE=$OKUNIT/install NP_CONTAINERS=$OKUNIT/containers \
	NP_SYSTEMCTL=$SCRATCH/systemctl-ok NP_SYSTEMCTL_LOG=$SCRATCH/systemctl-ok.log \
	NP_SCRIPT=$SCRATCH/nextpyp-skip NP_SPAWN_MARK=$SCRATCH/spawned-ok \
	np_background_missing_container 1.2.0)
sleep 0.3
[ ! -f "$SCRATCH/spawned-ok" ] || fail "a started fetch unit was also spawned under nohup"
grep -q 'start --no-block nextPYP-fetch' "$SCRATCH/systemctl-ok.log" || fail "a healthy fetch unit was not started"

echo "3c5. fetch-status names a pending restage while the old file is still verified"
REST=$SCRATCH/fetch-restage-status
mkdir -p "$REST/containers/.staging/1.2.0" "$REST/install"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$REST" > "$REST/install/installed.toml"
printf '{\n  "state": "verified",\n  "bytes": 100,\n  "total": 100,\n  "error": ""\n}\n' \
	> "$REST/containers/fetch-status.json"
: > "$REST/containers/.staging/1.2.0/pyp.sif.restage"
out=$(NP_HERE=$REST/install NP_CONTAINERS=$REST/containers np_fetch_status_show)
printf '%s\n' "$out" | grep -q 'container download: verified' || fail "verified status was hidden: $out"
printf '%s\n' "$out" | grep -q 'marked for download' || fail "a pending restage was not named: $out"
printf '%s\n' "$out" | grep -q 'fetch-containers' || fail "a pending restage did not say how to start it: $out"

echo "3c6. a restage marker counts as a download still running"
if ! NP_HERE=$REST/install NP_CONTAINERS=$REST/containers np_container_download_running; then
	fail "a pending restage was not treated as an in-progress download"
fi
printf '{\n  "state": "verifying",\n  "bytes": 100,\n  "total": 100,\n  "error": ""\n}\n' \
	> "$REST/containers/fetch-status.json"
: > "$REST/containers/pyp-1.2.0.sif"
ln -sfn pyp-1.2.0.sif "$REST/containers/pyp.sif"
: > "$REST/containers/pyp-1.2.0.sif.sha256"
NP_HERE=$REST/install NP_CONTAINERS=$REST/containers np_fetch_heal_verified
state=$(np_json_field "$REST/containers/fetch-status.json" state)
[ "$state" = verifying ] || fail "heal marked a restage as verified: $state"

echo "3d. a background container download does not end as nothing to do"
end=$(NP_PHASE_I=1 NP_PHASE_N=3 NP_HERE=$MISS/install NP_CONTAINERS=$MISS/containers np_upgrade_recorded_version 1.2.0)
printf '%s\n' "$end" | grep -q 'downloading in the background' || fail "the ending hid the background download: $end"
printf '%s\n' "$end" | grep -F -q '[2/3] snapshot waiting: the compute container is still downloading' || fail "snapshot was not shown as waiting: $end"
printf '%s\n' "$end" | grep -F -q '[3/3] activate waiting: the compute container is still downloading' || fail "activation was not shown as waiting: $end"
printf '%s\n' "$end" | grep -q 'fetch-status' || fail "the ending did not say how to watch the download: $end"
printf '%s\n' "$end" | grep -q 'nothing to do' && fail "a background download ended as nothing to do: $end"
unset NP_CONTAINER_BACKGROUND

echo "3e. a missing nextPYP.sif is installed from staging while the container downloads"
WEB=$SCRATCH/missing-web
mkdir -p "$WEB/install/.staging/1.2.0"
printf 'version = "1.2.0"\n' > "$WEB/install/installed.toml"
printf 'web-staged\n' > "$WEB/install/.staging/1.2.0/nextPYP.sif"
printf 'host-live\n' > "$WEB/install/host-processor"
printf 'host-staged\n' > "$WEB/install/.staging/1.2.0/host-processor"
ln -s missing "$WEB/install/user-processor"
printf 'user-staged\n' > "$WEB/install/.staging/1.2.0/user-processor"
end=$(NP_PHASE_I=1 NP_PHASE_N=3 NP_CONTAINER_BACKGROUND=1 \
	NP_HERE=$WEB/install NP_CONTAINERS=$WEB/containers \
	np_upgrade_recorded_version 1.2.0)
printf '%s\n' "$end" | grep -q 'Installed missing nextPYP.sif from the staged release.' || fail "the missing website container was not installed: $end"
printf '%s\n' "$end" | grep -q 'Installed missing user-processor from the staged release.' || fail "a broken symlink was left in place: $end"
printf '%s\n' "$end" | grep -q 'Installed missing host-processor' && fail "an existing program file was replaced: $end"
printf '%s\n' "$end" | grep -q 'downloading in the background' || fail "installing the missing file hid the background download: $end"
cmp -s "$WEB/install/nextPYP.sif" <(printf 'web-staged\n') || fail "the live website container is not the staged copy"
cmp -s "$WEB/install/.staging/1.2.0/nextPYP.sif" <(printf 'web-staged\n') || fail "installing the missing file removed the staged copy"
cmp -s "$WEB/install/host-processor" <(printf 'host-live\n') || fail "the existing program file changed"
cmp -s "$WEB/install/user-processor" <(printf 'user-staged\n') || fail "the broken symlink was not replaced"
[ ! -L "$WEB/install/user-processor" ] || [ -f "$WEB/install/user-processor" ] || fail "user-processor is still a broken symlink"

echo "3f. a republished release replaces staged files whose checksum changed"
REPUB=$SCRATCH/repub
mkdir -p "$REPUB/install/.staging/test" "$REPUB/containers"
printf 'old-web\n' > "$REPUB/install/.staging/test/nextPYP.sif"
printf 'host-bytes\n' > "$REPUB/install/.staging/test/host-processor"
printf 'new-web\n' > "$SCRATCH/new-web"
oldhash=$(sha256sum "$REPUB/install/.staging/test/nextPYP.sif" | awk '{print $1}')
hosthash=$(sha256sum "$REPUB/install/.staging/test/host-processor" | awk '{print $1}')
newhash=$(sha256sum "$SCRATCH/new-web" | awk '{print $1}')
printf '%s  nextPYP.sif\n%s  host-processor\n' "$oldhash" "$hosthash" > "$REPUB/install/.staging/test/SHA256SUMS"
printf '%s  nextPYP.sif\n%s  host-processor\n' "$newhash" "$hosthash" > "$SCRATCH/new-sums"
cat > "$SCRATCH/wget-refresh" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$SCRATCH/wget-refresh.log"
out=""
url=""
while [ "\$#" -gt 0 ]; do
	if [ "\$1" = "-O" ]; then
		out=\$2
		shift 2
		continue
	fi
	url=\$1
	shift
done
case "\$url" in
	*/SHA256SUMS.asc) exit 1 ;;
	*/SHA256SUMS) cat "$SCRATCH/new-sums" > "\$out" ;;
	*/nextPYP.sif) cat "$SCRATCH/new-web" > "\$out" ;;
	*) exit 1 ;;
esac
EOF
chmod 0755 "$SCRATCH/wget-refresh"
: > "$SCRATCH/wget-refresh.log"
unset PYP_DIST
NP_HERE=$REPUB/install NP_CONTAINERS=$REPUB/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refresh \
	np_prefetch test >"$SCRATCH/repub.out"
grep -q 'Updated SHA256SUMS from the release.' "$SCRATCH/repub.out" || fail "a changed checksum file was kept: $(cat "$SCRATCH/repub.out")"
grep -q 'Replacing staged nextPYP.sif' "$SCRATCH/repub.out" || fail "the stale website container was kept: $(cat "$SCRATCH/repub.out")"
grep -q 'Replacing staged host-processor' "$SCRATCH/repub.out" && fail "an unchanged file was replaced: $(cat "$SCRATCH/repub.out")"
cmp -s "$REPUB/install/.staging/test/nextPYP.sif" "$SCRATCH/new-web" || fail "the staged website container is still the old release"
cmp -s "$REPUB/install/.staging/test/SHA256SUMS" "$SCRATCH/new-sums" || fail "the staged checksum file is still the old release"
cmp -s "$REPUB/install/.staging/test/host-processor" <(printf 'host-bytes\n') || fail "the unchanged file was rewritten"
grep -q '/nextPYP.sif' "$SCRATCH/wget-refresh.log" || fail "the changed file was not downloaded"
grep -q '/host-processor' "$SCRATCH/wget-refresh.log" && fail "an unchanged file was downloaded"
: > "$SCRATCH/wget-refresh.log"
NP_HERE=$REPUB/install NP_CONTAINERS=$REPUB/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-refresh \
	np_prefetch test >"$SCRATCH/repub-again.out"
grep -q 'Updated SHA256SUMS' "$SCRATCH/repub-again.out" && fail "an unchanged checksum file was replaced"
grep -q '/nextPYP.sif' "$SCRATCH/wget-refresh.log" && fail "a current file was downloaded again"
printf 'version = "test"\n' > "$REPUB/install/installed.toml"
printf 'old-live\n' > "$REPUB/install/nextPYP.sif"
rc=0
NP_HERE=$REPUB/install NP_CONTAINERS=$REPUB/containers \
	np_upgrade_recorded_version test >/dev/null || rc=$?
[ "$rc" = 1 ] || fail "changed program files were left uninstalled, exit $rc"

echo "3g. a changed compute-container checksum is staged without replacing the installed file"
RESTAGE=$SCRATCH/restage
mkdir -p "$RESTAGE/install/.staging/1.2.0" "$RESTAGE/containers/.staging/1.2.0"
printf 'version = "1.2.0"\n' > "$RESTAGE/install/installed.toml"
printf 'installed-container\n' > "$RESTAGE/containers/pyp-1.2.0.sif"
printf 'oldhash  pyp.sif\n' > "$RESTAGE/install/.staging/1.2.0/SHA256SUMS"
printf 'newhash  pyp.sif\n' > "$SCRATCH/restage-sums"
cat > "$SCRATCH/wget-restage" << EOF
#!/bin/sh
out=""
url=""
while [ "\$#" -gt 0 ]; do
	if [ "\$1" = "-O" ]; then
		out=\$2
		shift 2
		continue
	fi
	url=\$1
	shift
done
case "\$url" in
	*/SHA256SUMS) cat "$SCRATCH/restage-sums" > "\$out" ;;
	*) exit 1 ;;
esac
EOF
chmod 0755 "$SCRATCH/wget-restage"
printf '#!/bin/sh\ntouch "%s/restage-spawned"\n' "$SCRATCH" > "$SCRATCH/spawn-restage"
chmod 0755 "$SCRATCH/spawn-restage"
NP_HERE=$RESTAGE/install NP_CONTAINERS=$RESTAGE/containers NP_LOCK_HELD=1 \
	NP_WGET=$SCRATCH/wget-restage NP_FETCH_SPAWN=$SCRATCH/spawn-restage \
	np_prefetch 1.2.0 >"$SCRATCH/restage.out"
i=0
while [ ! -f "$SCRATCH/restage-spawned" ] && [ "$i" -lt 20 ]; do
	sleep 0.1
	i=$((i + 1))
done
grep -q 'Updated SHA256SUMS from the release.' "$SCRATCH/restage.out" || fail "the container checksum was not refreshed: $(cat "$SCRATCH/restage.out")"
grep -q 'does not download it' "$SCRATCH/restage.out" && fail "a changed container was treated as the installed one: $(cat "$SCRATCH/restage.out")"
[ -f "$RESTAGE/containers/.staging/1.2.0/pyp.sif.restage" ] || fail "the container was not marked for staging"
[ -f "$SCRATCH/restage-spawned" ] || fail "the replacement container download was not started"
cmp -s "$RESTAGE/containers/pyp-1.2.0.sif" <(printf 'installed-container\n') || fail "the installed container was replaced during download"
grep -q 'pyp.sif.restage' "$ROOT/lib/nextpyp-phase2.sh" || fail "the container download ignores a changed checksum"

echo "3b. a new container staged for the same version replaces the installed one"
cstage=$(np_container_staging "1.2.0")
mkdir -p "$cstage"
printf 'container-rebuilt\n' > "$cstage/pyp-1.2.0.sif"
sleep 1
touch "$cstage/pyp-1.2.0.sif"
out=$(np_activate "1.2.0")
printf '%s\n' "$out" | grep -q 'nothing to do' && fail "a rebuilt container was ignored: $out"
assert_eq "$(cat "$NP_CONTAINERS/pyp-1.2.0.sif")" "container-rebuilt"
assert_eq "$(readlink "$NP_CONTAINERS/pyp.sif")" "pyp-1.2.0.sif"

echo "4. downgrade is refused"
DISTOLD=$SCRATCH/dist-old
stage_release "$DISTOLD" old
set +e
( PYP_DIST=$DISTOLD np_prefetch "0.9.0" && PYP_DIST=$DISTOLD np_activate "0.9.0" )
rc=$?
set -e
[ "$rc" = 8 ] || fail "downgrade exit $rc, expected 8"
assert_eq "$(np_installed_get version)" "1.2.0"

echo "5. an interrupted swap is undone from the journal"
printf 'live\n' > "$NP_HERE/nextPYP.sif"
NP_JOURNAL=$NP_HERE/.swap-in-progress
: > "$NP_JOURNAL"
mkdir -p "$NP_HERE/previous/crash"
np_mv "$NP_HERE/nextPYP.sif" "$NP_HERE/previous/crash/nextPYP.sif"
[ ! -f "$NP_HERE/nextPYP.sif" ]
np_undo
assert_eq "$(cat "$NP_HERE/nextPYP.sif")" "live"
[ ! -f "$NP_HERE/.swap-in-progress" ]

echo "6. rollback restores the previous small files and the symlink"
# Re-activate so there is a recorded previous version with files.
printf 'web-new\n' > "$NP_HERE/nextPYP.sif"
# The crash test moved the old nextPYP aside; put a coherent previous/ back via a fresh tree.
rm -rf "$SCRATCH/install" "$SCRATCH/exec" "$SCRATCH/local"
setup_tree
PYP_DIST=$DIST np_prefetch "1.2.0"
PYP_DIST=$DIST np_activate "1.2.0"
old_link_target=$(readlink "$NP_CONTAINERS/pyp.sif")
np_rollback --with-db
assert_eq "$(cat "$NP_HERE/nextPYP.sif")" "web-old"
assert_eq "$(cat "$NP_LOCAL/db/mongod.lock")" "rows"
[ -d "$NP_LOCAL"/db.failed-1.2.0-* ]
# Symlink points at the renamed legacy container.
assert_eq "$(cat "$NP_CONTAINERS/pyp.sif")" "container-legacy"
# The new container file is still on disk for any job that was pinned to it.
assert_file "$NP_CONTAINERS/$old_link_target"

echo "7. checksum mismatch refuses the download and removes the staged file"
BAD=$SCRATCH/dist-bad
stage_release "$BAD" bad
echo "0000000000000000000000000000000000000000000000000000000000000000  nextPYP.sif" > "$BAD/SHA256SUMS"
rm -rf "$NP_HERE/.staging"
set +e
( PYP_DIST=$BAD np_prefetch "9.9.9" >"$SCRATCH/bad-sum.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "checksum exit $rc, expected 5"
[ ! -e "$NP_HERE/.staging/9.9.9/nextPYP.sif" ] || fail "a mismatched staged file was kept"
grep -q 'staged copy was removed' "$SCRATCH/bad-sum.out" || fail "the mismatch did not say the file was removed"
BADC=$SCRATCH/bad-container
mkdir -p "$BADC"
printf 'not-a-container\n' > "$BADC/pyp-9.9.9.sif"
ln -s "pyp-9.9.9.sif" "$BADC/pyp.sif"
echo "0000000000000000000000000000000000000000000000000000000000000000  pyp.sif" > "$BADC/SHA256SUMS"
set +e
( np_verify_tree "$BADC" "$BADC/SHA256SUMS" >"$SCRATCH/bad-link.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "container checksum exit $rc, expected 5"
[ ! -e "$BADC/pyp.sif" ] || fail "a mismatched container link was kept"
[ ! -e "$BADC/pyp-9.9.9.sif" ] || fail "a mismatched versioned container was kept"

echo "7b. verify-tree trusts a staged pyp.sif match sidecar and does not hash again"
VOK=$SCRATCH/verify-sidecar-ok
mkdir -p "$VOK"
printf 'staged-container\n' > "$VOK/pyp-1.2.0.sif"
ln -s "pyp-1.2.0.sif" "$VOK/pyp.sif"
hash=$(sha256sum "$VOK/pyp-1.2.0.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "$hash" > "$VOK/SHA256SUMS"
np_container_record "$VOK/pyp-1.2.0.sif" match "$hash"
printf '#!/bin/sh\nprintf called >> "%s"\nexit 1\n' "$SCRATCH/verify-sha.log" > "$SCRATCH/verify-sha"
chmod 0755 "$SCRATCH/verify-sha"
rm -f "$SCRATCH/verify-sha.log"
out=$(NP_SHA256_CMD=$SCRATCH/verify-sha np_verify_tree "$VOK" "$VOK/SHA256SUMS")
printf '%s\n' "$out" | grep -q 'checksum ok: pyp.sif' || fail "a recorded staged match was not accepted: $out"
[ ! -s "$SCRATCH/verify-sha.log" ] || fail "a recorded staged match was hashed again"
[ -f "$VOK/pyp-1.2.0.sif" ] || fail "a recorded staged match was removed"

echo "7c. verify-tree removes a staged pyp.sif with a recorded mismatch without hashing"
VBAD=$SCRATCH/verify-sidecar-bad
mkdir -p "$VBAD"
printf 'staged-bad\n' > "$VBAD/pyp-1.2.0.sif"
ln -s "pyp-1.2.0.sif" "$VBAD/pyp.sif"
printf 'abc  pyp.sif\n' > "$VBAD/SHA256SUMS"
np_container_record "$VBAD/pyp-1.2.0.sif" mismatch abc
rm -f "$SCRATCH/verify-sha.log"
set +e
( NP_SHA256_CMD=$SCRATCH/verify-sha np_verify_tree "$VBAD" "$VBAD/SHA256SUMS" >"$SCRATCH/verify-bad.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "a recorded staged mismatch exit was $rc, expected 5"
[ ! -s "$SCRATCH/verify-sha.log" ] || fail "a recorded staged mismatch was hashed"
[ ! -e "$VBAD/pyp.sif" ] || fail "a recorded staged mismatch link was kept"
[ ! -e "$VBAD/pyp-1.2.0.sif" ] || fail "a recorded staged mismatch file was kept"
grep -q 'recorded earlier' "$SCRATCH/verify-bad.out" || fail "a recorded staged mismatch did not say why: $(cat "$SCRATCH/verify-bad.out")"

echo "8. a second install on a managed tree does nothing"
MANAGED=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-managed.XXXXXX")
mkdir -p "$MANAGED/dist"
printf 'x' > "$MANAGED/installed.toml"
set +e
(cd "$MANAGED" && PYP_DIST="$MANAGED/dist" sh "$ROOT/install")
rc=$?
set -e
rm -rf "$MANAGED"
[ "$rc" = 0 ] || fail "install exit $rc, expected 0"

echo "9. a non-interactive upgrade refuses to stop the website when jobs cannot be seen"
NOBIN=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-nobin.XXXXXX")
set +e
( PATH="$NOBIN" np_confirm_upgrade "1.2.0" </dev/null )
rc=$?
set -e
rm -rf "$NOBIN"
[ "$rc" = 8 ] || fail "confirm exit $rc, expected 8"

echo "10. activation stops the service before copying the database, then starts it"
rm -rf "$SCRATCH/install" "$SCRATCH/exec" "$SCRATCH/local"
setup_tree
FAKE=$SCRATCH/fakebin
mkdir -p "$FAKE"
LOG=$SCRATCH/systemctl.log
: > "$LOG"
cat > "$FAKE/systemctl" <<'EOF'
#!/bin/sh
echo "$@" >> "$NP_SYSTEMCTL_LOG"
exit 0
EOF
chmod +x "$FAKE/systemctl"
PYP_DIST=$DIST np_prefetch "1.2.0"
NP_SYSTEMCTL="$FAKE/systemctl" \
	NP_SYSTEMCTL_LOG="$LOG" \
	NP_MANAGE_SERVICE=1 \
	NP_SKIP_CHECK=1 \
	NP_HEALTH_CMD=true \
	NP_SCRIPT=/bin/true \
	np_activate "1.2.0"
stop_line=$(grep -n '^stop ' "$LOG" | head -n 1 | cut -d: -f1)
start_line=$(grep -n '^start ' "$LOG" | head -n 1 | cut -d: -f1)
[ -n "$stop_line" ] || fail "service was not stopped"
[ -n "$start_line" ] || fail "service was not started"
[ "$stop_line" -lt "$start_line" ] || fail "start ran before stop"
snap=$(echo "$NP_LOCAL"/db.previous-*)
[ -d "$snap" ] || fail "snapshot missing after the stop"

echo "11. drain waits until squeue reports no jobs"
QUEUE=$SCRATCH/squeue-count
echo 0 > "$QUEUE"
cat > "$FAKE/squeue" <<'EOF'
#!/bin/sh
n=$(cat "$NP_SQUEUE_COUNT")
echo $((n + 1)) > "$NP_SQUEUE_COUNT"
if [ "$n" -lt 2 ]; then
	echo "1 R nextpyp"
fi
exit 0
EOF
chmod +x "$FAKE/squeue"
PATH="$FAKE:/usr/bin:/bin" \
	NP_SQUEUE_COUNT="$QUEUE" \
	NP_UPGRADE_JOBS=drain \
	NP_UPGRADE_TIMEOUT=30s \
	NP_POLL_SECONDS=1 \
	np_confirm_upgrade "2.0.0"
[ -f "$NP_HERE/maintenance" ] || fail "drain did not set maintenance"
grep -q 'upgrade by' "$NP_HERE/maintenance"
calls=$(cat "$QUEUE")
[ "$calls" -ge 3 ] || fail "squeue was called $calls times, expected at least 3"

echo "12. an unattended upgrade skips a database larger than the limit"
rm -rf "$SCRATCH/install" "$SCRATCH/exec" "$SCRATCH/local"
setup_tree
printf 'x' > "$NP_LOCAL/db/big"
PYP_DIST=$DIST np_prefetch "1.2.0"
PYP_BACKUP_DB_MAX_GB=0 np_activate "1.2.0"
snap=$(echo "$NP_LOCAL"/db.previous-* )
[ -d "$snap" ] && fail "snapshot was taken despite PYP_BACKUP_DB_MAX_GB=0"

echo "13. uninstall removes upgrade artifacts and lists database backups"
TREE=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-uninstall.XXXXXX")
mkdir -p "$TREE/local/db" "$TREE/local/db.previous-1" "$TREE/shared" "$TREE/sharedExec" "$TREE/previous/1" "$TREE/.staging/1" "$TREE/lib"
printf 'cfg' > "$TREE/sharedExec/config.toml"
printf 'live' > "$TREE/local/db/mongod.lock"
printf 'old' > "$TREE/local/db.previous-1/mongod.lock"
printf 'ver' > "$TREE/installed.toml"
printf 'ops' > "$TREE/lib/nextpyp-ops.sh"
printf 'keep\n' > "$TREE/uninstall"
NP_UNINSTALL_HERE="$TREE" sh "$ROOT/uninstall" > "$TREE/out"
[ ! -f "$TREE/installed.toml" ] || fail "installed.toml was kept"
[ ! -d "$TREE/previous" ] || fail "previous/ was kept"
[ ! -d "$TREE/.staging" ] || fail "staging was kept"
[ -f "$TREE/uninstall" ] || fail "uninstall removed itself before purge"
[ -e "$TREE/local/db.previous-1" ] || fail "database backup was removed"
[ -f "$TREE/local/db/mongod.lock" ] || fail "live database was removed"
grep -q 'database backup' "$TREE/out" || fail "database backup was not listed"
grep -q "sh \"$(realpath "$ROOT/uninstall")\" --purge" "$TREE/out" || fail "the purge command does not name this script: $(cat "$TREE/out")"
grep -q './uninstall --purge' "$TREE/out" && fail "the purge command depends on the current directory"
rm -rf "$TREE"

echo "14. doctor reports a healthy tree, and a second process cannot take the lock"
np_doctor
exec 8>&-
NP_LOCK_HELD=0
flock "$NP_HERE/.install.lock" sleep 5 &
holder=$!
sleep 0.2
set +e
( unset NP_LOCK_FD; np_lock )
rc=$?
set -e
kill -9 "$holder" 2>/dev/null || true
wait "$holder" 2>/dev/null || true
[ "$rc" = 8 ] || fail "locked np_lock exit $rc, expected 8"

echo "15. the website job list is preferred, and an idle prune deletes the previous container"
JOBS=$SCRATCH/jobs.sh
cat > "$JOBS" << 'EOF'
#!/bin/sh
printf 'JOB\tstarted\t/data/pyp-1.0.sif\trefine\n'
printf 'JOB\tlaunched\t/data/pyp-1.0.sif\timport\n'
EOF
chmod +x "$JOBS"
NP_SCRIPT=$JOBS
np_slurm_job_count
count=$NP_JOB_COUNT
[ "$count" = "2" ] || fail "job count $count, expected 2"
[ "$NP_JOB_SOURCE" = "nextpyp" ] || fail "source $NP_JOB_SOURCE"
cat > "$JOBS" << 'EOF'
#!/bin/sh
cat << 'OUT'
2 nextPYP jobs: 1 launched, 1 started

  status   | name   | owner | container     | events
  launched | ping   | alice | -             | submitted 2026-11-11 06:40, launched 2026-11-11 06:41 (1m ago)
  started  | refine | bob   | /data/pyp.sif | started 2026-11-11 06:41 (1m ago)
OUT
EOF
NP_SCRIPT=$JOBS
np_slurm_job_count
[ "$NP_JOB_COUNT" = "2" ] || fail "labeled job count $NP_JOB_COUNT, expected 2"
said=$(np_say_waiting_jobs 2>&1 || true)
printf '%s\n' "$said" | grep -q '  alice  launched  ping' || fail "the labeled list did not name alice: $said"
printf '%s\n' "$said" | grep -q '  bob  started  refine' || fail "the labeled list did not name bob: $said"
cat > "$JOBS" << 'EOF'
#!/bin/sh
printf '%s\n' 'No nextPYP jobs are running.'
EOF
NP_SCRIPT=$JOBS
np_slurm_job_count
[ "$NP_JOB_COUNT" = "0" ] || fail "an empty job list counted $NP_JOB_COUNT"
prev=$(echo "$NP_CONTAINERS"/pyp-unknown-*.sif)
[ -f "$prev" ] || fail "no previous container to prune"
cat > "$JOBS" << 'EOF'
#!/bin/sh
exit 0
EOF
NP_SCRIPT=$JOBS np_prune --when-idle
[ ! -f "$prev" ] || fail "idle prune left $prev"
unset NP_SCRIPT

echo "16. release notes between the installed version and the target are shown, and a breaking note stops a non-interactive upgrade"
NOTES=$SCRATCH/releases.toml
cat > "$NOTES" << 'EOF'
[[release]]
version = "1.0.0"
summary = "Already installed"
breaking = false

[[release]]
version = "1.1.0"
summary = "Needs a manual step"
breaking = true
before_upgrade = "Read the upgrade page"

[[release]]
version = "1.2.0"
summary = "The target"
breaking = false

[[release]]
version = "9.0.0"
summary = "Too new"
breaking = true
EOF
printf 'version = "1.0.0"\n' > "$(np_installed_file)"
out=$(PYP_DIST=$SCRATCH PYP_YES=1 np_show_release_notes "1.2.0")
printf '%s\n' "$out" | grep -q "Needs a manual step" || fail "missing 1.1.0 note: $out"
printf '%s\n' "$out" | grep -q "The target" || fail "missing 1.2.0 note: $out"
printf '%s\n' "$out" | grep -q "Already installed" && fail "showed the installed version"
printf '%s\n' "$out" | grep -q "Too new" && fail "showed a version above the target"
printf '%s\n' "$out" | grep -q "Breaking change" || fail "breaking flag not shown"
set +e
( PYP_DIST=$SCRATCH np_show_release_notes "1.2.0" </dev/null )
rc=$?
set -e
[ "$rc" = 8 ] || fail "breaking note exit $rc, expected 8"
rm -f "$SCRATCH/releases.toml"
out=$(np_show_release_notes "1.2.0")
printf '%s\n' "$out" | grep -q "No release notes" || fail "missing-file case: $out"

echo "17. support-bundle redacts secrets and does not pack database backups"
CFG=$NP_SHARED_EXEC/config.toml
mkdir -p "$NP_SHARED_EXEC" "$NP_LOCAL/logs" "$NP_LOCAL/db.previous-keep"
printf 'sendmail = "lab@example.edu"\npassword = "hunter2"\nbinds = []\n' > "$CFG"
ln -sfn "$CFG" "$NP_HERE/config.toml"
printf 'hello log\n' > "$NP_LOCAL/logs/micromon"
printf 'rows\n' > "$NP_LOCAL/db.previous-keep/mongod.lock"
np_support_bundle > "$SCRATCH/bundle-out"
archive=$(echo "$NP_HERE"/support-*.tar.gz)
[ -f "$archive" ] || fail "no support archive"
tar -tzf "$archive" > "$SCRATCH/bundle-list"
grep -q 'bundle/config.toml' "$SCRATCH/bundle-list" || fail "config missing from bundle"
grep -q 'bundle/backups.txt' "$SCRATCH/bundle-list" || fail "backup list missing"
grep -q 'db.previous' "$SCRATCH/bundle-list" && fail "a database backup was packed"
tar -xOf "$archive" bundle/config.toml > "$SCRATCH/bundle-config"
grep -q 'hunter2' "$SCRATCH/bundle-config" && fail "password leaked"
grep -q 'lab@example.edu' "$SCRATCH/bundle-config" && fail "sendmail leaked"
grep -q '(redacted)' "$SCRATCH/bundle-config" || fail "redaction marker missing"
grep -q 'db.previous-keep' "$archive-list" 2>/dev/null || tar -xOf "$archive" bundle/backups.txt | grep -q 'db.previous-keep' || fail "backup was not listed"
grep -q 'not uploaded' "$SCRATCH/bundle-out" || fail "upload reminder missing"

echo "18. doctor --smoke runs both containers, and a GPU command when asked"
SMOKE_LOG=$SCRATCH/smoke.log
: > "$SMOKE_LOG"
SMOKE_BIN=$SCRATCH/smoke-bin
mkdir -p "$SMOKE_BIN"
cat > "$SMOKE_BIN/apptainer" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_APPTAINER_LOG"
if [ "$NP_SMOKE_FAIL" = 1 ]; then
	exit 1
fi
exit 0
EOF
chmod +x "$SMOKE_BIN/apptainer"
NP_APPTAINER="$SMOKE_BIN/apptainer" \
	NP_APPTAINER_LOG="$SMOKE_LOG" \
	NP_SMOKE_GPU=1 \
	np_smoke
grep -q "exec --no-home $NP_HERE/nextPYP.sif java -version" "$SMOKE_LOG" || fail "website smoke was not run: $(cat "$SMOKE_LOG")"
grep -q "exec --no-home --pwd /tmp $NP_CONTAINERS/pyp.sif pyp --version" "$SMOKE_LOG" || fail "compute smoke was not run: $(cat "$SMOKE_LOG")"
grep -q -- "--nv" "$SMOKE_LOG" || fail "GPU smoke was not run"
: > "$SMOKE_LOG"
set +e
NP_APPTAINER="$SMOKE_BIN/apptainer" \
	NP_APPTAINER_LOG="$SMOKE_LOG" \
	NP_SMOKE_FAIL=1 \
	np_smoke
rc=$?
set -e
[ "$rc" = 1 ] || fail "failed smoke exit $rc, expected 1"

echo "19. a private parent directory is allowed when the account can open the folder"
PRIV=$SCRATCH/private-parent
mkdir -p "$PRIV/shared"
chmod 700 "$PRIV"
np_can_reach "$(id -un)" "$PRIV/shared"
rc=$?
[ "$rc" = 0 ] || fail "owner could not open a folder under a mode 700 parent (rc $rc)"
set +e
out=$(np_can_reach "$(id -un)" "$PRIV/missing" 2>&1)
rc=$?
set -e
[ "$rc" = 1 ] || fail "missing folder rc $rc, expected 1"
printf '%s\n' "$out" | grep -q 'PYP_SKIP_PERMS_CHECK=true' || fail "the permission error did not name the skip: $out"
set +e
np_can_reach "not-a-real-account" "$PRIV/shared"
rc=$?
set -e
[ "$rc" = 2 ] || fail "unchecked account rc $rc, expected 2"

echo "19b. a skipped per-user reach check does not abort under set -e"
SHARECHK=$SCRATCH/check-shared-skip
mkdir -p "$SHARECHK/user-processors"
# Opaque file so the loop finds a different account that cannot be probed.
touch "$SHARECHK/user-processors/user-processor-not-a-real-account"
# Service account is this process: first check succeeds without sudo.
# The other account returns 2 (cannot check). That must not kill start.
set -e
np_check_shared "$SHARECHK" "$(id -un)" "$SHARECHK"
set +e
out=$(np_check_shared "$SHARECHK" "$(id -un)" "$SHARECHK" 2>&1)
set -e
printf '%s\n' "$out" | grep -q 'Cannot check whether not-a-real-account' \
	|| fail "skipped per-user check was silent: $out"

echo "20. nosuid options, a dead socket, and a second install directory"
np_opts_have_nosuid "rw,nosuid,nodev"
np_opts_have_nosuid "rw,relatime" && fail "relatime was treated as nosuid"
SOCKS=$SCRATCH/sock
mkdir -p "$SOCKS"
python3 -c 'import socket; s=socket.socket(socket.AF_UNIX); s.bind("'"$SOCKS"'/host-processor-999999")'
np_clean_stale_sockets "$SOCKS"
[ ! -S "$SOCKS/host-processor-999999" ] || fail "stale socket was kept"
OTHER=$SCRATCH/second-install
mkdir -p "$OTHER" "$SCRATCH/dist"
ln -sfn /opt/not-this-install "$SCRATCH/canon-link"
set +e
( cd "$OTHER" && NP_CANON_LINK="$SCRATCH/canon-link" PYP_DIST="$SCRATCH/dist" sh "$ROOT/install" )
rc=$?
set -e
[ "$rc" = 8 ] || fail "second install dir exit $rc, expected 8"

echo "21. install.env is parsed, and PYP_CREATE makes a missing storage folder"
cat > "$SCRATCH/install.env" << 'EOF'
PYP_WWW=https://example.test/pyp
PYP_BACKUP_DB_MAX_GB=7
# comment
EOF
saved_www=${PYP_WWW:-}
unset PYP_WWW PYP_BACKUP_DB_MAX_GB
NP_HERE_SAVE=$NP_HERE
NP_HERE=$SCRATCH
np_apply_install_env
[ "$PYP_WWW" = "https://example.test/pyp" ] || fail "install.env was not applied: $PYP_WWW"
[ "$PYP_BACKUP_DB_MAX_GB" = "7" ] || fail "max gb was not applied"
printf 'PYP_FETCH=background\n' >> "$SCRATCH/install.env"
unset PYP_FETCH
np_apply_install_env >"$SCRATCH/fetch-env.out" 2>&1
[ "$PYP_FETCH" = "background" ] || fail "PYP_FETCH in install.env was ignored"
grep -q 'unknown key' "$SCRATCH/fetch-env.out" && fail "a recorded install.env key was reported as unknown"
unset PYP_FETCH
printf 'touch /tmp/pwned\n' >> "$SCRATCH/install.env"
PYP_WWW=already
np_apply_install_env
[ "$PYP_WWW" = "already" ] || fail "a set variable was overwritten"
printf 'PYP_WWW=$(echo bad)\n' > "$SCRATCH/install.env"
unset PYP_WWW
np_apply_install_env
[ -z "${PYP_WWW:-}" ] || fail "shell syntax in install.env was applied: $PYP_WWW"
NP_HERE=$NP_HERE_SAVE
if [ -n "$saved_www" ]; then
	PYP_WWW=$saved_www
else
	unset PYP_WWW
fi
unset PYP_BACKUP_DB_MAX_GB
STORE=$SCRATCH/created-storage
INST=$SCRATCH/create-install
mkdir -p "$INST/local" "$SCRATCH/dist"
set +e
( cd "$INST" && PYP_CREATE=true PYP_STORAGE="$STORE" PYP_STORAGE_OK=true PYP_HERE_OK=true PYP_DIST="$SCRATCH/dist" sh "$ROOT/install" )
set -e
[ -d "$STORE" ] || fail "PYP_CREATE did not create $STORE"
[ -d "$STORE/local" ] || fail "PYP_CREATE did not create $STORE/local"
LOCKED=$SCRATCH/locked-parent
mkdir -p "$LOCKED"
chmod 555 "$LOCKED"
MISS=$LOCKED/storage
INST2=$SCRATCH/create-denied
mkdir -p "$INST2"
set +e
( cd "$INST2" && PYP_CREATE=true PYP_STORAGE="$MISS" PYP_STORAGE_OK=true PYP_HERE_OK=true \
	PYP_NONINTERACTIVE=1 PYP_DIST="$SCRATCH/dist" sh "$ROOT/install" >"$INST2.out" 2>&1 )
rc=$?
set -e
chmod 755 "$LOCKED"
[ "$rc" != 0 ] || fail "an unwritable storage parent was accepted"
grep -q "Could not create $MISS" "$INST2.out" || fail "a failed create was not explained: $(cat "$INST2.out")"
grep -q 'Permission denied' "$INST2.out" || fail "mkdir's reason was dropped: $(cat "$INST2.out")"
grep -q 're-run with PYP_CREATE=true' "$INST2.out" && fail "a failed create still asked for PYP_CREATE: $(cat "$INST2.out")"

echo "22. the checksum file is the download list, and a bad signature is refused when required"
exec 8>&-
NP_LOCK_HELD=0
kill -9 "${holder:-}" 2>/dev/null || true
MAN=$SCRATCH/manifest-dist
mkdir -p "$MAN/workflows"
printf 'web-man\n' > "$MAN/nextPYP.sif"
printf 'host-man\n' > "$MAN/host-processor"
printf 'user-man\n' > "$MAN/user-processor"
printf '#!/bin/sh\n' > "$MAN/nextpyp"
printf 'container-man\n' > "$MAN/pyp.sif"
printf 'extra workflow\n' > "$MAN/workflows/extra.toml"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-checksums.sh" "$MAN"
grep -q 'workflows/extra.toml' "$MAN/SHA256SUMS" || fail "checksum script omitted the extra file"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-checksums.sh" --check "$MAN" >"$MAN/check.out"
grep -q 'pyp.sif: OK' "$MAN/check.out" || fail "the release check did not accept pyp.sif: $(cat "$MAN/check.out")"
HASH_PROGRESS_MIN=0 sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-checksums.sh" --check "$MAN" >"$MAN/check-bar.out" 2>"$MAN/check-bar.err"
grep -q 'hashing pyp.sif' "$MAN/check-bar.err" || fail "a large file check did not show progress: $(cat "$MAN/check-bar.err")"
grep -q 'pyp.sif: OK' "$MAN/check-bar.out" || fail "the progress check did not finish pyp.sif"
bad=$SCRATCH/manifest-bad
mkdir -p "$bad"
printf 'hello\n' > "$bad/small"
printf '0000000000000000000000000000000000000000000000000000000000000000  small\n' > "$bad/SHA256SUMS"
set +e
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-checksums.sh" --check "$bad" >"$bad/out" 2>&1
rc=$?
set -e
[ "$rc" != 0 ] || fail "a bad checksum was accepted"
grep -q 'checksum mismatch for small' "$bad/out" || fail "a bad checksum was not named: $(cat "$bad/out")"
NP_LOCK_HELD=1 PYP_DIST=$MAN np_prefetch "3.0.0"
[ -f "$(np_staging_dir "3.0.0")/workflows/extra.toml" ] || fail "manifest file was not staged"
printf 'not a signature\n' > "$MAN/SHA256SUMS.asc"
GPG=$SCRATCH/gpg-fail
cat > "$GPG" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$GPG"
rm -rf "$(np_staging_dir "3.1.0")"
set +e
( NP_LOCK_HELD=1 PYP_DIST=$MAN NP_GPG=$GPG PYP_REQUIRE_SIGNATURE=true np_prefetch "3.1.0" )
rc=$?
set -e
[ "$rc" = 5 ] || fail "bad signature exit $rc, expected 5"

echo "23. doctor names the default trusted proxies for reverse-proxy login"
AUTH=$SCRATCH/auth-install
mkdir -p "$AUTH"
printf 'auth = "reverse-proxy"\n' > "$AUTH/config.toml"
out=$(NP_HERE=$AUTH np_doctor_auth)
printf '%s\n' "$out" | grep -q '127.0.0.1' || fail "doctor did not name the default trusted proxies"
printf '%s\n' "$out" | grep -q 'Not authenticated, access denied' || fail "doctor did not name the login failure for a missing trustedProxies entry"
printf 'auth = "reverse-proxy"\ntrustedProxies = [ "10.0.0.8" ]\n' > "$AUTH/config.toml"
out=$(NP_HERE=$AUTH np_warn_missing_trusted_proxies)
printf '%s\n' "$out" | grep -q 'Not authenticated' && fail "a listed proxy was reported as missing"
printf 'auth = "login"\n' > "$AUTH/config.toml"
out=$(NP_HERE=$AUTH np_warn_missing_trusted_proxies)
printf '%s\n' "$out" | grep -q 'trustedProxies' && fail "login mode was told to set trustedProxies"
printf 'auth = "reverse-proxy"\nwebhost = "http://next.example.edu/"\n' > "$AUTH/config.toml"
box=$(NP_HERE=$AUTH np_summary 1.0.0)
printf '%s\n' "$box" | grep -q 'trustedProxies: missing' || fail "the summary omitted a missing trustedProxies entry"
grep -q 'np_warn_missing_trusted_proxies' "$ROOT/install" || fail "install does not warn about a missing trustedProxies entry"

echo "24. root steps are printed as arguments, and root drops to the recorded owner"
STEPS=$SCRATCH/root-steps.out
PYP_ADMIN=alice PYP_ADMIN_GROUP=nextpypadm PYP_STORAGE="/tmp/nextpyp storage" \
	NP_HERE=$SCRATCH np_install_root_steps > "$STEPS"
grep -q 'useradd --system --user-group --shell /usr/sbin/nologin nextpyp' "$STEPS" || fail "root steps omitted useradd"
grep -q 'nextpyp\\ storage' "$STEPS" || fail "a path with a space was not kept as one argument"
grep -q 'chmod 2775' "$STEPS" || fail "admin group did not get a 2775 step"
grep -q 'systemctl enable nextPYP' "$STEPS" || fail "a root plan did not enable nextPYP"
off=$(PYP_USER_SERVICE=false NP_HERE=$SCRATCH np_install_root_steps)
printf '%s\n' "$off" | grep -q 'systemctl enable nextPYP' && fail "PYP_USER_SERVICE=false still enables nextPYP"
printf '%s\n' "$off" | grep -q '/lib/systemd/system/nextPYP.service' || fail "declining boot start skipped the unit file"
set +e
( PYP_STORAGE="$(printf '/tmp/bad\npath')" NP_HERE=$SCRATCH np_install_root_steps >/dev/null )
rc=$?
set -e
[ "$rc" = 2 ] || fail "control character in PYP_STORAGE exit $rc, expected 2"
MARK=$SCRATCH/root-ran
rm -f "$MARK"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Record that the step ran." touch "$MARK"
NP_EUID=0 np_root_run >/dev/null
[ -f "$MARK" ] || fail "a root step did not run"
printf 'owner = "alice"\n' > "$NP_HERE/installed.toml"
SUDOLOG=$SCRATCH/sudo-args
cat > "$SCRATCH/sudo-fake" << EOF
#!/bin/sh
printf '%s\n' "\$@" > "$SUDOLOG"
exit 0
EOF
chmod +x "$SCRATCH/sudo-fake"
set +e
( NP_EUID=0 NP_SUDO=$SCRATCH/sudo-fake np_reexec_as_owner upgrade 1.2.0 )
rc=$?
set -e
[ "$rc" = 0 ] || fail "drop to owner exit $rc"
grep -q '^-u$' "$SUDOLOG" || fail "drop did not pass -u"
grep -qx 'alice' "$SUDOLOG" || fail "drop did not use the recorded owner"
COPY=$SCRATCH/running-as-owner
printf 'echo ok\n' > "$COPY"
chmod 0600 "$COPY"
cat > "$SCRATCH/chown-copy" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_CHOWN_LOG"
EOF
chmod 0755 "$SCRATCH/chown-copy"
: > "$SCRATCH/chown-copy.log"
: > "$SUDOLOG"
set +e
( NP_EUID=0 NP_SUDO=$SCRATCH/sudo-fake NP_CHOWN=$SCRATCH/chown-copy \
	NP_CHOWN_LOG=$SCRATCH/chown-copy.log NP_EXEC_COPY_PATH=$COPY \
	np_reexec_as_owner upgrade 1.2.0 )
rc=$?
set -e
[ "$rc" = 0 ] || fail "drop with a running copy exited $rc"
grep -qx 'bash' "$SUDOLOG" || fail "the private running copy was executed directly"
grep -qx "NP_EXEC_COPY_PATH=$COPY" "$SUDOLOG" || fail "the drop did not keep the running copy"
grep -q -- "$COPY" "$SCRATCH/chown-copy.log" || fail "the running copy stayed owned by root"
grep -q 'setpriv --reuid' "$ROOT/lib/nextpyp-ops.sh" || fail "root still switches accounts with a second sudo"
set +e
( NP_EUID=0 PYP_ALLOW_ROOT_OWNER=true NP_SUDO=$SCRATCH/sudo-fake np_reexec_as_owner upgrade 1.2.0 )
rc=$?
set -e
[ "$rc" = 0 ] || fail "allow root owner returned $rc"
rm -f "$NP_HERE/installed.toml"
: > "$SUDOLOG"
set +e
( NP_EUID=0 NP_SUDO=$SCRATCH/sudo-fake np_reexec_as_owner upgrade 1.2.0 )
rc=$?
set -e
[ "$rc" = 8 ] || fail "root without an owner exit $rc, expected 8"
[ ! -s "$SUDOLOG" ] || fail "root without an owner still called sudo"
INST=$(mktemp -d)
( cd "$INST" && PYP_STORAGE="/tmp/nextpyp storage" "$ROOT/install" --print-root-steps > "$INST/steps" )
[ ! -f "$INST/installed.toml" ] || fail "print-root-steps wrote installed.toml"
grep -q 'useradd --system --user-group --shell /usr/sbin/nologin nextpyp' "$INST/steps" || fail "install --print-root-steps omitted useradd"
rm -rf "$INST"

echo "25. a root step that is already done is skipped"
SKIP=$SCRATCH/root-skip.out
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Create an account that already exists." false
np_root_when_missing true
NP_EUID=0 np_root_run > "$SKIP"
grep -q 'already done' "$SKIP" || fail "a satisfied step was not skipped"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
MARK=$SCRATCH/root-needed
rm -f "$MARK"
np_root_add "Create what is missing." touch "$MARK"
np_root_when_missing false
NP_EUID=0 np_root_run >/dev/null
[ -f "$MARK" ] || fail "an unsatisfied step did not run"
OWN=$SCRATCH/owned-dir
mkdir -p "$OWN"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Do not chown a folder that already matches." false
np_root_when_owned "$(id -un)" "$(id -gn)" "$OWN"
NP_EUID=0 np_root_run > "$SKIP"
grep -q 'already done' "$SKIP" || fail "an owned folder was not skipped"
PYP_ADMIN=alice PYP_STORAGE="$OWN" NP_HERE=$SCRATCH np_install_root_steps > "$SKIP"
grep -q 'if ! getent passwd nextpyp' "$SKIP" || fail "the printed script does not skip an existing account"
HOMEFIX=$SCRATCH/home-chown
mkdir -p "$HOMEFIX"
cat > "$HOMEFIX/getent" << 'EOF'
#!/bin/sh
if [ "$1" = passwd ]; then
	printf '%s\n' 'rapiduser:x:1000:1000:Rapid:/home/rapiduser:/bin/bash'
	exit 0
fi
exit 1
EOF
chmod 0755 "$HOMEFIX/getent"
NP_GETENT=$HOMEFIX/getent PYP_ADMIN=rapiduser PYP_ADMIN_GROUP=rapiduser \
	PYP_STORAGE=/home/rapiduser NP_HERE=/home/rapiduser \
	np_install_root_steps > "$HOMEFIX/steps"
grep -q 'chown rapiduser:rapiduser -- /home/rapiduser' "$HOMEFIX/steps" && fail "the home directory was given to the administrator: $(cat "$HOMEFIX/steps")"
grep -q 'chmod 2775 -- /home/rapiduser' "$HOMEFIX/steps" && fail "the home directory mode was changed: $(cat "$HOMEFIX/steps")"
grep -q '/home/rapiduser is an account home directory' "$HOMEFIX/steps" || fail "a skipped home was not explained: $(cat "$HOMEFIX/steps")"
NP_GETENT=$HOMEFIX/getent PYP_ADMIN=rapiduser PYP_ADMIN_GROUP=rapiduser \
	PYP_STORAGE=/home/rapiduser/test NP_HERE=/opt/nextpyp \
	np_install_root_steps > "$HOMEFIX/inside"
grep -q 'chown rapiduser:rapiduser -- /home/rapiduser/test' "$HOMEFIX/inside" || fail "storage inside a home was not given to the administrator"
grep -q 'chown rapiduser:rapiduser -- /opt/nextpyp' "$HOMEFIX/inside" || fail "the install directory was not given to the administrator"

echo "26. sudo is refreshed during a long upgrade, and a missing ticket stops it first"
SUDOL=$SCRATCH/sudo-keep.log
: > "$SUDOL"
cat > "$SCRATCH/sudo-keep" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$SUDOL"
exit 0
EOF
chmod +x "$SCRATCH/sudo-keep"
NP_SUDO=$SCRATCH/sudo-keep NP_SUDO_KEEPALIVE_SEC=1 np_sudo_keepalive_start
sleep 2
np_sudo_keepalive_stop
ticks=$(grep -c -- '-n -v' "$SUDOL" || true)
[ "$ticks" -ge 2 ] || fail "sudo was refreshed $ticks times, expected at least 2"
cat > "$SCRATCH/sudo-deny" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$SCRATCH/sudo-deny"
set +e
( NP_SUDO=$SCRATCH/sudo-deny np_sudo_keepalive_start )
rc=$?
set -e
[ "$rc" = 3 ] || fail "missing sudo ticket exit $rc, expected 3"

echo "27. a root_squash export is reported before mkdir"
SQUASH=$SCRATCH/squash-out
set +e
(
	NP_EUID=0
	NP_STAT_OWNER=nobody
	NP_HERE=$SCRATCH
	np_root_reset
	np_root_add "Create storage." mkdir -p -- "$SCRATCH/squashed"
	np_root_run
) > "$SQUASH" 2>&1
rc=$?
set -e
[ "$rc" = 3 ] || fail "root_squash exit $rc, expected 3"
[ ! -d "$SCRATCH/squashed" ] || fail "mkdir ran on a squashed filesystem"
grep -q 'no_root_squash' "$SQUASH" || fail "the message did not tell the storage administrator what to change"
set +e
( NP_EUID=0 NP_STAT_OWNER=nfsnobody np_root_squash_probe "$SCRATCH" >/dev/null )
rc=$?
set -e
[ "$rc" = 3 ] || fail "nfsnobody exit $rc, expected 3"
NP_EUID=0 NP_STAT_OWNER="$(id -un)" np_root_squash_probe "$SCRATCH"

echo "28. account and folder steps run before the download"
EARLY=$SCRATCH/early-ran
LATE=$SCRATCH/late-ran
rm -f "$EARLY" "$LATE"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Do this before the download." touch "$EARLY"
np_root_phase early
np_root_add "Do this after the download." touch "$LATE"
NP_EUID=0 np_root_run early
[ -f "$EARLY" ] || fail "the early step did not run"
[ ! -f "$LATE" ] || fail "a step that needs the download ran early"
STORE=$SCRATCH/early-storage
rm -rf "$STORE"
NP_EUID=0 PYP_USER="$(id -un)" PYP_STORAGE="$STORE" NP_HERE=$SCRATCH np_run_early_root_steps
[ -d "$STORE" ] || fail "storage was not created before the download"
EARLYLOG=$SCRATCH/early-sudo.log
: > "$EARLYLOG"
cat > "$SCRATCH/sudo-early" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$EARLYLOG"
exit 0
EOF
chmod +x "$SCRATCH/sudo-early"
PYP_USER="$(id -un)" NP_SUDO=$SCRATCH/sudo-early NP_HERE=$SCRATCH np_run_early_root_steps
[ ! -s "$EARLYLOG" ] || fail "sudo was used when the account already existed"

echo "29. dry-run prints the plan and changes nothing"
DRY=$(mktemp -d)
before=$(find "$DRY" -print | sort)
( cd "$DRY" && PYP_STORAGE="/tmp/nextpyp storage" "$ROOT/install" --dry-run > "$SCRATCH/dry-install.out" )
after=$(find "$DRY" -print | sort)
[ "$before" = "$after" ] || fail "install --dry-run changed $DRY"
grep -q 'Nothing was changed' "$SCRATCH/dry-install.out" || fail "install dry-run did not say nothing changed"
grep -q 'useradd --system --user-group --shell /usr/sbin/nologin nextpyp' "$SCRATCH/dry-install.out" || fail "install dry-run omitted the account step"
grep -q 'Before the download' "$SCRATCH/dry-install.out" || fail "install dry-run did not mark the early steps"
rm -rf "$DRY"
UP=$SCRATCH/dry-upgrade
mkdir -p "$UP"
printf 'version = "1.0.0"\nowner = "alice"\n' > "$UP/installed.toml"
before=$(sha256sum "$UP/installed.toml")
NP_EXEC_COPY=1 NP_HERE=$UP "$ROOT/nextpyp" upgrade 1.2.0 --dry-run > "$SCRATCH/dry-upgrade.out"
after=$(sha256sum "$UP/installed.toml")
[ "$before" = "$after" ] || fail "upgrade --dry-run changed installed.toml"
[ ! -d "$UP/.staging" ] || fail "upgrade --dry-run created a staging directory"
grep -q 'target: 1.2.0' "$SCRATCH/dry-upgrade.out" || fail "upgrade dry-run did not name the target"
grep -q 'Nothing was changed' "$SCRATCH/dry-upgrade.out" || fail "upgrade dry-run did not say nothing changed"

echo "30. a proxy password is not world-readable and is redacted in output"
ENVF=$SCRATCH/proxy-install.env
printf 'PYP_USER=nextpyp\n' > "$ENVF"
https_proxy='https://alice:s3cret@proxy.example:8080' np_install_env_add_proxies "$ENVF"
mode=$(stat -c '%a' "$ENVF")
[ "$mode" = "640" ] || fail "install.env mode is $mode, expected 640"
grep -q 'alice:s3cret' "$ENVF" || fail "the password was removed from install.env"
plain=$(printf 'fetch https://alice:s3cret@proxy.example:8080/file\n' | np_redact_proxy)
printf '%s' "$plain" | grep -q 's3cret' && fail "the transcript still shows the proxy password"
printf '%s' "$plain" | grep -q '(redacted)@proxy.example:8080' || fail "the proxy host was not kept: $plain"
OPEN=$SCRATCH/proxy-open.env
printf 'https_proxy=http://proxy.example:8080\n' > "$OPEN"
mode=$(np_install_env_apply_mode "$OPEN")
[ "$mode" = "0644" ] || fail "a proxy without a password got mode $mode"
mkdir -p "$SCRATCH/proxy-home"
printf 'PYP_USER=nextpyp\nhttps_proxy=https://alice:s3cret@proxy.example:8080\n' > "$SCRATCH/proxy-home/install.env"
chmod 0640 "$SCRATCH/proxy-home/install.env"
unset https_proxy
NP_HERE=$SCRATCH/proxy-home np_apply_install_env
[ "${https_proxy:-}" = "https://alice:s3cret@proxy.example:8080" ] || fail "https_proxy was not read back"
unset https_proxy

echo "31. the service is not started when nextpyp check fails"
STARTLOG=$SCRATCH/start-systemctl.log
: > "$STARTLOG"
cat > "$SCRATCH/systemctl-rec" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$STARTLOG"
case "\$*" in
	"is-active --quiet "*) exit 1 ;;
	*) exit 0 ;;
esac
EOF
chmod +x "$SCRATCH/systemctl-rec"
cat > "$SCRATCH/nextpyp-bad" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$SCRATCH/nextpyp-bad"
set +e
( NP_SYSTEMCTL=$SCRATCH/systemctl-rec np_install_start_service nextPYP "$SCRATCH/nextpyp-bad" )
rc=$?
set -e
[ "$rc" = 3 ] || fail "failed check exit $rc, expected 3"
[ ! -s "$STARTLOG" ] || fail "systemctl start ran after a failed check"
cat > "$SCRATCH/nextpyp-ok" << 'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$SCRATCH/nextpyp-ok"
NP_SYSTEMCTL=$SCRATCH/systemctl-rec np_install_start_service nextPYP "$SCRATCH/nextpyp-ok"
grep -qx 'start nextPYP' "$STARTLOG" || fail "systemctl start did not run after a passing check"
if grep -qx 'restart nextPYP' "$STARTLOG"; then
	fail "systemctl restart ran for an inactive unit: $(cat "$STARTLOG")"
fi

echo "31a. an already-running unit is restarted so new program files load"
: > "$STARTLOG"
cat > "$SCRATCH/systemctl-active" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$STARTLOG"
case "\$*" in
	"is-active --quiet nextPYP") exit 0 ;;
	"restart nextPYP") exit 0 ;;
	"start nextPYP") exit 0 ;;
	*) exit 0 ;;
esac
EOF
chmod +x "$SCRATCH/systemctl-active"
out=$(NP_SYSTEMCTL=$SCRATCH/systemctl-active np_install_start_service nextPYP "$SCRATCH/nextpyp-ok")
printf '%s\n' "$out" | grep -q 'Restarting nextPYP so it loads the new program files.' \
	|| fail "an active unit was not described as restarting: $out"
grep -qx 'restart nextPYP' "$STARTLOG" || fail "systemctl restart did not run for an active unit: $(cat "$STARTLOG")"
if grep -qx 'start nextPYP' "$STARTLOG"; then
	fail "systemctl start ran for an already-active unit: $(cat "$STARTLOG")"
fi

echo "31b. a root install shows the startup countdown in this terminal"
ROOTWAIT=$SCRATCH/root-wait
mkdir -p "$ROOTWAIT"
printf 'port = "8080"\nwebhost = "http://127.0.0.1:8080"\nauth = "login"\nhost = "127.0.0.1"\n' > "$ROOTWAIT/config.toml"
cat > "$SCRATCH/health-root-ok" << 'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$SCRATCH/health-root-ok"
out=$(NP_HERE=$ROOTWAIT NP_INSTALL_WAIT=1 NP_SYSTEMCTL=$SCRATCH/systemctl-rec NP_HEALTH_FETCH=$SCRATCH/health-root-ok NP_HEALTH_MAX=2 \
	np_install_start_service nextPYP "$SCRATCH/nextpyp-ok")
printf '%s\n' "$out" | grep -q 'Website is answering' || fail "a root install did not say the website is answering"
printf '%s\n' "$out" | grep -q 'Open: http://127.0.0.1:8080' || fail "a root install did not say where to open the website"
printf '%s\n' "$out" | grep -q 'first page creates the administrator' || fail "a root install did not name the first page"
grep -q 'sudo systemctl stop nextPYP' "$ROOT/install" || fail "a root install does not say sudo systemctl stop nextPYP"
grep -q 'sudo systemctl disable nextPYP' "$ROOT/install" || fail "a root install does not say sudo systemctl disable nextPYP"
grep -q 'PYP_USER_SERVICE:-true' "$ROOT/install" || fail "a root install always enables the service"
grep -q 'Start nextPYP now and at boot?' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not ask a root install about starting at boot"
grep -q 'NP_OSCAPS' "$ROOT/install" || fail "the summary is not told this is a root install"

echo "32. reverse-proxy login binds loopback unless a proxy is named"
host=$(PYP_AUTH=reverse-proxy PYP_HOST=0.0.0.0 np_resolve_web_host | tail -n 1)
[ "$host" = "127.0.0.1" ] || fail "default reverse-proxy bind is $host, expected 127.0.0.1"
host=$(PYP_AUTH=reverse-proxy PYP_HOST=0.0.0.0 PYP_TRUSTED_PROXIES=10.1.2.0/24 np_resolve_web_host | tail -n 1)
[ "$host" = "0.0.0.0" ] || fail "named proxy bind is $host, expected 0.0.0.0"
host=$(PYP_AUTH=login PYP_HOST=0.0.0.0 np_resolve_web_host | tail -n 1)
[ "$host" = "0.0.0.0" ] || fail "login auth bind is $host, expected 0.0.0.0"
set +e
( PYP_AUTH=reverse-proxy PYP_REMOTE=true np_resolve_web_host >/dev/null )
rc=$?
set -e
[ "$rc" = 8 ] || fail "remote reverse-proxy exit $rc, expected 8"
host=$(PYP_AUTH=reverse-proxy PYP_REMOTE=true PYP_HOST=10.1.2.5 PYP_TRUSTED_PROXIES=10.1.2.5 np_resolve_web_host | tail -n 1)
[ "$host" = "10.1.2.5" ] || fail "remote bind with a named proxy is $host"
BIND=$SCRATCH/bind-install
mkdir -p "$BIND"
printf 'auth = "reverse-proxy"\nhost = "0.0.0.0"\nport = 8080\n' > "$BIND/config.toml"
NP_HERE=$BIND np_doctor_auth | grep -q 'curl -sS -H "X-userid: test"' || fail "doctor did not print the header probe"

echo "33. a root step re-hashes a file before copying it into place"
REHASH=$SCRATCH/rehash-src
mkdir -p "$REHASH"
printf 'good-bytes\n' > "$REHASH/nextpyp"
hash=$(sha256sum "$REHASH/nextpyp" | awk '{print $1}')
printf '%s  nextpyp\n' "$hash" > "$SCRATCH/SHA256SUMS"
printf 'tampered\n' > "$REHASH/nextpyp"
BIN=$SCRATCH/rehash-bin
mkdir -p "$BIN"
cat > "$BIN/cp" << EOF
#!/bin/sh
touch "$SCRATCH/cp-ran"
exit 0
EOF
chmod +x "$BIN/cp"
rm -f "$SCRATCH/cp-ran"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Install the command." cp "$REHASH/nextpyp" /usr/bin/nextpyp
set +e
( PATH="$BIN:$PATH" NP_EUID=0 NP_SUMS=$SCRATCH/SHA256SUMS np_root_run )
rc=$?
set -e
[ "$rc" = 5 ] || fail "tampered file exit $rc, expected 5"
[ ! -f "$SCRATCH/cp-ran" ] || fail "the copy ran after a bad re-hash"
printf 'good-bytes\n' > "$REHASH/nextpyp"
NP_EUID=0 NP_HERE=$SCRATCH np_root_reset
np_root_add "Install the command." cp "$REHASH/nextpyp" /usr/bin/nextpyp
PATH="$BIN:$PATH" NP_EUID=0 NP_SUMS=$SCRATCH/SHA256SUMS np_root_run >/dev/null
[ -f "$SCRATCH/cp-ran" ] || fail "a matching file was not copied"

echo "34. a permission probe uses an absolute program and an empty environment"
PROBELOG=$SCRATCH/probe-sudo.log
: > "$PROBELOG"
cat > "$SCRATCH/sudo-probe" << EOF
#!/bin/sh
printf '%s\n' "\$@" >> "$PROBELOG"
printf '\n' >> "$PROBELOG"
exit 0
EOF
chmod +x "$SCRATCH/sudo-probe"
NP_EUID=0 NP_SUDO=$SCRATCH/sudo-probe np_can_reach alice "$SCRATCH"
grep -qx -- '-n' "$PROBELOG" || fail "probe did not pass -n"
grep -qx -- '-u' "$PROBELOG" || fail "probe did not pass -u"
grep -qx -- 'alice' "$PROBELOG" || fail "the account was not its own argument"
grep -qx -- '-i' "$PROBELOG" || fail "probe did not clear the environment"
grep -q '/test$' "$PROBELOG" || fail "probe did not use an absolute test"
grep -qx -- '-e' "$PROBELOG" || fail "the path test was not its own argument"
grep -qx -- "$SCRATCH" "$PROBELOG" || fail "the path was not its own argument"
: > "$PROBELOG"
set +e
np_can_reach 'alice;rm' "$SCRATCH"
rc=$?
set -e
[ "$rc" = 2 ] || fail "bad account name exit $rc, expected 2"
[ ! -s "$PROBELOG" ] || fail "a bad account name was passed to sudo"

echo "35. a hardlink is used only when asked, and only for a file the admin owns"
ADOPT=$SCRATCH/adopt
mkdir -p "$ADOPT"
printf 'container-bytes\n' > "$ADOPT/src"
NP_HERE=$ADOPT np_adopt_file "$ADOPT/src" "$ADOPT/copied"
[ "$(stat -c '%i' "$ADOPT/src")" != "$(stat -c '%i' "$ADOPT/copied")" ] || fail "the default adoption linked the file"
PYP_ADOPT_HARDLINK=true PYP_ADMIN="$(id -un)" NP_HERE=$ADOPT np_adopt_file "$ADOPT/src" "$ADOPT/linked"
[ "$(stat -c '%i' "$ADOPT/src")" = "$(stat -c '%i' "$ADOPT/linked")" ] || fail "an owned file was not linked"
PYP_ADOPT_HARDLINK=true PYP_ADMIN=not-the-owner NP_HERE=$ADOPT np_adopt_file "$ADOPT/src" "$ADOPT/refused"
[ "$(stat -c '%i' "$ADOPT/src")" != "$(stat -c '%i' "$ADOPT/refused")" ] || fail "a file owned by someone else was linked"
set +e
( PYP_ADOPT_HARDLINK=true PYP_ADMIN="$(id -un)" NP_ADOPT_HASH=0000000000000000000000000000000000000000000000000000000000000000 NP_HERE=$ADOPT np_adopt_file "$ADOPT/src" "$ADOPT/bad-link" )
rc=$?
set -e
[ "$rc" = 5 ] || fail "bad checksum after link exit $rc, expected 5"
[ ! -e "$ADOPT/bad-link" ] || fail "a link that failed its checksum was kept"

echo "36. a file already on disk is not downloaded again when its checksum matches"
LIVE=$SCRATCH/live-match
DIST=$SCRATCH/live-dist
mkdir -p "$LIVE" "$DIST"
printf 'same-bytes\n' > "$LIVE/nextPYP.sif"
hash=$(sha256sum "$LIVE/nextPYP.sif" | awk '{print $1}')
printf '%s  nextPYP.sif\n' "$hash" > "$DIST/SHA256SUMS"
NP_LOCK_HELD=1 NP_HERE=$LIVE NP_CONTAINERS=$LIVE/containers PYP_DIST=$DIST np_prefetch "4.0.0"
cmp -s "$LIVE/nextPYP.sif" "$LIVE/.staging/4.0.0/nextPYP.sif" || fail "the matching file was not reused"
printf 'different-bytes\n' > "$LIVE/nextPYP.sif"
set +e
( NP_LOCK_HELD=1 NP_HERE=$LIVE NP_CONTAINERS=$LIVE/containers PYP_DIST=$DIST np_prefetch "4.1.0" )
rc=$?
set -e
[ "$rc" = 4 ] || fail "a changed file was reused, exit $rc"

echo "37. a fresh install publishes a staging tree and does not replace an existing file"
TREE=$SCRATCH/stage-tree
EXEC=$TREE/sharedExec
mkdir -p "$TREE/.staging/testing/lib" "$TREE/.staging/testing/workflows" "$EXEC/containers/.staging/testing"
printf 'web-new\n' > "$TREE/.staging/testing/nextPYP.sif"
printf 'web-old\n' > "$TREE/host-processor"
printf 'host-new\n' > "$TREE/.staging/testing/host-processor"
printf 'container-new\n' > "$EXEC/containers/.staging/testing/pyp.sif"
printf 'proxy-new\n' > "$TREE/.staging/testing/reverse-proxy.sif"
[ ! -f "$TREE/nextPYP.sif" ] || fail "the live website container existed before publish"
np_install_publish_tree "$TREE" testing "$EXEC"
assert_eq "$(cat "$TREE/nextPYP.sif")" "web-new"
assert_eq "$(cat "$TREE/host-processor")" "web-old"
assert_eq "$(cat "$TREE/.staging/testing/host-processor")" "host-new"
assert_eq "$(readlink "$EXEC/containers/pyp.sif")" "pyp-testing.sif"
assert_eq "$(cat "$EXEC/containers/pyp-testing.sif")" "container-new"
assert_eq "$(cat "$TREE/reverse-proxy.sif")" "proxy-new"
[ ! -f "$TREE/.staging/testing/reverse-proxy.sif" ] || fail "reverse-proxy.sif stayed in staging"

echo "38. PYP_KEEP_PREVIOUS=false removes the previous version when nothing is running"
KEEP=$SCRATCH/keep-prev
mkdir -p "$KEEP/previous/1.0.0" "$KEEP/containers"
printf 'old-container\n' > "$KEEP/containers/pyp-1.0.0.sif"
printf 'old-web\n' > "$KEEP/previous/1.0.0/nextPYP.sif"
NP_HERE=$KEEP NP_CONTAINERS=$KEEP/containers NP_SCRIPT=/bin/true PYP_KEEP_PREVIOUS=false np_drop_unkept_previous "1.0.0"
[ ! -e "$KEEP/containers/pyp-1.0.0.sif" ] || fail "the previous container was kept while idle"
[ ! -e "$KEEP/previous/1.0.0" ] || fail "previous/1.0.0 was kept while idle"
mkdir -p "$KEEP/previous/1.0.0" "$KEEP/containers"
printf 'old-container\n' > "$KEEP/containers/pyp-1.0.0.sif"
mkdir -p "$SCRATCH/empty-path"
NP_HERE=$KEEP NP_CONTAINERS=$KEEP/containers NP_SCRIPT=/bin/false PATH="$SCRATCH/empty-path" PYP_KEEP_PREVIOUS=false np_drop_unkept_previous "1.0.0"
[ -f "$KEEP/containers/pyp-1.0.0.sif" ] || fail "the previous container was removed when jobs were unknown"

echo "39. a long checksum prints a heartbeat"
SLOW=$SCRATCH/slow-hash
cat > "$SLOW" << 'EOF'
#!/bin/sh
sleep 2
printf 'abc123  %s\n' "$1"
EOF
chmod +x "$SLOW"
BEAT=$SCRATCH/hash-beat
printf 'x\n' > "$SCRATCH/to-hash"
hash=$(NP_HERE=$SCRATCH NP_HEARTBEAT_SEC=1 NP_SHA256_CMD=$SLOW np_sha256_file "$SCRATCH/to-hash" 2>"$BEAT")
[ "$hash" = "abc123" ] || fail "heartbeat hash was $hash"
grep -q 'hashing to-hash' "$BEAT" || fail "no heartbeat was printed"
grep -F -q '[' "$BEAT" || fail "the checksum had no progress bar: $(cat "$BEAT")"
LINKDIR=$SCRATCH/hash-link
mkdir -p "$LINKDIR/bin"
truncate -s 80M "$LINKDIR/pyp-test.sif"
ln -s pyp-test.sif "$LINKDIR/pyp.sif"
cat > "$LINKDIR/bin/sha256sum" << 'EOF'
#!/bin/sh
printf 'def456  %s\n' "$1"
EOF
chmod +x "$LINKDIR/bin/sha256sum"
LINKBEAT=$SCRATCH/hash-link.err
hash=$(PATH="$LINKDIR/bin:$PATH" NP_HERE=$SCRATCH NP_HEARTBEAT_SEC=1 np_sha256_file "$LINKDIR/pyp.sif" 2>"$LINKBEAT")
[ "$hash" = "def456" ] || fail "symlink hash was $hash"
grep -q 'hashing pyp.sif' "$LINKBEAT" || fail "a container symlink was checksummed with no progress: $(cat "$LINKBEAT")"
POS=$SCRATCH/hash-pos
mkdir -p "$POS"
dd if=/dev/zero of="$POS/blob" bs=1M count=8 status=none >/dev/null
bash -c 'exec 3<"$1"; dd bs=1M count=4 <&3 >/dev/null 2>&1; sleep 30' _ "$POS/blob" &
pospid=$!
sleep 0.3
got=$(np_hash_cursor "$pospid" "$POS/blob")
kill "$pospid" 2>/dev/null || true
wait "$pospid" 2>/dev/null || true
case "$got" in
	'' | *[!0-9]*) fail "the checksum position was '$got'" ;;
esac
[ "$got" -ge 4000000 ] || fail "the checksum position stayed at $got"
quick=$(np_sha256_file "$SCRATCH/to-hash")
[ -n "$quick" ] || fail "a fast hash returned nothing"

echo "40. the release script appends a note the upgrade can show"
NOTES=$SCRATCH/rel-dist
mkdir -p "$NOTES" "$SCRATCH/rel-empty" "$SCRATCH/bundle-1.2.0"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-notes.sh" "$NOTES/releases.toml" \
	--version 1.1.0 --summary "Earlier"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-notes.sh" "$NOTES/releases.toml" \
	--version 1.2.0 --summary "The target" --breaking --before "Read the page" \
	--bundle-dir "$SCRATCH/bundle-1.2.0"
grep -q 'version = "1.2.0"' "$SCRATCH/bundle-1.2.0/releases.toml" || fail "the version directory did not get its own note"
set +e
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-notes.sh" "$NOTES/releases.toml" --version 1.2.0 --summary "Again" >/dev/null
rc=$?
set -e
[ "$rc" = 2 ] || fail "a duplicate version exit $rc, expected 2"
shown=$(PYP_YES=1 PYP_DIST=$NOTES NP_HERE=$SCRATCH/rel-empty np_show_release_notes 1.2.0)
printf '%s\n' "$shown" | grep -q 'Release 1.2.0: The target' || fail "the upgrade did not show the appended note"
printf '%s\n' "$shown" | grep -q 'Breaking change' || fail "the breaking flag was not shown"
printf '%s\n' "$shown" | grep -q 'Release 1.1.0' && fail "a note outside the window was shown"

echo "41. a successful run ends with a summary"
SUM=$SCRATCH/summary
mkdir -p "$SUM"
printf 'version = "1.2.0"\nmode = "script"\n' > "$SUM/installed.toml"
printf 'webhost = "http://127.0.0.1:8080"\n' > "$SUM/config.toml"
box=$(NP_HERE=$SUM NP_LOCAL=$SUM/local NP_SHARED=$SUM/shared NP_SHARED_EXEC=$SUM/exec \
	NP_CONTAINERS=$SUM/missing-containers NP_TRANSCRIPT=$SUM/logs/upgrade.log \
	np_summary 1.2.0)
printf '%s\n' "$box" | grep -q 'nextPYP 1.2.0 is installed.' || fail "summary omitted the version"
printf '%s\n' "$box" | grep -q 'mode: script' || fail "summary omitted the mode"
printf '%s\n' "$box" | grep -q 'url: http://127.0.0.1:8080' || fail "summary omitted the url"
printf '%s\n' "$box" | grep -q "start: \"$SUM/nextpyp\" start" || fail "summary omitted how to start"
printf '%s\n' "$box" | grep -q "stop: \"$SUM/nextpyp\" stop" || fail "summary omitted how to stop"
printf '%s\n' "$box" | grep -q "restart: \"$SUM/nextpyp\" restart" || fail "summary omitted how to restart"
rootbox=$(NP_OSCAPS=root NP_HERE=$SUM NP_LOCAL=$SUM/local NP_SHARED=$SUM/shared NP_SHARED_EXEC=$SUM/exec \
	np_summary 1.2.0)
printf '%s\n' "$rootbox" | grep -q 'start: sudo systemctl start nextPYP' || fail "a root summary did not use sudo systemctl start nextPYP"
printf '%s\n' "$rootbox" | grep -q 'stop: sudo systemctl stop nextPYP' || fail "a root summary did not use sudo systemctl stop nextPYP"
printf '%s\n' "$rootbox" | grep -q 'disable: sudo systemctl disable nextPYP' || fail "a root summary did not use sudo systemctl disable nextPYP"
printf '%s\n' "$rootbox" | grep -q 'restart: sudo systemctl restart nextPYP' || fail "a root summary did not use sudo systemctl restart nextPYP"
printf '%s\n' "$rootbox" | grep -q "uninstall: sudo \"$SUM/uninstall\"" || fail "a root summary did not show the uninstall command"
printf '%s\n' "$rootbox" | grep -q 'rollback: sudo nextpyp rollback' || fail "a root summary did not show rollback"
printf '%s\n' "$rootbox" | grep -q -- '--accept-migrated-db' && fail "a normal summary named --accept-migrated-db"
printf '%s\n' "$box" | grep -q "rollback: \"$SUM/nextpyp\" rollback" || fail "a regular-account summary did not show rollback"
replacebox=$(NP_FORCE=1 NP_OSCAPS=root NP_HERE=$SUM np_summary 1.2.0)
printf '%s\n' "$replacebox" | grep -q 'rollback: sudo nextpyp rollback --accept-migrated-db' || fail "a replace summary did not name --accept-migrated-db"
grep -q 'sudo nextpyp rollback --accept-migrated-db' "$ROOT/install" || fail "a root install does not name rollback --accept-migrated-db"
offbox=$(NP_OSCAPS=root PYP_USER_SERVICE=false NP_HERE=$SUM NP_LOCAL=$SUM/local NP_SHARED=$SUM/shared NP_SHARED_EXEC=$SUM/exec \
	np_summary 1.2.0)
printf '%s\n' "$offbox" | grep -q 'enable: sudo systemctl enable --now nextPYP' || fail "a stopped root summary did not show systemctl enable --now nextPYP"
printf '%s\n' "$offbox" | grep -q 'disable: sudo systemctl disable nextPYP' || fail "a stopped root summary did not show systemctl disable nextPYP"
printf '%s\n' "$box" | grep -q 'systemctl' && fail "a regular-account summary used systemctl"
printf '%s\n' "$rootbox" | grep -q 'nextPYP-rprox' && fail "a root summary named the reverse proxy when no domain was set"
proxybox=$(NP_OSCAPS=root PYP_DOMAIN=next.example.edu NP_HERE=$SUM NP_LOCAL=$SUM/local NP_SHARED=$SUM/shared NP_SHARED_EXEC=$SUM/exec \
	np_summary 1.2.0)
printf '%s\n' "$proxybox" | grep -q 'proxy start: sudo systemctl start nextPYP-rprox' || fail "a proxy summary omitted start"
printf '%s\n' "$proxybox" | grep -q 'proxy stop: sudo systemctl stop nextPYP-rprox' || fail "a proxy summary omitted stop"
printf '%s\n' "$proxybox" | grep -q 'proxy status: sudo systemctl status nextPYP-rprox' || fail "a proxy summary omitted status"
printf '%s\n' "$proxybox" | grep -q 'proxy enable: sudo systemctl enable nextPYP-rprox' || fail "a proxy summary omitted enable"
printf '%s\n' "$proxybox" | grep -q 'proxy disable: sudo systemctl disable nextPYP-rprox' || fail "a proxy summary omitted disable"
rprox_lines=$(np_say_rprox_commands)
printf '%s\n' "$rprox_lines" | grep -q 'sudo systemctl status nextPYP-rprox' || fail "the reverse proxy command list omitted status"
grep -q 'np_say_rprox_commands' "$ROOT/lib/nextpyp-phase2.sh" || fail "a root install does not print the reverse proxy commands"
grep -q 'sudo systemctl status nextPYP-rprox' "$ROOT/install-rprox" || fail "install-rprox does not print the reverse proxy commands"
grep -q 'nextPYP reverse proxy is installed.' "$ROOT/install-rprox" || fail "install-rprox does not put the reverse proxy commands in the summary box"
printf '%s\n' "$box" | grep -q "transcript: $SUM/logs/upgrade.log" || fail "summary omitted the transcript"
printf '%s\n' "$box" | grep -q 'pending: the compute container is not installed yet' || fail "summary omitted the pending container"

echo "42. --json records the outcome and the phase times"
JSONDIR=$SCRATCH/json-run
mkdir -p "$JSONDIR"
NP_PHASE_ROWS=""
NP_HERE=$JSONDIR NP_JSON=1 np_phase_begin "download"
NP_HERE=$JSONDIR NP_JSON=1 np_phase_end
NP_HERE=$JSONDIR NP_LOCAL=$JSONDIR/local NP_JSON=1 NP_JSON_CMD=upgrade np_write_run_json upgrade ok 0
json=$(ls "$JSONDIR"/logs/upgrade-*.json | head -n 1)
[ -n "$json" ] || fail "no json file was written"
grep -q '"outcome": "ok"' "$json" || fail "json omitted the outcome"
grep -q '"name": "download"' "$json" || fail "json omitted the download phase"
grep -q "\"install\": \"$JSONDIR\"" "$json" || fail "json omitted the install path"
set +e
( NP_HERE=$JSONDIR NP_JSON=1 NP_JSON_CMD=upgrade np_fail 8 "Stopped." "A test refusal." "Do nothing." )
rc=$?
set -e
[ "$rc" = 8 ] || fail "json failure exit $rc, expected 8"
failjson=$(ls -t "$JSONDIR"/logs/upgrade-*.json | head -n 1)
grep -q '"outcome": "failed"' "$failjson" || fail "a failed run did not record failed"
grep -q '"code": 8' "$failjson" || fail "a failed run did not record the exit code"

echo "43. warnings and errors are coloured only when colour is asked for"
plain=$(np_warn "plain")
printf '%s' "$plain" | grep -q $'\033' && fail "colour was used without a terminal"
colored=$(NP_COLOR=1 np_warn "plain")
printf '%s' "$colored" | grep -q $'\033\[33mWARN:' || fail "a warning was not coloured"
off=$(NO_COLOR=1 np_warn "plain")
printf '%s' "$off" | grep -q $'\033' && fail "NO_COLOR did not disable colour"
err=$(NP_COLOR=1 np_say "ERROR: boom")
printf '%s' "$err" | grep -q $'\033\[31mERROR:' || fail "an error was not coloured"
prob=$(NP_COLOR=1 np_problem "fix me")
printf '%s' "$prob" | grep -q $'\033\[1;31mPROBLEM:' || fail "a problem was not coloured"
okline=$(NP_COLOR=1 np_say "doctor: ok")
printf '%s' "$okline" | grep -q $'\033\[1;32mdoctor: ok' || fail "doctor ok was not coloured"
badline=$(NP_COLOR=1 np_say "doctor: problems found")
printf '%s' "$badline" | grep -q $'\033\[1;31mdoctor: problems found' || fail "doctor problems was not coloured"
root=$(NP_COLOR=1 np_say "[root] systemctl start nextPYP")
printf '%s' "$root" | grep -q $'\033\[36m\[root\]' || fail "a root step was not coloured"

echo "44. --quiet hides progress and keeps warnings"
quiet=$(NP_QUIET=1 np_phase_begin "download"; NP_QUIET=1 np_phase_end)
[ -z "$quiet" ] || fail "quiet mode printed progress: $quiet"
kept=$(NP_QUIET=1 np_warn "still shown")
printf '%s\n' "$kept" | grep -q 'WARN: still shown' || fail "quiet mode hid a warning"

echo "45. account lookup uses getent, so a directory account is found"
GETENT=$SCRATCH/getent-fake
cat > "$GETENT" << 'EOF'
#!/bin/sh
if [ "$1" = passwd ] && [ "$2" = ldapuser ]; then
	echo "ldapuser:x:9999:9999:LDAP User:/home/ldapuser:/bin/bash"
	exit 0
fi
if [ "$1" = group ] && [ "$2" = 9999 ]; then
	echo "ldapgroup:x:9999:ldapuser"
	exit 0
fi
exit 2
EOF
chmod +x "$GETENT"
home=$(NP_GETENT=$GETENT np_user_home ldapuser)
[ "$home" = "/home/ldapuser" ] || fail "directory home was $home"
NP_GETENT=$GETENT np_user_exists ldapuser || fail "directory account was not found"
group=$(NP_GETENT=$GETENT np_group_name 9999)
[ "$group" = "ldapgroup" ] || fail "directory group was $group"
if NP_GETENT=$GETENT np_user_exists not-in-directory; then
	fail "a missing directory account was reported as present"
fi

echo "46. an admin group can read the install records, unless they hold a proxy password"
SHARE=$SCRATCH/admin-share
mkdir -p "$SHARE"
printf 'version = "1.2.0"\n' > "$SHARE/plain.toml"
mode=$(PYP_ADMIN_GROUP=dukeusers np_share_admin_file "$SHARE/plain.toml")
[ "$mode" = "0664" ] || fail "admin group file mode is $mode, expected 0664"
[ "$(stat -c '%G' "$SHARE/plain.toml")" = "dukeusers" ] || fail "admin group was not set on the file"
printf 'https_proxy=https://alice:s3cret@proxy.example:8080\n' > "$SHARE/secret.env"
mode=$(PYP_ADMIN_GROUP=dukeusers np_share_admin_file "$SHARE/secret.env")
[ "$mode" = "0640" ] || fail "a secret install.env became $mode"
NP_HERE=$SHARE PYP_ADMIN_GROUP=dukeusers np_write_installed 1.2.0 "" ab690
grep -q 'adminGroup = "dukeusers"' "$SHARE/installed.toml" || fail "installed.toml did not record the admin group"

echo "47. a root login on a terminal is asked who should own the program files"
PROMPT=$SCRATCH/prompt-home
mkdir -p "$PROMPT"
cat > "$SCRATCH/getent-admin" << 'EOF'
#!/bin/sh
if [ "$1" = passwd ] && { [ "$2" = alice ] || [ "$2" = carol ]; }; then
	echo "$2:x:1000:1000:$2:/home/$2:/bin/bash"
	exit 0
fi
exit 2
EOF
chmod +x "$SCRATCH/getent-admin"
chosen=$(NP_EUID=0 NP_TTY=1 NP_HERE=$PROMPT NP_GETENT=$SCRATCH/getent-admin NP_READ_LINE=alice np_prompt_admin_owner)
[ "$chosen" = "alice" ] || fail "prompt answer was $chosen"
chosen=$(NP_EUID=0 NP_TTY=1 NP_HERE=$PROMPT NP_GETENT=$SCRATCH/getent-admin NP_READ_LINE= NP_LOGNAME=carol np_prompt_admin_owner)
[ "$chosen" = "carol" ] || fail "empty answer did not use logname, got $chosen"
if NP_EUID=0 NP_TTY=1 NP_HERE=$PROMPT NP_GETENT=$SCRATCH/getent-admin NP_READ_LINE='alice;rm' np_prompt_admin_owner >/dev/null; then
	fail "a shell-looking name was accepted"
fi
if NP_EUID=0 NP_HERE=$PROMPT np_prompt_admin_owner >/dev/null; then
	fail "a prompt ran without a terminal"
fi

echo "48. the install directory is created and given to the administrator before anything else"
HERE=$SCRATCH/new-install-dir
rm -rf "$HERE"
STEPS=$SCRATCH/here-first.out
PYP_ADMIN=alice NP_HERE=$HERE np_install_root_steps > "$STEPS"
mkdir_line=$(grep -n "mkdir -p -- $HERE" "$STEPS" | head -n 1 | cut -d: -f1)
useradd_line=$(grep -n 'useradd --system --user-group' "$STEPS" | head -n 1 | cut -d: -f1)
[ -n "$mkdir_line" ] || fail "the install directory was not in the root steps"
[ "$mkdir_line" -lt "$useradd_line" ] || fail "the install directory was not created first"
grep -q 'chown alice:' "$STEPS" || fail "the install directory was not given to the administrator"
ADMIN=$(id -un)
GROUP=$(id -gn)
NP_EUID=0 PYP_ADMIN=$ADMIN PYP_ADMIN_GROUP=$GROUP PYP_USER=$ADMIN NP_HERE=$HERE np_run_early_root_steps >/dev/null
[ -d "$HERE" ] || fail "the install directory was not created"
[ "$(stat -c '%U:%G' -- "$HERE")" = "$ADMIN:$GROUP" ] || fail "install directory owner was $(stat -c '%U:%G' -- "$HERE")"
[ "$(stat -c '%a' -- "$HERE")" = "2775" ] || fail "install directory mode was $(stat -c '%a' -- "$HERE")"

echo "49. rollback and prune print their root steps and change nothing"
RB=$SCRATCH/rb-print
mkdir -p "$RB/previous/1.0.0" "$RB/containers"
printf 'old\n' > "$RB/previous/1.0.0/nextpyp"
printf 'new\n' > "$RB/nextpyp"
printf 'container\n' > "$RB/containers/pyp-1.0.0.sif"
ln -sfn pyp-1.2.0.sif "$RB/containers/pyp.sif"
printf 'version = "1.2.0"\npreviousVersion = "1.0.0"\nowner = "%s"\nlocalDir = "%s"\nsharedExecDir = "%s"\n' "$(id -un)" "$RB" "$RB" > "$RB/installed.toml"
before=$(find "$RB" -printf '%p %s\n' | sort)
NP_HERE=$RB "$ROOT/nextpyp" rollback --print-root-steps > "$SCRATCH/rb-steps"
after=$(find "$RB" -printf '%p %s\n' | sort)
[ "$before" = "$after" ] || fail "rollback --print-root-steps changed files"
grep -q 'systemctl stop nextPYP' "$SCRATCH/rb-steps" || fail "rollback steps omitted stop"
grep -q 'systemctl start nextPYP' "$SCRATCH/rb-steps" || fail "rollback steps omitted start"
grep -q 'is-active --quiet nextPYP' "$SCRATCH/rb-steps" || fail "stop was not conditional"
NP_HERE=$RB "$ROOT/nextpyp" prune --print-root-steps > "$SCRATCH/prune-steps"
grep -q 'needs no root' "$SCRATCH/prune-steps" || fail "a writable prune did not say it needs no root"
if grep -q 'rm -f' "$SCRATCH/prune-steps"; then
	fail "a writable prune printed a deletion"
fi
chmod a-w "$RB/containers"
NP_HERE=$RB "$ROOT/nextpyp" prune --print-root-steps > "$SCRATCH/prune-root"
chmod u+w "$RB/containers"
grep -q "rm -f -- $RB/containers/pyp-1.0.0.sif" "$SCRATCH/prune-root" || fail "an unwritable prune omitted rm"
[ -f "$RB/containers/pyp-1.0.0.sif" ] || fail "printing the prune steps deleted the container"

echo "50. doctor runs the reverse-proxy probe and reports whether the site answers"
PROBE=$SCRATCH/auth-probe
mkdir -p "$PROBE"
printf 'auth = "reverse-proxy"\nhost = "10.1.2.3"\nport = "8080"\n' > "$PROBE/config.toml"
cat > "$SCRATCH/curl-probe" << 'EOF'
#!/bin/sh
case "$1" in
	http://10.1.2.3:8080/) echo 200; exit 0 ;;
	http://127.0.0.1:8080/) echo 000; exit 1 ;;
	*) echo 000; exit 1 ;;
esac
EOF
chmod +x "$SCRATCH/curl-probe"
out=$(NP_HERE=$PROBE NP_CURL=$SCRATCH/curl-probe np_doctor_auth)
printf '%s\n' "$out" | grep -q 'HTTP 200 from http://10.1.2.3:8080/' || fail "the probe result was not reported"
printf '%s\n' "$out" | grep -q 'outside the trusted list' || fail "an answer from outside the trusted list was not flagged"
printf '%s\n' "$out" | grep -q 'no answer from http://127.0.0.1:8080/' || fail "the loopback probe result was not reported"
printf 'auth = "reverse-proxy"\nhost = "10.1.2.3/own"\nport = "8080"\n' > "$PROBE/config.toml"
out=$(NP_HERE=$PROBE NP_CURL=$SCRATCH/curl-probe np_doctor_auth)
printf '%s\n' "$out" | grep -q 'Probe skipped: host is not usable' || fail "a host with a slash was probed"
printf '%s\n' "$out" | grep -q 'http://10.1.2.3/own' && fail "a bad host was placed in a URL"

echo "51. start allows the service account, and user-add checks who used sudo"
OWNED=$SCRATCH/caller-check
mkdir -p "$OWNED/local"
printf 'owner = "alice"\nlocalDir = "%s"\n' "$OWNED/local" > "$OWNED/installed.toml"
printf 'PYP_USER=nextpyp\n' > "$OWNED/install.env"
set +e
( NP_HERE=$OWNED NP_USER_NAME=mallory np_require_service_caller )
rc=$?
set -e
[ "$rc" = 8 ] || fail "a stranger was allowed to start, exit $rc"
NP_HERE=$OWNED NP_USER_NAME=nextpyp np_require_service_caller
NP_HERE=$OWNED NP_USER_NAME=alice np_require_service_caller
set +e
( NP_HERE=$OWNED NP_USER_NAME=root SUDO_USER=bob np_require_sudo_admin )
rc=$?
set -e
[ "$rc" = 8 ] || fail "a sudo user who is not the owner was allowed to add a user, exit $rc"
NP_HERE=$OWNED NP_USER_NAME=root SUDO_USER=alice np_require_sudo_admin
NP_HERE=$OWNED NP_USER_NAME=root np_require_sudo_admin

echo "52. a world-readable config with a secret offers chmod 640"
SECC=$SCRATCH/secret-config
mkdir -p "$SECC"
printf 'web.password = "s3cret-value"\nminPasswordLength = 12\n' > "$SECC/config.toml"
chmod 644 "$SECC/config.toml"
printf 'PYP_GROUP=dukeusers\n' > "$SECC/install.env"
set +e
out=$(NP_HERE=$SECC np_config_secret_mode "$SECC/config.toml")
rc=$?
set -e
[ "$rc" = 1 ] || fail "a world-readable secret config was accepted"
printf '%s\n' "$out" | grep -q 'chmod 640' || fail "the restriction step was not printed"
printf '%s\n' "$out" | grep -q 'chgrp dukeusers' || fail "the service group was not named"
printf '%s\n' "$out" | grep -q 's3cret-value' && fail "the secret value was printed"
[ "$(stat -c '%a' -- "$SECC/config.toml")" = "644" ] || fail "doctor changed the config mode"
chmod 640 "$SECC/config.toml"
if NP_HERE=$SECC np_config_secret_mode "$SECC/config.toml"; then
	:
else
	fail "a mode 640 config was still flagged"
fi
printf 'minPasswordLength = 12\n' > "$SECC/config.toml"
chmod 644 "$SECC/config.toml"
if NP_HERE=$SECC np_config_secret_mode "$SECC/config.toml"; then
	:
else
	fail "a length setting was treated as a secret"
fi

echo "53. config writes take a lock, and an older pending file is flagged"
CLOCK=$SCRATCH/config-lock
mkdir -p "$CLOCK"
(
	exec 7>"$CLOCK/.config.lock"
	flock 7
	sleep 20
) &
holder=$!
sleep 0.3
set +e
( np_config_lock "$CLOCK/config.toml" )
rc=$?
set -e
kill "$holder" 2>/dev/null || true
wait "$holder" 2>/dev/null || true
[ "$rc" = 8 ] || fail "a second config edit took the lock, exit $rc"
grep -q 'lock_config' "$ROOT/install" || fail "install does not lock config.toml"
grep -q 'update_local_symlink "$configPath" "$hereConfigPath"' "$ROOT/install" || fail "install does not replace an existing config symlink"
PEND=$SCRATCH/pending-old
mkdir -p "$PEND/local/pending"
printf 'live\n' > "$PEND/config.toml"
printf 'saved\n' > "$PEND/local/pending/config.toml"
printf 'localDir = "%s"\n' "$PEND/local" > "$PEND/installed.toml"
touch -d '2020-01-01 00:00:00' "$PEND/local/pending/config.toml"
touch "$PEND/config.toml"
set +e
out=$(NP_HERE=$PEND np_pending_config_warn)
rc=$?
set -e
[ "$rc" = 1 ] || fail "an older pending file was not flagged, exit $rc"
printf '%s\n' "$out" | grep -q 'older than' || fail "the pending warning did not name the conflict"
touch "$PEND/local/pending/config.toml"
NP_HERE=$PEND np_pending_config_warn

echo "54. a regular container that is still being written, or does not match the manifest, is named"
HALF=$SCRATCH/half-written
mkdir -p "$HALF/containers"
printf 'partial\n' > "$HALF/containers/pyp.sif"
set +e
out=$(NP_HERE=$HALF NP_CONTAINERS=$HALF/containers NP_SIZE_SAMPLES="10 40" NP_WRITE_PROBE_SEC=0 np_container_write_probe "$HALF/containers/pyp.sif")
set -e
printf '%s\n' "$out" | grep -q 'still being written' || fail "a growing container was not named"
printf '%s\n' "$out" | grep -q 'wget -O' || fail "the cause was not named"
grep -q 'sleep "${NP_WRITE_PROBE_SEC:-1}"' "$ROOT/lib/nextpyp-ops.sh" \
	|| fail "write probe sleep drops the default interval"
: > "$HALF/containers/pyp.sif"
set +e
out=$(NP_HERE=$HALF NP_CONTAINERS=$HALF/containers NP_WRITE_PROBE_SEC=0 np_container_write_probe "$HALF/containers/pyp.sif")
set -e
printf '%s\n' "$out" | grep -q 'empty' || fail "an empty container was not named"
printf 'finished\n' > "$HALF/containers/pyp.sif"
hash=$(sha256sum "$HALF/containers/pyp.sif" | awk '{print $1}')
printf '%s  pyp.sif\n' "0000000000000000000000000000000000000000000000000000000000000000" > "$HALF/SHA256SUMS"
set +e
out=$(NP_HERE=$HALF NP_CONTAINERS=$HALF/containers np_container_manifest_mismatch "$HALF/containers/pyp.sif")
set -e
printf '%s\n' "$out" | grep -q 'does not match the manifest' || fail "a bad manifest was accepted"
printf '%s  pyp.sif\n' "$hash" > "$HALF/SHA256SUMS"
if NP_HERE=$HALF NP_CONTAINERS=$HALF/containers np_container_manifest_mismatch "$HALF/containers/pyp.sif"; then
	:
else
	fail "a matching manifest was flagged"
fi

echo "55. a filesystem without symlinks keeps a plain container file"
NOS=$SCRATCH/no-symlink
mkdir -p "$NOS"
printf 'bytes\n' > "$NOS/pyp-1.2.0.sif"
NP_SYMLINKS=0 np_retarget_container pyp-1.2.0.sif "$NOS"
[ -f "$NOS/pyp.sif" ] || fail "the plain container was not created"
[ ! -L "$NOS/pyp.sif" ] || fail "a filesystem without symlinks still made one"
[ -f "$NOS/.no-symlinks" ] || fail "the plain layout was not recorded"
cmp -s "$NOS/pyp.sif" "$NOS/pyp-1.2.0.sif" || fail "the plain container does not match the versioned file"
out=$(NP_CONTAINERS=$NOS NP_SYMLINKS=0 NP_WRITE_PROBE_SEC=0 np_report_container)
printf '%s\n' "$out" | grep -q 'no symlinks' || fail "doctor did not report the plain layout"
echo "55b. a missing container is a problem only when its download is not running"
MISS=$SCRATCH/missing-pyp
mkdir -p "$MISS"
set +e
out=$(NP_CONTAINERS=$MISS np_report_container)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a missing container with no download exited $rc, expected 1"
printf '%s\n' "$out" | grep -q 'pyp.sif is missing' || fail "a missing container was not named"
cat > "$MISS/fetch-status.json" << 'EOF'
{
  "state": "downloading",
  "bytes": 1,
  "total": 10,
  "error": ""
}
EOF
set +e
out=$(NP_CONTAINERS=$MISS np_report_container)
rc=$?
set -e
[ "$rc" = 0 ] || fail "a missing container while downloading exited $rc, expected 0"
printf '%s\n' "$out" | grep -q 'pyp.sif is missing' || fail "a downloading container hid the missing-file warning"
printf '%s\n' "$out" | grep -q 'still running' || fail "a downloading container was not named"
cat > "$MISS/fetch-status.json" << 'EOF'
{
  "state": "failed",
  "bytes": 1,
  "total": 10,
  "error": "disk full"
}
EOF
set +e
out=$(NP_CONTAINERS=$MISS np_report_container)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a missing container after a failed download exited $rc, expected 1"
if printf '%s\n' "$out" | grep -q 'wget -O'; then
	fail "a chosen plain file was described as a bad download"
fi

echo "56. doctor lists kept containers and names a job holding an older one"
RET=$SCRATCH/retain
mkdir -p "$RET"
printf 'cur\n' > "$RET/pyp-1.2.0.sif"
printf 'prev\n' > "$RET/pyp-1.1.0.sif"
printf 'old\n' > "$RET/pyp-0.9.0.sif"
ln -sfn pyp-1.2.0.sif "$RET/pyp.sif"
printf 'version = "1.2.0"\npreviousVersion = "1.1.0"\n' > "$RET/installed.toml"
NP_JOB_LINES=$(printf 'JOB\trunning\t%s\trefine\n' "$RET/pyp-0.9.0.sif")
set +e
out=$(NP_HERE=$RET NP_CONTAINERS=$RET NP_SKIP_JOB_QUERY=1 np_retention_report)
rc=$?
set -e
[ "$rc" = 1 ] || fail "three container versions were accepted, exit $rc"
printf '%s\n' "$out" | grep -q 'pyp-1.2.0.sif (current)' || fail "the current container was not listed"
printf '%s\n' "$out" | grep -q 'pyp-1.1.0.sif (previous)' || fail "the previous container was not listed"
printf '%s\n' "$out" | grep -q 'pyp-0.9.0.sif (older)' || fail "the older container was not listed"
printf '%s\n' "$out" | grep -q 'held by refine' || fail "the job holding the older container was not named"
printf '%s\n' "$out" | grep -q 'pyp-0.9.0.sif retained: 1 job still using it' || fail "the older container job count was missing"
printf '%s\n' "$out" | grep -q 'pyp-1.1.0.sif retained: 0 jobs still using it' || fail "the previous container job count was missing"
printf '%s\n' "$out" | grep -q 'More than two' || fail "the retention warning was missing"
rm -f "$RET/pyp-0.9.0.sif"
NP_HERE=$RET NP_CONTAINERS=$RET NP_SKIP_JOB_QUERY=1 np_retention_report

echo "57. a read-only /usr/bin installs commands in /usr/local/bin"
STEPS=$SCRATCH/local-bin.out
NP_BIN_READONLY=1 NP_HERE=$SCRATCH np_install_root_steps > "$STEPS"
grep -q '/usr/local/bin/nextpyp' "$STEPS" || fail "nextpyp was not planned for /usr/local/bin"
grep -q '/usr/local/bin/nextpyp-host-processor' "$STEPS" || fail "the host processor was not planned for /usr/local/bin"
if grep -q '/usr/bin/nextpyp' "$STEPS"; then
	fail "commands were still planned for a read-only /usr/bin"
fi
out=$(PATH=/usr/bin NP_BIN_READONLY=1 np_command_path_note)
printf '%s\n' "$out" | grep -q 'not on PATH' || fail "a missing PATH entry was not reported"
out=$(PATH=/usr/local/bin:/bin NP_BIN_READONLY=1 np_command_path_note)
printf '%s\n' "$out" | grep -q 'is on PATH' || fail "a PATH entry was not recognized"

echo "58. ./install restores an interrupted swap before it says there is nothing to do"
JINST=$SCRATCH/install-journal
mkdir -p "$JINST/failed"
printf 'new\n' > "$JINST/nextpyp"
printf 'old\n' > "$JINST/failed/nextpyp"
printf 'version = "1.0.0"\n' > "$JINST/installed.toml"
{
	printf 'mv -- %q %q\n' "$JINST/failed/nextpyp" "$JINST/nextpyp"
	printf 'mv -- %q %q\n' "$JINST/nextpyp" "$JINST/staged-nextpyp"
} > "$JINST/.swap-in-progress"
mkdir -p "$JINST/dist"
( cd "$JINST" && PYP_DIST="$JINST/dist" "$ROOT/install" > "$SCRATCH/install-journal.out" )
grep -q 'interrupted upgrade' "$SCRATCH/install-journal.out" || fail "install did not notice the swap journal"
grep -q 'Nothing to do' "$SCRATCH/install-journal.out" || fail "install did not stop after restoring the swap"
[ "$(cat "$JINST/nextpyp")" = "old" ] || fail "the previous file was not restored"
[ ! -f "$JINST/.swap-in-progress" ] || fail "the swap journal was left in place"

echo "59. doctor and uninstall use the same unit list, including the user unit"
UNITLOG=$SCRATCH/unit-ctl.log
: > "$UNITLOG"
cat > "$SCRATCH/unit-ctl" << EOF
#!/bin/sh
printf '%s\n' "\$*" >> "$UNITLOG"
case "\$1" in
	cat) exit 0 ;;
	--user) echo active; exit 0 ;;
	is-active) echo inactive; exit 0 ;;
	*) exit 0 ;;
esac
EOF
chmod +x "$SCRATCH/unit-ctl"
out=$(NP_SYSTEMCTL=$SCRATCH/unit-ctl np_doctor_units)
printf '%s\n' "$out" | grep -q 'unit: nextPYP inactive' || fail "doctor missed nextPYP"
printf '%s\n' "$out" | grep -q 'unit: nextPYP-fetch inactive' || fail "doctor missed nextPYP-fetch"
printf '%s\n' "$out" | grep -q 'unit: nextPYP-prune.timer inactive' || fail "doctor missed the prune timer"
printf '%s\n' "$out" | grep -q 'user unit: nextpyp active' || fail "doctor missed the user unit"
UDIR=$SCRATCH/unit-files
mkdir -p "$UDIR"
touch "$UDIR/nextPYP.service" "$UDIR/nextPYP-rprox.service" "$UDIR/nextPYP-fetch.service" "$UDIR/nextPYP-prune.service" "$UDIR/nextPYP-prune.timer" "$UDIR/nextpyp.service"
NP_SYSTEMCTL=$SCRATCH/unit-ctl np_uninstall_units "$UDIR" "$UDIR" >/dev/null
[ ! -f "$UDIR/nextPYP.service" ] || fail "uninstall left nextPYP.service"
[ ! -f "$UDIR/nextPYP-fetch.service" ] || fail "uninstall left nextPYP-fetch.service"
[ ! -f "$UDIR/nextPYP-prune.timer" ] || fail "uninstall left the prune timer"
[ ! -f "$UDIR/nextPYP-prune.service" ] || fail "uninstall left the prune service"
[ ! -f "$UDIR/nextpyp.service" ] || fail "uninstall left the user unit"
grep -q 'stop nextPYP-rprox' "$UNITLOG" || fail "uninstall did not stop nextPYP-rprox"

echo "60. preflight warns when AppArmor blocks user namespaces and no profile exists"
set +e
out=$(NP_APPARMOR_RESTRICT=1 NP_APPARMOR_PROFILE=$SCRATCH/no-apparmor-profile "$ROOT/install" --check)
set -e
printf '%s\n' "$out" | grep -q 'AppArmor restricts unprivileged user namespaces' || fail "the AppArmor hint was missing"
printf '%s\n' "$out" | grep -q 'systemctl reload apparmor' || fail "the AppArmor hint did not say how to reload"
touch "$SCRATCH/apptainer-profile"
set +e
out=$(NP_APPARMOR_RESTRICT=1 NP_APPARMOR_PROFILE=$SCRATCH/apptainer-profile "$ROOT/install" --check)
set -e
if printf '%s\n' "$out" | grep -q 'AppArmor restricts'; then
	fail "an existing AppArmor profile was still flagged"
fi

echo "61. preflight reports whether sudo can run without a password"
cat > "$SCRATCH/sudo-ready" << 'EOF'
#!/bin/sh
exit 0
EOF
cat > "$SCRATCH/sudo-needs-password" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$SCRATCH/sudo-ready" "$SCRATCH/sudo-needs-password"
set +e
out=$(NP_SUDO=$SCRATCH/sudo-ready "$ROOT/install" --check)
set -e
printf '%s\n' "$out" | grep -q 'sudo: ready' || fail "a cached sudo ticket was not reported"
set +e
out=$(NP_SUDO=$SCRATCH/sudo-needs-password "$ROOT/install" --check)
set -e
printf '%s\n' "$out" | grep -q 'sudo needs a password' || fail "a missing sudo ticket was not reported"
printf '%s\n' "$out" | grep -q 'systemctl stop nextPYP' || fail "the sudo hint did not name the service commands"
printf '%s\n' "$out" | grep -q 'user mode' || fail "the sudo hint did not offer user mode"

echo "62. the release server is checked before any container download"
cat > "$SCRATCH/fetch-fail" << 'EOF'
#!/bin/sh
cat "$NP_FETCH_ERROR" >&2
exit 1
EOF
chmod +x "$SCRATCH/fetch-fail"
printf 'Could not resolve host nextpyp.app\n' > "$SCRATCH/fetch-dns.txt"
set +e
( unset PYP_DIST; NP_FETCH=$SCRATCH/fetch-fail NP_FETCH_ERROR=$SCRATCH/fetch-dns.txt np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" )
rc=$?
set -e
[ "$rc" = 4 ] || fail "a DNS failure exit was $rc, expected 4"
printf 'SSL certificate problem: unable to get local issuer certificate\n' > "$SCRATCH/fetch-tls.txt"
set +e
out=$(unset PYP_DIST; NP_FETCH=$SCRATCH/fetch-fail NP_FETCH_ERROR=$SCRATCH/fetch-tls.txt np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 4 ] || fail "a TLS failure exit was $rc, expected 4"
printf '%s\n' "$out" | grep -q 'certificate was rejected' || fail "a TLS failure was not named"
printf '%s\n' "$out" | grep -q 'update-ca-trust' || fail "the TLS hint did not name the CA update"
printf 'Proxy tunneling failed: 407\n' > "$SCRATCH/fetch-proxy.txt"
set +e
out=$(unset PYP_DIST; NP_FETCH=$SCRATCH/fetch-fail NP_FETCH_ERROR=$SCRATCH/fetch-proxy.txt np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 4 ] || fail "a proxy failure exit was $rc, expected 4"
printf '%s\n' "$out" | grep -q 'proxy rejected' || fail "a proxy failure was not named"
printf 'HTTP error 404\n' > "$SCRATCH/fetch-http.txt"
set +e
out=$(unset PYP_DIST; NP_FETCH=$SCRATCH/fetch-fail NP_FETCH_ERROR=$SCRATCH/fetch-http.txt np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 4 ] || fail "an HTTP failure exit was $rc, expected 4"
printf '%s\n' "$out" | grep -q 'HTTP error for SHA256SUMS' || fail "an HTTP failure was not named"
PYP_DIST=$SCRATCH np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS"

echo "63. the health poll prints where to open the site, and the log when it never answers"
HEALTH=$SCRATCH/health
mkdir -p "$HEALTH/logs"
printf 'auth = "login"\nport = "8080"\nwebhost = "https://next.example.edu/"\n' > "$HEALTH/config.toml"
printf 'localDir = "%s"\n' "$HEALTH" > "$HEALTH/installed.toml"
cat > "$SCRATCH/health-ok" << 'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$SCRATCH/health-ok"
out=$(NP_HERE=$HEALTH NP_LOCAL=$HEALTH NP_HEALTH_FETCH=$SCRATCH/health-ok NP_TRANSCRIPT=$HEALTH/upgrade.log PYP_DOMAIN=next.example.edu SSH_CONNECTION="1 2 22 3" np_health_poll)
printf '%s\n' "$out" | grep -q 'Open: https://next.example.edu/' || fail "the configured address was not printed"
printf '%s\n' "$out" | grep -q 'first page creates the administrator' || fail "the first-login hint was missing"
printf '%s\n' "$out" | grep -q "transcript: $HEALTH/upgrade.log" || fail "the transcript path was missing"
unset PYP_DOMAIN
url=$(NP_HERE=$HEALTH np_health_open_url 8080)
[ "$url" = "https://next.example.edu/" ] || fail "webhost was ignored without PYP_DOMAIN: $url"
printf 'host = "127.0.0.1"\nport = "8080"\n' > "$HEALTH/config.toml"
url=$(NP_HERE=$HEALTH np_health_open_url 8080)
[ "$url" = "http://127.0.0.1:8080/" ] || fail "a loopback bind did not use 127.0.0.1: $url"
printf 'host = "0.0.0.0"\nport = "9090"\n' > "$HEALTH/config.toml"
url=$(NP_HERE=$HEALTH np_health_open_url 9090)
[ "$url" = "http://$(hostname -f 2>/dev/null || hostname):9090/" ] || fail "an open bind did not use this machine: $url"
printf 'host = "next.example.edu"\nport = "8080"\nwebhost = "http://localhost:8080"\n' > "$HEALTH/config.toml"
url=$(NP_HERE=$HEALTH np_health_listen_url 8080)
[ "$url" = "http://next.example.edu:8080/" ] || fail "a hostname bind still probed loopback: $url"
printf 'host = "0.0.0.0"\nport = "8080"\n' > "$HEALTH/config.toml"
url=$(NP_HERE=$HEALTH np_health_listen_url 8080)
[ "$url" = "http://127.0.0.1:8080/" ] || fail "a wildcard bind did not probe loopback: $url"
grep -q 'np_start_wait' "$ROOT/nextpyp" || fail "start does not wait for the website"
WAIT=$SCRATCH/start-wait
mkdir -p "$WAIT/logs"
printf 'port = "8080"\nauth = "login"\n' > "$WAIT/config.toml"
printf 'booting\n' > "$WAIT/logs/init.log"
out=$(NP_HERE=$WAIT NP_LOCAL=$WAIT NP_HEALTH_FETCH=$SCRATCH/health-ok NP_HEALTH_MAX=1 np_start_wait)
printf '%s\n' "$out" | grep -q 'Open: http://127.0.0.1:8080/' || fail "start did not print the address after the site answered: $out"
cat > "$SCRATCH/health-no" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$SCRATCH/health-no"
set +e
out=$(NP_HERE=$WAIT NP_LOCAL=$WAIT NP_HEALTH_FETCH=$SCRATCH/health-no NP_HEALTH_MAX=1 np_start_wait)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a silent website exited $rc, expected 1"
printf '%s\n' "$out" | grep -q 'nothing answered at http://127.0.0.1:8080/' || fail "a silent website was not named: $out"
printf '%s\n' "$out" | grep -q 'booting' || fail "the startup log was not shown: $out"
SPIN=$SCRATCH/health-spin
: > "$SPIN"
set +e
NP_HERE=$WAIT NP_HEALTH_FETCH=$SCRATCH/health-no NP_HEALTH_MAX=2 NP_HEALTH_TTY=$SPIN np_health_poll >/dev/null
set -e
grep -q 'Waiting for the website' "$SPIN" || fail "the spinner line was not drawn: $(cat "$SPIN")"
grep -q '(1s)' "$SPIN" || fail "the spinner did not count seconds: $(cat "$SPIN")"
grep -q '\[=>----\]' "$SPIN" || fail "the spinner has no bar: $(cat "$SPIN")"
SOCK=$SCRATCH/mongodb-27017.sock
SOCK=$SOCK python3 -c 'import os,socket; s=socket.socket(socket.AF_UNIX); s.bind(os.environ["SOCK"])'
out=$(NP_MONGO_SOCK=$SOCK NP_MONGO_LISTEN=0 np_clear_mongo_socket)
[ ! -e "$SOCK" ] || fail "a leftover MongoDB socket was kept"
printf '%s\n' "$out" | grep -q 'Removing a leftover MongoDB socket' || fail "the leftover socket was not announced: $out"
SOCK=$SOCK python3 -c 'import os,socket; s=socket.socket(socket.AF_UNIX); s.bind(os.environ["SOCK"])'
out=$(NP_MONGO_SOCK=$SOCK NP_MONGO_LISTEN=1 np_clear_mongo_socket)
[ -S "$SOCK" ] || fail "a live MongoDB socket was removed"
printf '%s\n' "$out" | grep -q 'already listening on port 27017' || fail "a live database was not named: $out"
rm -f "$SOCK"
np_write_mongo_template "$SCRATCH/mongod.conf.template"
grep -q 'pathPrefix: $NEXTPYP_LOCAL/db' "$SCRATCH/mongod.conf.template" || fail "the MongoDB socket is still placed in /tmp"
grep -q 'mongod.conf.template' "$ROOT/nextpyp" || fail "start does not bind the MongoDB socket directory"
i=1
while [ "$i" -le 25 ]; do
	printf 'log line %s\n' "$i" >> "$HEALTH/logs/micromon"
	i=$((i + 1))
done
set +e
out=$(
	exec 2>&1
	NP_HERE=$HEALTH
	NP_LOCAL=$HEALTH
	NP_HEALTH_MAX=1
	NP_HEALTH_FETCH=$SCRATCH/health-no
	np_health_poll || np_health_timeout
)
set -e
printf '%s\n' "$out" | grep -q 'log line 25' || fail "the last log line was not shown"
printf '%s\n' "$out" | grep -q 'log line 6' || fail "the log tail did not include the 20th-from-last line"
if printf '%s\n' "$out" | grep -q 'log line 5'; then
	fail "the log tail included a line older than the last 20"
fi
printf '%s\n' "$out" | grep -q 'nextpyp status' || fail "the timeout did not say to run nextpyp status"

echo "64. activation refuses while the website is running"
UP=$SCRATCH/svc-up
mkdir -p "$UP/containers/.staging/1.2.0" "$UP/local/db"
printf 'version = "1.0.0"\n' > "$UP/installed.toml"
printf 'old-container\n' > "$UP/containers/pyp.sif"
printf 'new-container\n' > "$UP/containers/.staging/1.2.0/pyp-1.2.0.sif"
cat > "$SCRATCH/svc-active" << 'EOF'
#!/bin/sh
case "$*" in
	"cat nextPYP.service") exit 0 ;;
	"is-active --quiet nextPYP") exit 0 ;;
	*) exit 1 ;;
esac
EOF
chmod +x "$SCRATCH/svc-active"
set +e
( NP_HERE=$UP NP_LOCAL=$UP/local NP_SYSTEMCTL=$SCRATCH/svc-active np_activate 1.2.0 >/dev/null )
rc=$?
set -e
[ "$rc" = 8 ] || fail "activation while the website was running exited $rc, expected 8"
[ "$(cat "$UP/containers/pyp.sif")" = "old-container" ] || fail "activation replaced the live container while the website was running"
NP_SYSTEMCTL=$SCRATCH/svc-active NP_MANAGE_SERVICE=1 np_refuse_live_service

echo "65. doctor lists the shared-folder path on its own"
WALK=$SCRATCH/shared-walk/data
mkdir -p "$WALK" "$SCRATCH/walk-home"
printf 'PYP_USER=%s\n' "$(id -un)" > "$SCRATCH/walk-home/install.env"
out=$(unset PYP_USER; NP_HERE=$SCRATCH/walk-home NP_SHARED=$WALK np_doctor_path)
printf '%s\n' "$out" | grep -q "shared path for $(id -un)" || fail "doctor did not name the service account"
printf '%s\n' "$out" | grep -q 'data' || fail "doctor did not list the shared folder"

echo "66. ./install --force replaces an existing install instead of stopping"
FORCE=$SCRATCH/force-tree
mkdir -p "$FORCE/.staging/testing" "$FORCE/containers/.staging/testing"
printf 'old-host\n' > "$FORCE/host-processor"
printf 'new-host\n' > "$FORCE/.staging/testing/host-processor"
printf 'old-sif\n' > "$FORCE/containers/pyp-testing.sif"
printf 'new-sif\n' > "$FORCE/containers/.staging/testing/pyp.sif"
NP_FORCE=1 np_install_publish_tree "$FORCE" testing "$FORCE"
[ "$(cat "$FORCE/host-processor")" = "new-host" ] || fail "--force left the old host processor"
[ "$(cat "$FORCE/containers/pyp-testing.sif")" = "new-sif" ] || fail "--force left the old container"
[ "$(readlink "$FORCE/containers/pyp.sif")" = "pyp-testing.sif" ] || fail "--force did not retarget pyp.sif"
kept=$(find "$FORCE/.previous" -name host-processor | head -n 1)
[ -n "$kept" ] || fail "--force did not keep the previous host processor"
[ "$(cat "$kept")" = "old-host" ] || fail "the kept host processor is not the old file"
echo "66b. a root publish on a squashed export runs the container move as the folder owner"
OWN=$SCRATCH/owned-exec
mkdir -p "$OWN/containers/.staging/testing"
printf 'new-sif\n' > "$OWN/containers/.staging/testing/pyp.sif"
printf 'old-live\n' > "$OWN/containers/pyp.sif"
cat > "$SCRATCH/fake-sudo" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "${NP_SUDO_LOG:?}"
shift 3
exec "$@"
EOF
chmod +x "$SCRATCH/fake-sudo"
: > "$SCRATCH/sudo-publish.log"
NP_EUID=0 NP_DIR_OWNER=alice NP_SUDO="$SCRATCH/fake-sudo" NP_SUDO_LOG="$SCRATCH/sudo-publish.log" NP_FORCE=1 \
	np_install_publish_tree "$OWN" testing "$OWN"
grep -q -- '-u alice --' "$SCRATCH/sudo-publish.log" || fail "a squashed container publish did not run as the folder owner"
SQUASH=$SCRATCH/squash-exec
mkdir -p "$SQUASH/containers/.staging/testing"
printf 'new-sif\n' > "$SQUASH/containers/.staging/testing/pyp.sif"
printf 'old-live\n' > "$SQUASH/containers/pyp.sif"
: > "$SCRATCH/sudo-squash.log"
unset NP_DIR_OWNER
NP_EUID=0 NP_STAT_OWNER=root NP_SQUASH_PROBE=nobody SUDO_USER=alice NP_SUDO="$SCRATCH/fake-sudo" NP_SUDO_LOG="$SCRATCH/sudo-squash.log" NP_FORCE=1 \
	np_install_publish_tree "$SQUASH" testing "$SQUASH"
grep -q -- '-u alice --' "$SCRATCH/sudo-squash.log" || fail "a root-owned squashed folder was still published as root"
[ "$(readlink "$SQUASH/containers/pyp.sif")" = "pyp-testing.sif" ] || fail "the squashed publish did not retarget pyp.sif"
[ "$(cat "$OWN/containers/pyp-testing.sif")" = "new-sif" ] || fail "the owner publish left the old container"
[ "$(readlink "$OWN/containers/pyp.sif")" = "pyp-testing.sif" ] || fail "the owner publish did not retarget pyp.sif"
BAD=$SCRATCH/owned-fail
mkdir -p "$BAD/containers/.staging/testing"
printf 'staged\n' > "$BAD/containers/.staging/testing/pyp.sif"
cat > "$SCRATCH/fail-sudo" << 'EOF'
#!/bin/sh
shift 3
if [ "$1" = mv ]; then
	exit 1
fi
exec "$@"
EOF
chmod +x "$SCRATCH/fail-sudo"
set +e
out=$(NP_EUID=0 NP_DIR_OWNER=alice NP_SUDO="$SCRATCH/fail-sudo" NP_FORCE=1 np_install_publish_tree "$BAD" testing "$BAD" 2>&1)
rc=$?
set -e
[ "$rc" = 3 ] || fail "a refused container move exited $rc, expected 3"
printf '%s\n' "$out" | grep -q 'root_squash' || fail "a refused container move did not name root_squash"
[ -f "$BAD/containers/.staging/testing/pyp.sif" ] || fail "a refused container move removed the staged file"
grep -q 'Using the compute container already staged' "$ROOT/install" || fail "install downloads a container that is already staged"
grep -q 'np_refuse_older_install' "$ROOT/lib/nextpyp-phase2.sh" || fail "an old tree is not told to use install --replace"
OLDINST=$SCRATCH/old-inst
mkdir -p "$OLDINST"
printf 'old-web\n' > "$OLDINST/nextPYP.sif"
set +e
( cd "$OLDINST" && PYP_DIST="$OLDINST" "$ROOT/install" > "$SCRATCH/old-plain.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 8 ] || fail "an older install without --replace exited $rc, expected 8"
grep -q 'older nextPYP installation' "$SCRATCH/old-plain.out" || fail "an older install did not say what it found"
grep -q '\-\-replace' "$SCRATCH/old-plain.out" || fail "an older install did not say to run --replace"
grep -q 'Installing' "$SCRATCH/old-plain.out" && fail "an older install continued into the download"
mkdir -p "$SCRATCH/adopt-only/local"
( cd "$SCRATCH/adopt-only" && PYP_NONINTERACTIVE=1 bash -c 'source "$1"; np_refuse_older_install "$2"' _ "$ROOT/lib/nextpyp-ops.sh" "$SCRATCH/adopt-only" ) \
	|| fail "data folders alone were treated as an older installation"
mkdir -p "$OLDINST/local"
printf 'auth = "login"\n' > "$OLDINST/config.toml"
set +e
( cd "$OLDINST" && PYP_DIST="$OLDINST" "$ROOT/install" --replace > "$SCRATCH/old-replace.out" 2>&1 )
set -e
if grep -q 'older nextPYP installation' "$SCRATCH/old-replace.out"; then
	fail "--replace stopped as if the folder were an unknown older install"
fi
grep -q 'Installing' "$SCRATCH/old-replace.out" || fail "--replace did not start on an older install"
FINST=$SCRATCH/force-inst
mkdir -p "$FINST/dist"
printf 'version = "1.0.0"\n' > "$FINST/installed.toml"
( cd "$FINST" && PYP_DIST="$FINST/dist" "$ROOT/install" > "$SCRATCH/force-plain.out" )
grep -q 'Nothing to do' "$SCRATCH/force-plain.out" || fail "a recorded install did not say nothing to do"
grep -q '\-\-replace' "$SCRATCH/force-plain.out" || fail "the nothing-to-do message did not offer --replace"
set +e
( cd "$FINST" && PYP_DIST="$FINST/dist" "$ROOT/install" --replace > "$SCRATCH/force-run.out" )
set -e
if grep -q 'Nothing to do' "$SCRATCH/force-run.out"; then
	fail "--replace stopped as if there was nothing to do"
fi
grep -q 'Installing' "$SCRATCH/force-run.out" || fail "--replace did not start the install"
set +e
( cd "$FINST" && PYP_DIST="$FINST/dist" "$ROOT/install" --force > "$SCRATCH/force-alias.out" )
set -e
if grep -q 'Nothing to do' "$SCRATCH/force-alias.out"; then
	fail "--force stopped as if there was nothing to do"
fi
help=$("$ROOT/install" --help)
printf '%s\n' "$help" | grep -q -- '--replace' || fail "install --help does not name --replace"

echo "66c. rollback restores files that ./install --replace moved aside"
RB=$SCRATCH/replace-rollback
DECOY=$SCRATCH/replace-decoy
mkdir -p "$RB/exec/containers" "$DECOY" "$RB/shared"
ln -s "$DECOY" "$RB/local"
printf 'trap\n' > "$DECOY/trap.previous-9"
printf 'old-web\n' > "$RB/nextPYP.sif.previous-9"
printf 'new-web\n' > "$RB/nextPYP.sif"
printf 'old-host\n' > "$RB/host-processor.previous-9"
printf 'new-host\n' > "$RB/host-processor"
printf 'old-container\n' > "$RB/exec/containers/pyp-previous-8.sif"
printf 'new-container\n' > "$RB/exec/containers/pyp-test.sif"
ln -s pyp-test.sif "$RB/exec/containers/pyp.sif"
printf 'version = "test"\npreviousVersion = ""\nowner = "%s"\nlocalDir = "%s"\nsharedDir = "%s"\nsharedExecDir = "%s"\n' \
	"$(id -un)" "$RB/local" "$RB/shared" "$RB/exec" > "$RB/installed.toml"
printf 'PYP_USER=x\n' > "$RB/install.env"
cat > "$SCRATCH/svc-idle" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod +x "$SCRATCH/svc-idle"
set +e
out=$(NP_HERE=$RB NP_SYSTEMCTL=$SCRATCH/svc-idle np_rollback 2>&1)
rc=$?
set -e
[ "$rc" = 8 ] || fail "a replace rollback without --accept-migrated-db exited $rc, expected 8"
printf '%s\n' "$out" | grep -q -- '--accept-migrated-db' || fail "a replace rollback did not ask for --accept-migrated-db"
[ "$(cat "$RB/nextPYP.sif")" = "new-web" ] || fail "a refused replace rollback changed nextPYP.sif"
# A variable before a shell function stays set after it returns. np_load_paths
# would then keep this tree's container directory for the rest of the file.
( NP_HERE=$RB NP_SYSTEMCTL=$SCRATCH/svc-idle np_rollback --accept-migrated-db >"$SCRATCH/replace-rollback.out" )
[ "$(cat "$RB/nextPYP.sif")" = "old-web" ] || fail "rollback did not restore nextPYP.sif"
[ "$(cat "$RB/host-processor")" = "old-host" ] || fail "rollback did not restore the host processor"
[ ! -L "$RB/exec/containers/pyp.sif" ] || fail "rollback left pyp.sif as a symlink"
[ "$(cat "$RB/exec/containers/pyp.sif")" = "old-container" ] || fail "rollback did not restore pyp.sif"
[ "$(cat "$RB/exec/containers/pyp-test.sif")" = "new-container" ] || fail "rollback removed the new container"
[ "$(cat "$DECOY/trap.previous-9")" = "trap" ] || fail "rollback followed the local symlink"
[ ! -f "$RB/installed.toml" ] || fail "rollback left the version record in place"
find "$RB/.replaced" -name installed.toml | grep -q installed.toml || fail "rollback did not keep the version record"
grep -q 'The current database was kept' "$SCRATCH/replace-rollback.out" || fail "rollback did not say the database was kept"
HID=$SCRATCH/replace-hidden
mkdir -p "$HID/.previous/4" "$HID/exec/containers"
printf 'old-user\n' > "$HID/.previous/4/user-processor"
printf 'new-user\n' > "$HID/user-processor"
printf 'version = "test"\npreviousVersion = ""\nowner = "%s"\nsharedExecDir = "%s"\n' \
	"$(id -un)" "$HID/exec" > "$HID/installed.toml"
( NP_HERE=$HID NP_SYSTEMCTL=$SCRATCH/svc-idle np_rollback --accept-migrated-db >/dev/null )
[ "$(cat "$HID/user-processor")" = "old-user" ] || fail "rollback did not restore a .previous copy"
[ ! -f "$HID/.previous/4/user-processor" ] || fail "the .previous copy was left in place"

echo "67. log directories are not readable by everyone"
LOGMODE=$SCRATCH/log-mode
mkdir -p "$LOGMODE/open"
chmod 0755 "$LOGMODE/open"
set +e
out=$(np_logs_private "$LOGMODE/open")
rc=$?
set -e
[ "$rc" = 1 ] || fail "a world-readable log directory was accepted"
printf '%s\n' "$out" | grep -q 'chmod 0750' || fail "the log restriction was not printed"
np_restrict_logs "$LOGMODE/closed"
[ "$(stat -c '%a' -- "$LOGMODE/closed")" = "750" ] || fail "a new log directory mode was $(stat -c '%a' -- "$LOGMODE/closed")"
np_logs_private "$LOGMODE/closed"

echo "68. the maintenance flag is bound read-only into the container"
MB=$SCRATCH/maint-bind
mkdir -p "$MB/exec"
printf 'why=upgrade\n' > "$MB/maintenance"
spec=$(NP_HERE=$MB np_maintenance_bind "$MB/exec")
[ "$spec" = "$MB/maintenance:$MB/exec/maintenance:ro" ] || fail "maintenance bind was '$spec'"
spec=$(NP_HERE=$MB np_maintenance_bind "$MB")
[ -z "$spec" ] || fail "the flag was bound onto its own directory"
rm -f "$MB/maintenance"
spec=$(NP_HERE=$MB np_maintenance_bind "$MB/exec")
[ -z "$spec" ] || fail "a missing flag produced a bind"
grep -q 'np_maintenance_bind' "$ROOT/nextpyp" || fail "start does not bind the maintenance flag"

echo "69. a config backup keeps the live file's mode, and only five are kept"
CFG=$SCRATCH/cfg-bak
mkdir -p "$CFG"
printf 'web.password = "s3cret"\n' > "$CFG/config.toml"
chmod 640 "$CFG/config.toml"
i=0
while [ "$i" -lt 6 ]; do
	printf 'copy %s\n' "$i" >> "$CFG/config.toml"
	np_backup_config "$CFG/config.toml" >/dev/null
	i=$((i + 1))
done
count=$(find "$CFG" -name 'config.toml.bak-*' | wc -l)
[ "$count" = 5 ] || fail "expected 5 config backups, found $count"
for f in "$CFG"/config.toml.bak-*; do
	[ "$(stat -c '%a' -- "$f")" = "640" ] || fail "backup $f mode is $(stat -c '%a' -- "$f")"
	grep -q 's3cret' "$f" || fail "backup $f lost the config contents"
done
printf 'loose\n' > "$CFG/config.toml.bak-loose"
chmod 644 "$CFG/config.toml.bak-loose"
set +e
out=$(np_config_backup_mode "$CFG/config.toml")
rc=$?
set -e
[ "$rc" = 1 ] || fail "a looser config backup was accepted"
printf '%s\n' "$out" | grep -q 'chmod 640' || fail "the backup mode fix was not printed"
grep -q 'np_backup_config' "$ROOT/install" || fail "install does not back up an existing config"

echo "70. transcripts and the JSON summary hide secret values"
masked=$(printf '%s\n' \
	'fetch https://alice:s3cret@proxy.example:8080/file' \
	'password = "s3cret"' \
	'web.token = abc' \
	'minPasswordLength = 8' \
	'sudo needs a password' | np_redact_proxy)
printf '%s\n' "$masked" | grep -q 's3cret' && fail "a secret survived the transcript filter"
printf '%s\n' "$masked" | grep -q '(redacted)@proxy.example:8080' || fail "the proxy host was not kept"
printf '%s\n' "$masked" | grep -q 'password = "(redacted)"' || fail "a password setting was not masked"
printf '%s\n' "$masked" | grep -q 'web.token = "(redacted)"' || fail "a token setting was not masked"
printf '%s\n' "$masked" | grep -q 'minPasswordLength = 8' || fail "a length setting was masked"
printf '%s\n' "$masked" | grep -q 'sudo needs a password' || fail "the word password was masked in a sentence"
JSONDIR=$SCRATCH/json-secret
mkdir -p "$JSONDIR"
NP_JSON=1 NP_HERE=$JSONDIR NP_PHASE_ROWS=$'password = "s3cret"|1' \
	np_write_run_json upgrade ok 0 >/dev/null
json=$(ls -t "$JSONDIR"/logs/upgrade-*.json | head -n 1)
grep -q 's3cret' "$json" && fail "the JSON summary contains a secret"
grep -q '(redacted)' "$json" || fail "the JSON summary did not redact the phase name"

echo "71. a checksum signature must come from the embedded release key"
[ "$NP_RELEASE_FINGERPRINT" = "B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32" ] || fail "the embedded fingerprint is not the published release key"
# A mock gpg that reports the real release key as the signer.
FPGPG=$SCRATCH/gpg-fp
cat > "$FPGPG" << 'EOF'
#!/bin/sh
s=${MOCK_SIGNER:-B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32}
printf '%s\n' "[GNUPG:] VALIDSIG ${MOCK_SUBKEY:-$s} 2026-11-05 1793845069 0 4 0 1 8 00 $s"
exit 0
EOF
chmod +x "$FPGPG"
FPSUM=$SCRATCH/fp-sums
printf 'abc  nextPYP.sif\n' > "$FPSUM"
printf 'sig\n' > "$FPSUM.asc"
out=$(NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'manifest signature verified' || fail "a signature from the release key was not verified"
printf '%s\n' "$out" | grep -q 'No release fingerprint' && fail "the embedded fingerprint was not used by default"
out=$(MOCK_SUBKEY=1111111111111111111111111111111111111111 NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'manifest signature verified' || fail "a signature by a subkey of the release key was not accepted"
set +e
out=$(MOCK_SIGNER=AABBCCDDEEFF00112233445566778899AABBCCDD NP_GPG=$FPGPG np_verify_signature "$FPSUM" 2>&1)
rc=$?
set -e
[ "$rc" = 5 ] || fail "a signature from a foreign key exited $rc, expected 5"
printf '%s\n' "$out" | grep -q 'unexpected key' || fail "a foreign signing key was not named"
out=$(PYP_RELEASE_FINGERPRINT= MOCK_SIGNER=AABBCCDDEEFF00112233445566778899AABBCCDD NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'AABBCCDDEEFF00112233445566778899AABBCCDD' || fail "with no embedded fingerprint the signer fingerprint was not printed"
export MOCK_SIGNER=AABBCCDDEEFF00112233445566778899AABBCCDD
set +e
out=$(PYP_RELEASE_FINGERPRINT=00112233445566778899AABBCCDDEEFF00112233 NP_GPG=$FPGPG np_verify_signature "$FPSUM" 2>&1)
rc=$?
set -e
[ "$rc" = 5 ] || fail "an unexpected signing key exit was $rc, expected 5"
printf '%s\n' "$out" | grep -q 'unexpected key' || fail "an unexpected signing key was not named"
out=$(PYP_RELEASE_FINGERPRINT='aa bb cc dd ee ff 00 11 22 33 44 55 66 77 88 99 aa bb cc dd' NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'manifest signature verified' || fail "the embedded fingerprint was not accepted"
printf '%s\n' "$out" | grep -q 'No release fingerprint' && fail "a matched fingerprint was described as missing"
out=$(PYP_RELEASE_FINGERPRINT='DEADBEEF,AABBCCDDEEFF00112233445566778899AABBCCDD' NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'manifest signature verified' || fail "a key still accepted during rotation was refused"
rm -f "$FPSUM.asc"
out=$(NP_GPG=$FPGPG np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'not verified (no signature published)' || fail "a missing signature was not named"
printf 'sig\n' > "$FPSUM.asc"
out=$(NP_GPG=$SCRATCH/no-such-gpg np_verify_signature "$FPSUM")
printf '%s\n' "$out" | grep -q 'not verified (gpg missing)' || fail "a missing gpg was not named"
unset MOCK_SIGNER
# Real gpg: a signature from a key that is not the release key is refused even
# when its public key is the only one in the keyring, and a keyring without the
# signer names NO_PUBKEY rather than a generic rejection.
if command -v gpg >/dev/null 2>&1; then
	RK=$SCRATCH/realkey
	mkdir -p "$RK/home" && chmod 700 "$RK/home"
	gpg --homedir "$RK/home" --batch --quiet --pinentry-mode loopback --passphrase '' \
		--quick-generate-key 'test signer <test@example.invalid>' ed25519 sign 1d 2>/dev/null
	gpg --homedir "$RK/home" --batch --quiet --export > "$RK/nextpyp-archive-keyring.gpg"
	printf 'abc  nextPYP.sif\n' > "$RK/SHA256SUMS"
	gpg --homedir "$RK/home" --batch --quiet --pinentry-mode loopback --passphrase '' \
		--detach-sign --armor -o "$RK/SHA256SUMS.asc" "$RK/SHA256SUMS"
	set +e
	out=$(np_verify_signature "$RK/SHA256SUMS" 2>&1)
	rc=$?
	set -e
	[ "$rc" = 5 ] || fail "a real signature from a foreign key exited $rc, expected 5"
	printf '%s\n' "$out" | grep -q 'unexpected key' || fail "a real foreign signature was not refused by fingerprint"
	# Same signature checked against the published keyring, which lacks the signer.
	cp /dev/null "$RK/empty-keyring.gpg"
	set +e
	out=$(PYP_RELEASE_KEYRING=$RK/empty-keyring.gpg PYP_REQUIRE_SIGNATURE=true np_verify_signature "$RK/SHA256SUMS" 2>&1)
	rc=$?
	set -e
	[ "$rc" = 5 ] || fail "a signature with no public key exited $rc, expected 5"
	printf '%s\n' "$out" | grep -q 'signing key is not available' || fail "a missing public key was not named"
	# A signing subkey: the embedded fingerprint is the primary key's, the signer is the subkey.
	tfpr=$(gpg --homedir "$RK/home" --batch --list-keys --with-colons | awk -F: '$1=="fpr"{print $10; exit}')
	gpg --homedir "$RK/home" --batch --quiet --pinentry-mode loopback --passphrase '' --quick-add-key "$tfpr" ed25519 sign 1d 2>/dev/null
	gpg --homedir "$RK/home" --batch --quiet --export > "$RK/nextpyp-archive-keyring.gpg"
	subfpr=$(gpg --homedir "$RK/home" --batch --list-keys --with-colons --with-subkey-fingerprints | awk -F: '$1=="fpr"{f=$10} END{print f}')
	gpg --homedir "$RK/home" --batch --quiet --pinentry-mode loopback --passphrase '' \
		--detach-sign --armor --local-user "${subfpr}!" -o "$RK/SHA256SUMS.asc" --yes "$RK/SHA256SUMS" 2>/dev/null
	out=$(PYP_RELEASE_FINGERPRINT=$tfpr np_verify_signature "$RK/SHA256SUMS" 2>&1) || fail "a real subkey signature was refused: $out"
	printf '%s\n' "$out" | grep -q 'manifest signature verified' || fail "a real subkey signature was not verified against the primary fingerprint"
	rm -rf "$RK"
fi
grep -q 'Installer SHA-256' "$ROOT/install" || fail "install --check does not print its own hash"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/release-installer-hash.sh" | grep -Eq '^[0-9a-f]{64}' || fail "the installer hash script did not print a hash"

echo "72. drain is the default only when a job's container does not retry"
NP_JOB_SOURCE=nextpyp NP_JOB_LINES=$'JOB\trunning\t/containers/pyp-1.2.0.sif\trefine' np_jobs_need_drain && fail "a container that retries forced drain"
NP_JOB_SOURCE=nextpyp PYP_NO_RETRY_CONTAINERS=pyp-1.2.0.sif \
	NP_JOB_LINES=$'JOB\trunning\t/containers/pyp-1.2.0.sif\trefine' np_jobs_need_drain || fail "a listed container did not force drain"
[ "$NP_NO_RETRY_HITS" = "pyp-1.2.0.sif" ] || fail "the listed container was $NP_NO_RETRY_HITS"
NP_JOB_SOURCE=nextpyp NP_JOB_LINES=$'JOB\trunning\t\tlegacy' np_jobs_need_drain || fail "a job with no container did not force drain"
printf '%s\n' "$NP_NO_RETRY_HITS" | grep -q 'live container' || fail "the unpinned job was not named"
NP_JOB_SOURCE=squeue NP_JOB_LINES="" np_jobs_need_drain || fail "an unnamed job list did not force drain"
NP_JOB_SOURCE=nextpyp PYP_NO_RETRY_CONTAINERS=pyp-0.9.0.sif \
	NP_JOB_LINES=$'JOB\trunning\t/containers/pyp-1.2.0.sif\tnew\nJOB\trunning\t/containers/pyp-0.9.0.sif\told' \
	np_jobs_need_drain || fail "one old container among new ones did not force drain"
printf '%s\n' "$NP_NO_RETRY_HITS" | grep -q 'pyp-0.9.0.sif' || fail "the old container was not named"
printf '%s\n' "$NP_NO_RETRY_HITS" | grep -q 'pyp-1.2.0.sif' && fail "a retrying container was named as lacking the retry"

echo "73. the hourly prune timer is written only when asked"
PT=$SCRATCH/prune-timer
( unset PYP_PRUNE_TIMER; np_write_prune_timer "$PT" /opt/nextpyp/nextpyp alice )
[ ! -e "$PT/nextPYP-prune.timer" ] || fail "a prune timer was written without being asked"
PYP_PRUNE_TIMER=true np_write_prune_timer "$PT" /opt/nextpyp/nextpyp alice
grep -q 'OnCalendar=hourly' "$PT/nextPYP-prune.timer" || fail "the prune timer is not hourly"
grep -q 'prune --when-idle' "$PT/nextPYP-prune.service" || fail "the prune timer does not wait until idle"
grep -q 'User=alice' "$PT/nextPYP-prune.service" || fail "the prune timer does not run as the administrator"
grep -q 'PYP_PRUNE_TIMER' "$ROOT/install" || fail "install does not offer the prune timer"

echo "74. doctor prints the configuration summary and hides a secret in it"
SUMCMD=$SCRATCH/summary-cmd
cat > "$SUMCMD" << 'EOF'
#!/bin/sh
printf '%s\n' 'host: 127.0.0.1' 'auth: login' 'password = "s3cret"'
EOF
chmod +x "$SUMCMD"
out=$(NP_SUMMARY=$SUMCMD np_doctor_summary)
printf '%s\n' "$out" | grep -q 'host: 127.0.0.1' || fail "the configuration summary omitted the host"
printf '%s\n' "$out" | grep -q 'auth: login' || fail "the configuration summary omitted authentication"
printf '%s\n' "$out" | grep -q 's3cret' && fail "the configuration summary showed a secret"
printf '%s\n' "$out" | grep -q '(redacted)' || fail "the configuration summary did not mask the secret"
cat > "$SUMCMD" << 'EOF'
#!/bin/sh
echo 'config failed' >&2
exit 1
EOF
set +e
out=$(NP_SUMMARY=$SUMCMD np_doctor_summary)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a failed configuration summary was accepted"
printf '%s\n' "$out" | grep -q 'summary failed' || fail "a failed configuration summary was not named"
grep -q '"summary"' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/cli.kt" || fail "the website command has no summary"

echo "75. the container download status is host-written and read-only"
FS=$SCRATCH/fetch-status
mkdir -p "$FS"
NP_HERE=$FS NP_SHARED_EXEC=$FS np_write_fetch_status downloading 10 100 ""
status=$FS/containers/fetch-status.json
[ -f "$status" ] || fail "the download status was not written"
[ "$(stat -c '%a' -- "$status")" = "444" ] || fail "the download status mode was $(stat -c '%a' -- "$status")"
out=$(NP_HERE=$FS NP_SHARED_EXEC=$FS np_fetch_status_show)
printf '%s\n' "$out" | grep -q 'downloading' || fail "the download state was not shown"
printf '%s\n' "$out" | grep -q '10 of 100' || fail "the download progress was not shown"
STALE=$SCRATCH/fetch-stale
mkdir -p "$STALE/containers/.staging/1.2.0" "$STALE"
printf 'version = "1.2.0"\n' > "$STALE/installed.toml"
NP_HERE=$STALE NP_SHARED_EXEC=$STALE NP_CONTAINERS=$STALE/containers np_write_fetch_status downloading 0 1000 ""
dd if=/dev/zero of="$STALE/containers/.staging/1.2.0/pyp.sif.partial" bs=1 count=400 status=none
out=$(NP_HERE=$STALE NP_SHARED_EXEC=$STALE NP_CONTAINERS=$STALE/containers np_fetch_status_show 2>"$STALE/err")
printf '%s\n' "$out" | grep -q '400 of 1000' || fail "a frozen status ignored the partial file: $out"
[ ! -s "$STALE/err" ] || fail "fetch-status printed errors while publishing: $(cat "$STALE/err")"
grep -q '"bytes": 400' "$STALE/containers/fetch-status.json" || fail "fetch-status did not record the partial size: $(cat "$STALE/containers/fetch-status.json")"
LOCKED=$SCRATCH/fetch-locked
mkdir -p "$LOCKED/containers/.staging/1.2.0"
printf 'version = "1.2.0"\n' > "$LOCKED/installed.toml"
printf '{\n  "state": "downloading",\n  "bytes": 0,\n  "total": 1000,\n  "error": ""\n}\n' > "$LOCKED/containers/fetch-status.json"
dd if=/dev/zero of="$LOCKED/containers/.staging/1.2.0/pyp.sif.partial" bs=1 count=400 status=none
chmod 555 "$LOCKED/containers"
set +e
out=$(NP_HERE=$LOCKED NP_SHARED_EXEC=$LOCKED NP_CONTAINERS=$LOCKED/containers np_fetch_status_show 2>"$LOCKED/show.err")
NP_HERE=$LOCKED NP_SHARED_EXEC=$LOCKED NP_CONTAINERS=$LOCKED/containers np_write_fetch_status downloading 400 1000 "" >"$LOCKED/write.out" 2>"$LOCKED/write.err"
NP_HERE=$LOCKED NP_SHARED_EXEC=$LOCKED NP_CONTAINERS=$LOCKED/containers np_checksum_status pyp.sif 10 100 >"$LOCKED/sum.out" 2>"$LOCKED/sum.err"
set -e
chmod 755 "$LOCKED/containers"
printf '%s\n' "$out" | grep -q '400 of 1000' || fail "a read-only containers dir hid the partial size: $out"
[ ! -s "$LOCKED/show.err" ] || fail "watch printed publish errors: $(cat "$LOCKED/show.err")"
[ ! -s "$LOCKED/write.err" ] || fail "status write printed errors: $(cat "$LOCKED/write.err")"
[ ! -s "$LOCKED/sum.err" ] || fail "checksum status printed errors: $(cat "$LOCKED/sum.err")"
grep -q '.fetch-status.XXXXXX' "$ROOT/lib/nextpyp-ops.sh" && fail "status is still staged inside containers/"
NP_PROGRESS_SHOWN=0 NP_PROGRESS_WIDTH=0 np_progress_redraw "container checksum: one" >/dev/null
redraw=$(NP_PROGRESS_SHOWN=1 NP_PROGRESS_WIDTH=40 np_progress_redraw "container checksum: two" 2>&1 >/dev/null)
printf '%s' "$redraw" | grep -F -q "$(printf '\033[1A')" || fail "a repeated status line did not move up: $(printf '%s' "$redraw" | od -An -tx1)"
grep -q 'NP_FETCH_REDRAW=1' "$ROOT/lib/nextpyp-phase2.sh" || fail "fetch-status --watch does not redraw one line"
grep -q 'rm -f "$dir/.done"' "$ROOT/lib/nextpyp-phase2.sh" || fail "the download no longer clears a leftover .done"
spec=$(np_fetch_status_bind "$FS/containers")
[ "$spec" = "$status:$status:ro" ] || fail "the download status bind was '$spec'"
NP_HERE=$FS NP_SHARED_EXEC=$FS np_write_fetch_status failed 10 100 "disk full"
set +e
out=$(NP_HERE=$FS NP_SHARED_EXEC=$FS np_doctor_fetch_status)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a failed download was accepted"
printf '%s\n' "$out" | grep -q 'disk full' || fail "the download error was not shown"
NP_HERE=$FS NP_SHARED_EXEC=$FS np_write_fetch_status verified 100 100 ""
NP_HERE=$FS NP_SHARED_EXEC=$FS np_doctor_fetch_status

echo "75b. fetch-status heals a stuck verifying bar after publish"
HEAL=$SCRATCH/fetch-heal
mkdir -p "$HEAL/containers"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$HEAL" > "$HEAL/installed.toml"
printf 'published-container\n' > "$HEAL/containers/pyp-1.2.0.sif"
ln -sfn pyp-1.2.0.sif "$HEAL/containers/pyp.sif"
printf 'match abc 20 1\n' > "$HEAL/containers/pyp-1.2.0.sif.sha256"
cat > "$HEAL/containers/fetch-status.json" << 'EOF'
{
  "state": "verifying",
  "bytes": 46944088064,
  "total": 46944088064,
  "error": ""
}
EOF
chmod 0444 "$HEAL/containers/fetch-status.json"
out=$(NP_HERE=$HEAL NP_SHARED_EXEC=$HEAL NP_CONTAINERS=$HEAL/containers np_fetch_status_show)
printf '%s\n' "$out" | grep -q 'verified' || fail "a stuck verifying status was not healed: $out"
grep -q '"state": "verified"' "$HEAL/containers/fetch-status.json" || fail "heal did not rewrite fetch-status.json"

rm -f "$status"
out=$(NP_HERE=$FS NP_SHARED_EXEC=$FS np_fetch_status_show)
printf '%s\n' "$out" | grep -q 'No container download is recorded' || fail "a missing download status was not named"
spec=$(np_fetch_status_bind "$FS/containers")
[ -z "$spec" ] || fail "a missing download status produced a bind"
grep -q 'np_fetch_status_bind' "$ROOT/nextpyp" || fail "start does not bind the download status"

echo "75b. the download stores the container size so the remainder is known"
SIZEHDR=$SCRATCH/headers-size
printf 'HTTP/1.1 200 OK\r\nContent-Length: 47244640256\r\nAccept-Ranges: bytes\r\n' > "$SIZEHDR"
assert_eq "$(NP_HEADERS=$SIZEHDR np_remote_size https://nextpyp.app/files/pyp/1/pyp.sif)" "47244640256"
printf 'HTTP/1.1 206 Partial Content\r\nContent-Length: 1\r\nContent-Range: bytes 0-0/5000\r\n' > "$SIZEHDR"
assert_eq "$(NP_HEADERS=$SIZEHDR np_remote_size https://nextpyp.app/files/pyp/1/pyp.sif)" "5000"
printf 'HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\n' > "$SIZEHDR"
NP_HERE=$FS NP_SHARED_EXEC=$FS np_write_fetch_status downloading 10 47244640256 ""
assert_eq "$(NP_HEADERS=$SIZEHDR NP_HERE=$FS NP_SHARED_EXEC=$FS np_fetch_expected_bytes https://nextpyp.app/files/pyp/1/pyp.sif "")" "47244640256"
LOCAL=$SCRATCH/local-pyp.sif
printf 'container\n' > "$LOCAL"
assert_eq "$(NP_HERE=$FS NP_SHARED_EXEC=$FS np_fetch_expected_bytes "" "$LOCAL")" "$(stat -c '%s' "$LOCAL")"
grep -q 'np_fetch_expected_bytes' "$ROOT/lib/nextpyp-phase2.sh" || fail "the container download does not record its size"
unset NP_HEADERS

echo "76. the CLI installer keeps a versioned container behind pyp.sif"
CLI=$SCRATCH/cli-layout
mkdir -p "$CLI/bin" "$CLI/home" "$CLI/work"
cat > "$CLI/bin/wget" << 'EOF'
#!/bin/sh
if [ "$1" = "--help" ]; then
	echo "wget help"
	exit 0
fi
dest=""
prev=""
for a in "$@"; do
	if [ "$prev" = "-O" ]; then
		dest=$a
	fi
	prev=$a
done
if [ -e "$dest" ]; then
	chmod u+w "$dest" || true
fi
printf 'container-bytes\n' > "$dest"
EOF
chmod +x "$CLI/bin/wget"
sed 's/__TARGET_VERSION__/1.2.0/' "$ROOT/install-cli" > "$CLI/install-cli"
chmod +x "$CLI/install-cli"
( umask 022; cd "$CLI/work" && HOME="$CLI/home" PATH="$CLI/bin:$PATH" sh "$CLI/install-cli" >"$SCRATCH/cli-layout.out" )
[ -f "$CLI/work/pyp-1.2.0.sif" ] || fail "the CLI installer did not write a versioned container"
[ "$(readlink "$CLI/work/pyp.sif")" = "pyp-1.2.0.sif" ] || fail "pyp.sif does not point at the versioned container"
[ "$(stat -c '%a' -- "$CLI/work/pyp-1.2.0.sif")" = "444" ] || fail "the versioned container mode was $(stat -c '%a' -- "$CLI/work/pyp-1.2.0.sif")"
printf 'legacy\n' > "$CLI/work/pyp.sif.new"
rm -f "$CLI/work/pyp.sif"
mv "$CLI/work/pyp.sif.new" "$CLI/work/pyp.sif"
( umask 022; cd "$CLI/work" && HOME="$CLI/home" PATH="$CLI/bin:$PATH" sh "$CLI/install-cli" >"$SCRATCH/cli-layout2.out" )
[ "$(readlink "$CLI/work/pyp.sif")" = "pyp-1.2.0.sif" ] || fail "a second CLI install did not restore the symlink"
found=$(find "$CLI/work/.previous" -name pyp.sif | head -n 1)
[ -n "$found" ] || fail "the old pyp.sif was not kept"
[ "$(cat "$found")" = "legacy" ] || fail "the kept pyp.sif is not the old file"
grep -q 'pyp-1.2.0.sif' "$SCRATCH/cli-layout.out" || true
grep -q 'wget -O' "$ROOT/install-cli" && grep -q 'download "$here" "pyp.sif"' "$ROOT/install-cli" && fail "the CLI installer still writes the live pyp.sif"
grep -q 'web_shared_exec' "$ROOT/install-cli" || fail "install-cli does not resolve sharedExecDir from installed.toml"
WEB=$SCRATCH/cli-web-nested
CLIA=$SCRATCH/cli-adopt
rm -rf "$WEB" "$CLIA"
mkdir -p "$WEB/nested/sharedExec/containers" "$WEB/cli" "$CLIA" "$CLIA/bin" "$CLIA/home"
printf 'payload\n' > "$WEB/nested/sharedExec/containers/pyp.sif"
printf 'version = "1.2.0"\nsharedExecDir = "%s"\n' "$WEB/nested/sharedExec" > "$WEB/installed.toml"
printf '#!/bin/sh\nexit 0\n' > "$WEB/cli/launcher"
chmod +x "$WEB/cli/launcher"
cp "$CLI/bin/wget" "$CLIA/bin/wget"
sed 's/__TARGET_VERSION__/1.2.0/' "$ROOT/install-cli" > "$CLIA/install-cli"
chmod +x "$CLIA/install-cli"
( umask 022; cd "$CLIA" && HOME="$CLIA/home" PATH="$CLIA/bin:$PATH" PYP_WEB_INSTALL=$WEB sh "$CLIA/install-cli" >"$SCRATCH/cli-adopt.out" )
[ "$(readlink "$CLIA/pyp.sif")" = "$WEB/nested/sharedExec/containers/pyp.sif" ] \
	|| fail "install-cli did not adopt the nested sharedExec container: $(readlink "$CLIA/pyp.sif" 2>/dev/null || true)"
grep -q "Sharing the web install container at $WEB/nested/sharedExec/containers/pyp.sif" "$SCRATCH/cli-adopt.out" \
	|| fail "install-cli did not name the nested container path"

echo "77. a marked secret is not saved in the pending configuration"
np_config_key_is_secret sendmail
np_config_key_is_secret web.sendmail
np_config_key_is_secret web.password
if np_config_key_is_secret minPasswordLength; then
	fail "a password length was treated as a secret"
fi
PEND=$SCRATCH/pending-cfg
mkdir -p "$PEND"
NP_HERE=$PEND NP_LOCAL=$PEND NP_USER_NAME=alice np_pending_config_put host 127.0.0.1 >/dev/null
pending=$PEND/pending/config.toml
grep -q '# user = alice' "$pending" || fail "the pending file did not record who saved it"
grep -q '# time = ' "$pending" || fail "the pending file did not record when it was saved"
grep -q 'host = "127.0.0.1"' "$pending" || fail "the pending setting was not saved"
[ "$(stat -c '%a' -- "$pending")" = "644" ] || fail "the pending file mode was $(stat -c '%a' -- "$pending")"
set +e
out=$(NP_HERE=$PEND NP_LOCAL=$PEND np_pending_config_put sendmail /usr/sbin/sendmail 2>&1)
rc=$?
set -e
[ "$rc" = 8 ] || fail "a secret pending setting exit was $rc, expected 8"
printf '%s\n' "$out" | grep -q 'cannot be saved' || fail "a secret pending setting was not refused"
if grep -q 'sendmail' "$pending"; then
	fail "the secret was written into the pending file"
fi
printf 'password = "s3cret"\n' >> "$pending"
set +e
out=$(NP_HERE=$PEND NP_LOCAL=$PEND np_pending_config_warn)
rc=$?
set -e
[ "$rc" = 1 ] || fail "a secret already in the pending file was accepted"
printf '%s\n' "$out" | grep -q 'contains a secret' || fail "the pending secret was not named"

echo "78. a configuration diff hides secret values"
DIFF=$SCRATCH/config-diff
mkdir -p "$DIFF"
cat > "$DIFF/current.toml" << 'EOF'
host = "127.0.0.1"
sendmail = "/usr/sbin/old"
port = "8080"
EOF
cat > "$DIFF/pending.toml" << 'EOF'
host = "0.0.0.0"
sendmail = "/usr/sbin/new"
scratch = "/tmp"
EOF
out=$(NP_HERE=$DIFF np_config_diff "$DIFF/current.toml" "$DIFF/pending.toml")
printf '%s\n' "$out" | grep -q 'host: "127.0.0.1" -> "0.0.0.0"' || fail "the host change was not shown"
printf '%s\n' "$out" | grep -q 'scratch added: "/tmp"' || fail "the added setting was not shown"
printf '%s\n' "$out" | grep -q 'port removed: "8080"' || fail "the removed setting was not shown"
printf '%s\n' "$out" | grep -q 'sendmail changed (value hidden)' || fail "the secret change was not named"
if printf '%s\n' "$out" | grep -q '/usr/sbin/'; then
	fail "the configuration diff showed a secret value"
fi
grep -q 'np_config_diff' "$ROOT/nextpyp" || fail "nextpyp has no config diff"

echo "79. install.env records the choices already made and not the download folder"
REC=$SCRATCH/record.env
printf 'PYP_USER=nextpyp\n' > "$REC"
PYP_STORAGE=/data/store PYP_SCRATCH=/data/scratch PYP_ADMIN=alice PYP_ADMIN_GROUP=dukeusers \
	PYP_NV=true PYP_DIST=/tmp/one-time PYP_BACKUP_DB='$(echo bad)' \
	np_record_install_choices "$REC"
grep -q '^PYP_STORAGE=/data/store$' "$REC" || fail "storage was not recorded"
grep -q '^PYP_SCRATCH=/data/scratch$' "$REC" || fail "scratch was not recorded"
grep -q '^PYP_ADMIN=alice$' "$REC" || fail "the administrator was not recorded"
grep -q '^PYP_ADMIN_GROUP=dukeusers$' "$REC" || fail "the admin group was not recorded"
grep -q '^PYP_NV=true$' "$REC" || fail "the GPU choice was not recorded"
if grep -q 'PYP_DIST' "$REC"; then
	fail "the one-time download folder was recorded"
fi
if grep -q 'PYP_BACKUP_DB' "$REC"; then
	fail "a shell value was recorded"
fi
PYP_STORAGE=/other np_record_install_choices "$REC"
count=$(grep -c '^PYP_STORAGE=' "$REC")
[ "$count" = 1 ] || fail "storage was recorded twice"
grep -q 'np_record_install_choices' "$ROOT/install" || fail "install does not record its choices"

echo "80. the operations page is linked from nextpyp and the start toctree"
grep -q 'https://nextpyp.app/docs/start/operate.html' "$ROOT/nextpyp" || fail "nextpyp does not point at the operations page"
PYDOCS=$(cd "$ROOT/../.." && pwd)/pyp/docs/start
[ -f "$PYDOCS/operate.rst" ] || fail "the operations page is missing"
grep -q '^   operate$' "$PYDOCS/index.rst" || fail "the start toctree does not list operate"

echo "81. the security page is linked from the install page and the start toctree"
PYDOCS=$(cd "$ROOT/../.." && pwd)/pyp/docs/start
[ -f "$PYDOCS/security.rst" ] || fail "the security page is missing"
grep -q ':doc:`security`' "$PYDOCS/install.rst" || fail "the install page does not link the security page"
grep -q '^   security$' "$PYDOCS/index.rst" || fail "the start toctree does not list security"

echo "82. troubleshooting quotes the installer messages that already exist"
HELP=$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst
for line in \
	"cannot open" \
	"This host already has nextPYP" \
	"Removed stale socket" \
	"The compute container did not see the GPU." \
	"outside the trusted list" \
	"mounted nosuid"
do
	grep -q "$line" "$HELP" || fail "troubleshooting is missing: $line"
done

echo "83. the changelog lists the upgrade command and the new pages"
CHANGELOG=$(cd "$ROOT/../.." && pwd)/pyp/docs/about/changelog.rst
grep -q 'nextpyp upgrade' "$CHANGELOG" || fail "the changelog does not mention nextpyp upgrade"
grep -q '/start/upgrade' "$CHANGELOG" || fail "the changelog does not link the upgrade page"
grep -q '/start/operate' "$CHANGELOG" || fail "the changelog does not link the operations page"
grep -q '/start/security' "$CHANGELOG" || fail "the changelog does not link the security page"

echo "84. the backup page is in the start toctree and names the snapshot commands"
PYDOCS=$(cd "$ROOT/../.." && pwd)/pyp/docs/start
[ -f "$PYDOCS/backup-restore.rst" ] || fail "the backup page is missing"
grep -q '^   backup-restore$' "$PYDOCS/index.rst" || fail "the start toctree does not list backup-restore"
grep -q 'nextpyp backup-db' "$PYDOCS/backup-restore.rst" || fail "the backup page does not name backup-db"
grep -q 'rollback --with-db' "$PYDOCS/backup-restore.rst" || fail "the backup page does not name rollback --with-db"
grep -q ':doc:`backup-restore`' "$PYDOCS/upgrade.rst" || fail "the upgrade page does not link the backup page"

echo "85. the security page names which account does what"
grep -q 'Which user runs what' "$PYDOCS/security.rst" || fail "the security page has no account table"
grep -q 'PYP_ADMIN_GROUP' "$PYDOCS/security.rst" || fail "the account table does not name the admin group"
grep -q 'Service account' "$PYDOCS/security.rst" || fail "the account table does not name the service account"

echo "86. the offline page names PYP_DIST and is linked from the install page"
# Offline / package / Ansible install pages are temporarily unpublished (:orphan:).
# Keep the offline page file and its content checks; do not require hub links.
[ -f "$PYDOCS/install-offline.rst" ] || fail "the offline page is missing"
grep -q 'PYP_DIST=/path/to/release ./install' "$PYDOCS/install-offline.rst" || fail "the offline page does not show PYP_DIST"
grep -q 'PYP_DIST' "$PYDOCS/security.rst" || fail "the security page does not name PYP_DIST"

echo "87. the SLURM page names the GPU smoke check"
grep -q 'nosuid' "$PYDOCS/linked-users.rst" || fail "the linked-users page does not name the nosuid refusal"
grep -q 'The compute container did not see the GPU.' "$PYDOCS/attach-slurm.rst" || fail "the SLURM page does not name the GPU smoke check"

echo "88. the remote-access page names the trusted-proxy list"
grep -q 'web.trustedProxies' "$PYDOCS/enable-remote-access.rst" || fail "the remote-access page does not name trustedProxies"
grep -q 'outside the trusted list' "$PYDOCS/enable-remote-access.rst" || fail "the remote-access page does not quote the doctor warning"
grep -q ':doc:`security`' "$PYDOCS/enable-remote-access.rst" || fail "the remote-access page does not link the security page"

echo "89. the linked-users page names the user-add refusals"
grep -q 'cannot open' "$PYDOCS/linked-users.rst" || fail "the linked-users page does not name the shared-folder refusal"
grep -q 'nosuid' "$PYDOCS/linked-users.rst" || fail "the linked-users page does not name the nosuid refusal"
grep -q 'web.trustedProxies' "$PYDOCS/enable-remote-access.rst" || fail "the remote-access page does not name the trusted-proxy list"
grep -q ':doc:`enable-remote-access`' "$PYDOCS/security.rst" || fail "the security page does not link remote access"

echo "90. the configuration reference explains diff, backups, and a world-readable secret"
REF=$(cd "$ROOT/../.." && pwd)/pyp/docs/reference/config.rst
grep -q 'nextpyp config diff' "$REF" || fail "the configuration reference does not name config diff"
grep -q 'config.toml.bak-' "$REF" || fail "the configuration reference does not name config backups"
grep -q 'chmod 640' "$REF" || fail "the configuration reference does not name chmod 640"

echo "91. the CLI install page describes the versioned container"
CLI=$(cd "$ROOT/../.." && pwd)/pyp/docs/cli/installation.rst
grep -q 'pyp-<version>.sif' "$CLI" || fail "the CLI page does not name the versioned container"
grep -q '.previous/' "$CLI" || fail "the CLI page does not name the folder the old container is moved to"
grep -q '0444' "$CLI" || fail "the CLI page does not name the container mode"

echo "92. the upgrade page upgrades with nextpyp upgrade, and the install page does not re-run the installer"
grep -q 'nextpyp upgrade 0.7.6' "$PYDOCS/upgrade.rst" || fail "the upgrade page does not show nextpyp upgrade"
grep -q 'Nothing to do' "$PYDOCS/upgrade.rst" || fail "the upgrade page does not name the nothing-to-do message"
if grep -q 'systemctl stop nextPYP' "$PYDOCS/install.rst"; then
	fail "the install page still says to stop the service and rerun the installer"
fi

echo "93. the move page says installed.toml is read before config.toml"
[ -f "$PYDOCS/move-server.rst" ] || fail "the move page is missing"
grep -q '^   move-server$' "$PYDOCS/index.rst" || fail "the start toctree does not list move-server"
grep -q 'installed.toml' "$PYDOCS/move-server.rst" || fail "the move page does not name installed.toml"
grep -q 'localDir' "$PYDOCS/move-server.rst" || fail "the move page does not name localDir"
grep -q ':doc:`move-server`' "$PYDOCS/backup-restore.rst" || fail "the backup page does not link the move page"

echo "94. the release page names the notes script and the installer hash"
REL=$(cd "$ROOT/../.." && pwd)/pyp/docs/dump/releases.rst
grep -q 'scripts/release-notes.sh' "$REL" || fail "the release page does not name release-notes.sh"
grep -q 'scripts/release-installer-hash.sh' "$REL" || fail "the release page does not name the installer hash script"
if grep -q 'TODO: be more detailed' "$REL"; then
	fail "the release page still has the build TODO"
fi

echo "95. the docs coverage check names every installer setting and command"
sh "${NP_RELEASE_SCRIPTS:-$ROOT/../scripts}/docs-coverage.sh" >/dev/null

echo "96. install --help names the install, upgrade, operate, and security pages"
help=$(sh "$ROOT/install" --help)
printf '%s\n' "$help" | grep -q 'https://nextpyp.app/docs/start/install-web.html' || fail "install --help does not name the install page"
printf '%s\n' "$help" | grep -q 'https://nextpyp.app/docs/start/upgrade.html' || fail "install --help does not name the upgrade page"
printf '%s\n' "$help" | grep -q 'https://nextpyp.app/docs/start/operate.html' || fail "install --help does not name the operations page"
printf '%s\n' "$help" | grep -q 'https://nextpyp.app/docs/start/security.html' || fail "install --help does not name the security page"

echo "97. install keeps the program file after copying it into the binaries directory"
if grep -q 'HACKHACK' "$ROOT/install"; then
	fail "install still ignores a failed delete"
fi
if grep -q 'rm "\$here/\$1"' "$ROOT/install"; then
	fail "install still deletes the program file from the install directory"
fi

echo "98. uninstall keeps database snapshots unless purge is confirmed"
TREE=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-purge.XXXXXX")
mkdir -p "$TREE/local/db.manual-1" "$TREE/shared" "$TREE/sharedExec" "$TREE/workflows"
printf 'cfg' > "$TREE/sharedExec/config.toml"
printf 'old' > "$TREE/local/db.manual-1/mongod.lock"
printf 'flow' > "$TREE/workflows/a.toml"
printf 'keep\n' > "$TREE/uninstall"
if NP_UNINSTALL_HERE="$TREE" sh "$ROOT/uninstall" --purge > "$TREE/refused" 2>&1; then
	fail "purge without a terminal succeeded"
fi
[ -f "$TREE/local/db.manual-1/mongod.lock" ] || fail "an unconfirmed purge deleted the snapshot"
[ -f "$TREE/sharedExec/config.toml" ] || fail "an unconfirmed purge deleted the configuration"
if NP_UNINSTALL_HERE="$TREE" NP_READ_LINE=no sh "$ROOT/uninstall" --purge > "$TREE/no" 2>&1; then
	fail "a wrong confirmation succeeded"
fi
[ -f "$TREE/workflows/a.toml" ] || fail "a wrong confirmation deleted workflows"
[ -f "$TREE/uninstall" ] || fail "an unconfirmed purge removed uninstall"
NP_UNINSTALL_HERE="$TREE" NP_READ_LINE=purge sh "$ROOT/uninstall" --purge > "$TREE/yes"
[ ! -f "$TREE/uninstall" ] || fail "a confirmed purge left uninstall"
[ ! -e "$TREE/local" ] || fail "a confirmed purge left local/"
[ ! -e "$TREE/shared" ] || fail "a confirmed purge left shared/"
[ ! -f "$TREE/sharedExec/config.toml" ] || fail "a confirmed purge left config.toml"
[ ! -e "$TREE/workflows" ] || fail "a confirmed purge left workflows"
rm -rf "$TREE"

echo "98b. a root purge removes service folders whose parent is not writable by that account"
TREE=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-purge-root.XXXXXX")
mkdir -p "$TREE/local" "$TREE/shared" "$TREE/sharedExec" "$TREE/bin"
printf 'cfg' > "$TREE/sharedExec/config.toml"
printf '#!/bin/sh\nif [ "$1" = "-u" ]; then shift 2; fi\nif [ "$1" = "test" ]; then exit 1; fi\nexec "$@"\n' > "$TREE/bin/sudo"
chmod 0755 "$TREE/bin/sudo"
PATH="$TREE/bin:$PATH" NP_WHOAMI=root NP_UNINSTALL_HERE="$TREE" NP_READ_LINE=purge \
	sh "$ROOT/uninstall" --purge > "$TREE/yes"
[ ! -e "$TREE/local" ] || fail "root purge left local/: $(cat "$TREE/yes")"
[ ! -e "$TREE/shared" ] || fail "root purge left shared/"
[ ! -f "$TREE/sharedExec/config.toml" ] || fail "root purge left config.toml"
rm -rf "$TREE"

echo "99. restorecon runs only when SELinux is enforcing"
GE=$SCRATCH/getenforce
RC=$SCRATCH/restorecon
RCLOG=$SCRATCH/restorecon.log
printf '#!/bin/sh\necho Permissive\n' > "$GE"
printf '#!/bin/sh\nprintf "%%s\\n" "$*" >> "%s"\n' "$RCLOG" > "$RC"
chmod +x "$GE" "$RC"
: > "$RCLOG"
NP_GETENFORCE=$GE NP_RESTORECON=$RC np_restorecon_if_enforcing /usr/bin/nextpyp
[ ! -s "$RCLOG" ] || fail "restorecon ran while SELinux is permissive"
printf '#!/bin/sh\necho Disabled\n' > "$GE"
NP_GETENFORCE=$GE NP_RESTORECON=$RC np_restorecon_if_enforcing /usr/bin/nextpyp
[ ! -s "$RCLOG" ] || fail "restorecon ran while SELinux is disabled"
printf '#!/bin/sh\necho Enforcing\n' > "$GE"
out=$(NP_GETENFORCE=$GE NP_RESTORECON=$RC np_restorecon_if_enforcing /usr/bin/nextpyp)
printf '%s\n' "$out" | grep -q 'Relabeling /usr/bin/nextpyp for SELinux.' || fail "the relabel was not announced"
grep -q '^-v /usr/bin/nextpyp$' "$RCLOG" || fail "restorecon was not run on the copy"
grep -q 'np_restorecon_if_enforcing' "$ROOT/install" || fail "install does not relabel copies"
grep -q '203/EXEC' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name 203/EXEC"

echo "100. the service unit limits restarts, and root logs include the journal"
grep -q 'StartLimitIntervalSec=60' "$ROOT/install" || fail "the unit has no start-limit interval"
grep -q 'StartLimitBurst=3' "$ROOT/install" || fail "the unit has no start-limit burst"
grep -q 'Run: nextpyp logs' "$ROOT/lib/nextpyp-ops.sh" || fail "a failed start still points at journalctl"
LOGTREE=$SCRATCH/logtree
mkdir -p "$LOGTREE/local/logs"
printf 'localDir = "%s/local"\n' "$LOGTREE" > "$LOGTREE/installed.toml"
printf '#!/bin/sh\nprintf "%%s\\n" "$*"\n' > "$SCRATCH/jctl"
chmod +x "$SCRATCH/jctl"
out=$(NP_HERE=$LOGTREE NP_EUID=0 NP_JOURNALCTL=$SCRATCH/jctl "$ROOT/nextpyp" logs)
printf '%s\n' "$out" | grep -q '^-u nextPYP -n 20 --no-pager$' || fail "root logs did not ask for the journal tail"
plain=$(NP_HERE=$LOGTREE "$ROOT/nextpyp" logs)
if printf '%s\n' "$plain" | grep -q 'systemd:'; then
	fail "logs printed the journal when not root"
fi

echo "101. doctor --path names the covering bind, and a loopback webhost is flagged for SLURM"
P=$SCRATCH/pathdoc
mkdir -p "$P/containers"
printf 'sif\n' > "$P/containers/pyp.sif"
printf "[pyp]\nbinds = ['/data', '/data/project']\n[web]\nwebhost = \"http://127.0.0.1:8080\"\n[slurm]\nhost = \"login\"\n" > "$P/config.toml"
out=$(NP_HERE=$P NP_SHARED_EXEC=$P np_doctor_bind_path /tmp/not-bound || true)
printf '%s\n' "$out" | grep -q 'bind: none' || fail "an unbound path was given a bind"
printf '%s\n' "$out" | grep -q 'The container cannot see this path. Add it to pyp.binds.' || fail "an unbound path was not explained"
APP=$SCRATCH/app-path
printf '#!/bin/sh\ncase "$*" in *"test -w"*) exit 1 ;; esac\nexit 0\n' > "$APP"
chmod +x "$APP"
out=$(NP_HERE=$P NP_SHARED_EXEC=$P NP_APPTAINER=$APP np_doctor_bind_path /data/project/a || true)
printf '%s\n' "$out" | grep -q 'bind: /data/project' || fail "the longest bind was not chosen"
printf '%s\n' "$out" | grep -q 'inside container: readable, not writable' || fail "the container access was not reported"
wh=$(NP_HERE=$P np_doctor_webhost || true)
printf '%s\n' "$wh" | grep -q 'web.webhost is http://127.0.0.1:8080, but SLURM is configured.' || fail "a loopback webhost was not flagged"
printf "[web]\nwebhost = \"http://compute.example:8080\"\n" > "$P/config.toml"
printf '#!/bin/sh\necho 200\n' > "$SCRATCH/curlok"
chmod +x "$SCRATCH/curlok"
wh=$(NP_HERE=$P NP_CURL=$SCRATCH/curlok np_doctor_webhost)
printf '%s\n' "$wh" | grep -q 'web.webhost: HTTP 200 from http://compute.example:8080' || fail "a reachable webhost was not reported"
grep -q 'doctor --path' "$ROOT/nextpyp" || fail "nextpyp has no doctor --path"

echo "102. a private or unknown domain is warned, and a public address is accepted"
RES=$SCRATCH/resolve
printf '#!/bin/sh\nprintf "10.1.2.3\\n"\n' > "$RES"
chmod +x "$RES"
out=$(NP_RESOLVE=$RES np_warn_private_domain lab.example || true)
printf '%s\n' "$out" | grep -q 'lab.example resolves to a private address.' || fail "a private address was not warned"
printf '#!/bin/sh\nexit 0\n' > "$RES"
out=$(NP_RESOLVE=$RES np_warn_private_domain missing.example || true)
printf '%s\n' "$out" | grep -q 'missing.example does not resolve.' || fail "an unknown name was not warned"
printf '#!/bin/sh\nprintf "172.15.0.1\\n"\n' > "$RES"
NP_RESOLVE=$RES np_warn_private_domain public.example
printf '#!/bin/sh\nprintf "172.16.0.1\\n8.8.8.8\\n"\n' > "$RES"
NP_RESOLVE=$RES np_warn_private_domain mixed.example
if np_addr_is_private 172.32.1.1; then
	fail "172.32 was treated as private"
fi
np_addr_is_private 172.31.1.1 || fail "172.31 was treated as public"
grep -q 'np_warn_private_domain' "$ROOT/install" || fail "install does not check PYP_DOMAIN"

echo "103. the installer is refused when its checksum is not the published one"
SUMS=$SCRATCH/self-sums
: > "$SUMS"
set +e
( np_verify_installer "$SUMS" "$ROOT/install" 1.2.0 >"$SCRATCH/self-missing.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "a manifest without install exited $rc, expected 5"
grep -q 'no install entry' "$SCRATCH/self-missing.out" || fail "a missing install entry was not named"
printf '0000000000000000000000000000000000000000000000000000000000000000  install\n' > "$SUMS"
set +e
( np_verify_installer "$SUMS" "$ROOT/install" 1.2.0 >"$SCRATCH/self-bad.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "a mismatched installer exited $rc, expected 5"
grep -q 'not the one published for 1.2.0' "$SCRATCH/self-bad.out" || fail "a mismatch was not named"
hash=$(sha256sum "$ROOT/install" | awk '{ print $1 }')
printf '%s  install\n' "$hash" > "$SUMS"
np_verify_installer "$SUMS" "$ROOT/install" 1.2.0 >"$SCRATCH/self-ok.out"
grep -q 'installer checksum ok' "$SCRATCH/self-ok.out" || fail "a matching installer was not accepted"
SELF=$SCRATCH/self-inst
mkdir -p "$SELF/dist"
printf '0000000000000000000000000000000000000000000000000000000000000000  install\n' > "$SELF/dist/SHA256SUMS"
set +e
( cd "$SELF" && PYP_DIST="$SELF/dist" sh "$ROOT/install" >"$SCRATCH/self-install.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 5 ] || fail "./install with a bad manifest exited $rc, expected 5"
[ ! -f "$SELF/nextPYP.sif" ] || fail "a refused installer still wrote nextPYP.sif"

echo "104. PYP_INSTALL_DEPS adds the distro package steps and the Ubuntu AppArmor profile"
ver=$(sed -n 's/^NP_APPTAINER_VERSION=//p' "$ROOT/lib/nextpyp-ops.sh")
[ -n "$ver" ] || fail "the installer does not pin an Apptainer version"
DOCS=$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install.rst
grep -q 'PYP_INSTALL_DEPS' "$DOCS" || fail "the install page does not name PYP_INSTALL_DEPS"
grep -q "apptainer_${ver}_amd64.deb" "$DOCS" || fail "the install page does not name Apptainer $ver"
grep -q 'np_run_install_deps' "$ROOT/install" || fail "install does not run the dependency steps"
plain=$(NP_OS_ID=ubuntu NP_OS_VERSION=24.04 NP_HERE=$SCRATCH np_install_root_steps)
if printf '%s\n' "$plain" | grep -q 'apt-get install'; then
	fail "dependency steps were added without PYP_INSTALL_DEPS"
fi
rocky=$(PYP_INSTALL_DEPS=true NP_HAVE_WGET=0 NP_HAVE_CURL=0 NP_OS_ID=rocky NP_OS_LIKE=rhel NP_HERE=$SCRATCH np_install_root_steps)
printf '%s\n' "$rocky" | grep -q 'dnf install -y epel-release' || fail "EPEL was not a root step"
printf '%s\n' "$rocky" | grep -q 'dnf install -y apptainer wget' || fail "Apptainer was not a dnf root step"
if printf '%s\n' "$rocky" | grep -q 'apt-get install'; then
	fail "a Red Hat install planned apt"
fi
deb=$(PYP_INSTALL_DEPS=true NP_HAVE_WGET=0 NP_HAVE_CURL=0 NP_OS_ID=debian NP_OS_LIKE=debian NP_HERE=$SCRATCH np_install_root_steps)
printf '%s\n' "$deb" | grep -q "apptainer_${ver}_amd64.deb" || fail "the pinned deb was not planned"
printf '%s\n' "$deb" | grep -q 'apt-get install -y wget' || fail "wget was not an apt root step"
curldeb=$(PYP_INSTALL_DEPS=true NP_HAVE_WGET=0 NP_HAVE_CURL=1 NP_OS_ID=debian NP_OS_LIKE=debian NP_HERE=$SCRATCH np_install_root_steps)
if printf '%s\n' "$curldeb" | grep -q 'apt-get install -y wget'; then
	fail "wget was planned even though curl is available"
fi
printf '%s\n' "$curldeb" | grep -q 'curl -fsSL' || fail "curl was not used to download Apptainer"
if printf '%s\n' "$deb" | grep -q 'apparmor.d/apptainer'; then
	fail "Debian planned the Ubuntu AppArmor profile"
fi
ubu=$(PYP_INSTALL_DEPS=true NP_OS_ID=ubuntu NP_OS_VERSION=24.04 NP_OS_LIKE=debian NP_HERE=$SCRATCH np_install_root_steps)
printf '%s\n' "$ubu" | grep -q 'apparmor.d/apptainer' || fail "Ubuntu 24.04 did not plan the AppArmor profile"
printf '%s\n' "$ubu" | grep -q 'systemctl reload apparmor' || fail "Ubuntu 24.04 did not reload AppArmor"
printf '%s\n' "$ubu" | grep -q 'profile apptainer' || fail "the AppArmor profile text was not in the root steps"
old=$(PYP_INSTALL_DEPS=true NP_OS_ID=ubuntu NP_OS_VERSION=22.04 NP_OS_LIKE=debian NP_HERE=$SCRATCH np_install_root_steps)
if printf '%s\n' "$old" | grep -q 'apparmor.d/apptainer'; then
	fail "Ubuntu 22.04 planned the AppArmor profile"
fi
arch=$(PYP_INSTALL_DEPS=true NP_OS_ID=arch NP_OS_LIKE= NP_HERE=$SCRATCH np_install_root_steps)
printf '%s\n' "$arch" | grep -q 'does not know how' || fail "an unknown operating system was not named"
if printf '%s\n' "$arch" | grep -Eq 'dnf install|apt-get install'; then
	fail "an unknown operating system still planned a package install"
fi
PROF=$SCRATCH/apparmor-profile
rm -f "$PROF"
NP_EUID=0 np_root_reset
np_root_write "Write the profile." "$PROF" 644 <<'EOF'
profile apptainer
EOF
np_root_when_missing test -f "$PROF"
np_root_phase deps
NP_EUID=0 np_root_run deps >/dev/null
grep -q 'profile apptainer' "$PROF" || fail "the profile was not written"
[ "$(stat -c '%a' "$PROF")" = 644 ] || fail "the profile mode was not 644"
printf 'kept\n' >> "$PROF"
NP_EUID=0 np_root_run deps > "$SCRATCH/deps-again.out"
grep -q 'already done' "$SCRATCH/deps-again.out" || fail "an existing profile was written again"
grep -q 'kept' "$PROF" || fail "an existing profile was replaced"

echo "105. the service units load install.env, and the fetch unit is not started"
grep -q 'EnvironmentFile=-$here/install.env' "$ROOT/install" || fail "the nextPYP unit does not load install.env"
grep -q 'np_write_fetch_unit' "$ROOT/install" || fail "install does not write the fetch unit"
grep -q 'mkdir_owned "$sharedExecDir/containers" "$fetch_owner"' "$ROOT/install" || fail "the container directory is not owned by the downloader"
if grep -q 'systemctl enable nextPYP-fetch' "$ROOT/install"; then
	fail "install enables the fetch unit"
fi
if grep -q 'enable --now nextPYP-fetch' "$ROOT/lib/nextpyp-phase2.sh"; then
	fail "the installer waits while the fetch unit is enabled"
fi
grep -q 'np_try_start_fetch_unit' "$ROOT/lib/nextpyp-phase2.sh" || fail "the fetch unit is not started in the background"
grep -q 'np_try_start_fetch_unit' "$ROOT/lib/nextpyp-ops.sh" || fail "a skipped fetch unit has no start helper"
grep -q 'start --no-block nextPYP-fetch' "$ROOT/lib/nextpyp-ops.sh" || fail "the fetch unit start helper is missing"
grep -q 'This installer will not wait for it' "$ROOT/lib/nextpyp-phase2.sh" || fail "the installer does not say it is leaving the download running"
grep -q 'np_spawn_fetch_containers' "$ROOT/lib/nextpyp-phase2.sh" || fail "a skipped fetch unit does not fall back to nohup"
fetchline=$(awk '/^np_install_phase2\(\)/,/^}/' "$ROOT/lib/nextpyp-phase2.sh" | grep -n 'np_enable_background_fetch' | head -n 1 | cut -d: -f1)
unitline=$(awk '/^np_install_phase2\(\)/,/^}/' "$ROOT/lib/nextpyp-phase2.sh" | grep -n 'np_write_user_unit' | head -n 1 | cut -d: -f1)
[ -n "$fetchline" ] && [ -n "$unitline" ] && [ "$fetchline" -lt "$unitline" ] || fail "a non-root website wait can still skip the container download"
fetchline=$(grep -n 'np_enable_background_fetch' "$ROOT/install" | head -n 1 | cut -d: -f1)
startline=$(grep -n 'np_install_start_service' "$ROOT/install" | head -n 1 | cut -d: -f1)
[ -n "$fetchline" ] && [ -n "$startline" ] && [ "$fetchline" -lt "$startline" ] \
	|| fail "a root website wait can still skip the container download"
envline=$(grep -n '^write_install_env$' "$ROOT/install" | head -n 1 | cut -d: -f1)
unitline=$(grep -n 'EnvironmentFile=-' "$ROOT/install" | head -n 1 | cut -d: -f1)
[ -n "$envline" ] && [ -n "$unitline" ] && [ "$envline" -lt "$unitline" ] || fail "install.env is written after the unit"
FDIR=$SCRATCH/fetch-unit
np_write_fetch_unit "$FDIR" /usr/bin/nextpyp "$SCRATCH/install.env" alice
printf 'PYP_SHARED_EXEC=/opt/nextpyp/sharedExec\n' > "$SCRATCH/fetch-env"
FREP=$SCRATCH/fetch-replace-unit
(
	NP_FORCE=1 np_write_fetch_unit "$FREP" /usr/bin/nextpyp "$SCRATCH/fetch-env" alice test
)
grep -q '^ConditionPathExists=!/opt/nextpyp/sharedExec/containers/pyp-test.sif$' "$FREP/nextPYP-fetch.service" || fail "a replace fetch still skips because the old pyp.sif exists"
(
	NP_FORCE=1 np_write_fetch_unit "$FREP" /usr/bin/nextpyp "$SCRATCH/fetch-env" alice
)
grep -q 'ConditionPathExists' "$FREP/nextPYP-fetch.service" && fail "a replace with no version still skips the old pyp.sif"
(
	NP_FORCE= np_write_fetch_unit "$FREP" /usr/bin/nextpyp "$SCRATCH/fetch-env" alice test
)
grep -q '^ConditionPathExists=!/opt/nextpyp/sharedExec/containers/pyp.sif$' "$FREP/nextPYP-fetch.service" || fail "a normal fetch no longer skips a finished pyp.sif"
PUB=$SCRATCH/fetch-publish
mkdir -p "$PUB"
printf 'old-container\n' > "$PUB/pyp.sif"
printf 'new-container\n' > "$PUB/staged-pyp.sif"
(
	NP_CONTAINERS=$PUB NP_PREVIOUS_ID=9 np_publish_fetched_container "$PUB/staged-pyp.sif" test
)
[ "$(readlink "$PUB/pyp.sif")" = "pyp-test.sif" ] || fail "a fetched container did not replace the old pyp.sif"
[ "$(cat "$PUB/pyp-test.sif")" = "new-container" ] || fail "the fetched container was not published"
[ "$(cat "$PUB/.previous/9/pyp.sif")" = "old-container" ] || fail "the old container was not kept"
grep -q 'EnvironmentFile=-'"$SCRATCH/install.env" "$FDIR/nextPYP-fetch.service" || fail "the fetch unit does not load install.env"
grep -q 'User=alice' "$FDIR/nextPYP-fetch.service" || fail "the fetch unit does not name its account"
grep -q 'fetch-status' "$FDIR/nextPYP-fetch.service" || fail "the fetch unit does not print the download status"
if grep -q 'WantedBy' "$FDIR/nextPYP-fetch.service"; then
	fail "the fetch unit is installed to start at boot"
fi
grep -q 'EnvironmentFile=-' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install-offline.rst" || fail "the offline page does not name EnvironmentFile"

echo "106. a locally edited workflow is kept and the release copy is written beside it"
EDIT=$SCRATCH/edit-tree
mkdir -p "$EDIT/workflows" "$EDIT/.staging/1.2.0/workflows"
printf 'shipped\n' > "$EDIT/workflows/job.toml"
shipped=$(sha256sum "$EDIT/workflows/job.toml" | awk '{ print $1 }')
printf 'version = "1.0.0"\nsha256 %s workflows/job.toml\n' "$shipped" > "$EDIT/installed.toml"
printf 'edited\n' > "$EDIT/workflows/job.toml"
printf 'upstream\n' > "$EDIT/.staging/1.2.0/workflows/job.toml"
: > "$EDIT/journal"
: > "$EDIT/sums"
NP_HERE=$EDIT NP_JOURNAL=$EDIT/journal NP_FILE_SUMS=$EDIT/sums \
	np_swap_editable_dir workflows "$EDIT/.staging/1.2.0" 1.0.0
cmp -s "$EDIT/workflows/job.toml" <(printf 'edited\n') || fail "the edited workflow was replaced"
cmp -s "$EDIT/workflows/job.toml.new" <(printf 'upstream\n') || fail "the release copy was not written beside the edit"
NP_HERE=$EDIT NP_FILE_SUMS=$EDIT/sums np_write_installed 1.2.0 1.0.0 alice
[ "$(NP_HERE=$EDIT np_installed_checksum workflows/job.toml)" = "$shipped" ] || fail "the recorded checksum became the edited file"
out=$(NP_HERE=$EDIT np_summary 1.2.0)
printf '%s\n' "$out" | grep -q 'workflows/job.toml.new' || fail "the summary did not name the release copy"
set +e
out=$(NP_HERE=$EDIT NP_DOCTOR_VERBOSE=1 np_doctor)
rc=$?
set -e
[ "$rc" = 1 ] || fail "doctor accepted a pending release copy, exit $rc"
printf '%s\n' "$out" | grep -q 'workflows/job.toml.new' || fail "doctor did not name the release copy"
PLAIN=$SCRATCH/plain-tree
mkdir -p "$PLAIN/workflows" "$PLAIN/.staging/1.2.0/workflows"
printf 'same\n' > "$PLAIN/workflows/plain.toml"
plain=$(sha256sum "$PLAIN/workflows/plain.toml" | awk '{ print $1 }')
printf 'version = "1.0.0"\nsha256 %s workflows/plain.toml\n' "$plain" > "$PLAIN/installed.toml"
printf 'newer\n' > "$PLAIN/.staging/1.2.0/workflows/plain.toml"
: > "$PLAIN/journal"
: > "$PLAIN/sums"
NP_HERE=$PLAIN NP_JOURNAL=$PLAIN/journal NP_FILE_SUMS=$PLAIN/sums \
	np_swap_editable_dir workflows "$PLAIN/.staging/1.2.0" 1.0.0
cmp -s "$PLAIN/workflows/plain.toml" <(printf 'newer\n') || fail "an unmodified workflow was not replaced"
[ ! -e "$PLAIN/workflows/plain.toml.new" ] || fail "an unmodified workflow produced a release copy"
grep -q 'name>.new' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the release copy"

echo "106b. a reused version name replaces previous/\$old/workflows instead of nesting"
REUSE=$SCRATCH/reuse-tree
mkdir -p "$REUSE/workflows" "$REUSE/.staging/test/workflows" "$REUSE/previous/test/workflows"
printf 'live\n' > "$REUSE/workflows/job.toml"
printf 'staged\n' > "$REUSE/.staging/test/workflows/job.toml"
printf 'stale\n' > "$REUSE/previous/test/workflows/job.toml"
# A prior failed upgrade already nested once.
mkdir -p "$REUSE/previous/test/workflows/workflows"
printf 'nested\n' > "$REUSE/previous/test/workflows/workflows/job.toml"
: > "$REUSE/journal"
: > "$REUSE/sums"
NP_HERE=$REUSE NP_JOURNAL=$REUSE/journal NP_FILE_SUMS=$REUSE/sums \
	np_swap_editable_dir workflows "$REUSE/.staging/test" test
cmp -s "$REUSE/workflows/job.toml" <(printf 'staged\n') || fail "the staged workflow was not installed"
cmp -s "$REUSE/previous/test/workflows/job.toml" <(printf 'live\n') || fail "the live workflow was not stashed"
[ ! -e "$REUSE/previous/test/workflows/workflows" ] || fail "a reused version nested workflows under previous/"
[ ! -e "$REUSE/workflows/workflows" ] || fail "a reused version nested workflows under the live tree"

echo "106c. activate reloads staged nextpyp-ops.sh when the live copy differs"
BOOT=$SCRATCH/boot-ops
mkdir -p "$BOOT/install/lib" "$BOOT/install/.staging/test/lib" \
	"$BOOT/install/workflows" "$BOOT/install/.staging/test/workflows" \
	"$BOOT/install/previous/test/workflows/workflows" \
	"$BOOT/local/db" "$BOOT/exec/containers"
echo 'rows' > "$BOOT/local/db/mongod.lock"
printf 'version = "test"\npreviousVersion = "test"\nsharedExecDir = "%s"\n' "$BOOT/exec" \
	> "$BOOT/install/installed.toml"
printf 'live\n' > "$BOOT/install/workflows/job.toml"
printf 'staged\n' > "$BOOT/install/.staging/test/workflows/job.toml"
printf 'stale\n' > "$BOOT/install/previous/test/workflows/job.toml"
printf 'nested\n' > "$BOOT/install/previous/test/workflows/workflows/job.toml"
# Live library nests on purpose (no dest clear). Staged library is the real one.
cat > "$BOOT/install/lib/nextpyp-ops.sh" << 'EOF'
np_activate() { :; }
np_swap_editable_dir() {
	local rel=$1 stage=$2 old=$3
	mkdir -p "$NP_HERE/previous/$old"
	[ -d "$NP_HERE/$rel" ] && np_mv "$NP_HERE/$rel" "$NP_HERE/previous/$old/$rel"
	np_mv "$stage/$rel" "$NP_HERE/$rel"
}
EOF
cp "$ROOT/lib/nextpyp-ops.sh" "$BOOT/install/.staging/test/lib/nextpyp-ops.sh"
printf 'web\n' > "$BOOT/install/.staging/test/nextPYP.sif"
printf 'host\n' > "$BOOT/install/.staging/test/host-processor"
printf 'user\n' > "$BOOT/install/.staging/test/user-processor"
printf '#!/bin/bash\necho nextpyp\n' > "$BOOT/install/.staging/test/nextpyp"
printf 'container\n' > "$BOOT/exec/containers/pyp-test.sif"
NP_HERE=$BOOT/install NP_LOCAL=$BOOT/local NP_CONTAINERS=$BOOT/exec/containers \
	NP_SHARED_EXEC=$BOOT/exec NP_OPS_FILE=$BOOT/install/lib/nextpyp-ops.sh \
	NP_STAGED_OPS_APPLIED=0 \
	np_activate "test" >/dev/null
cmp -s "$BOOT/install/workflows/job.toml" <(printf 'staged\n') \
	|| fail "staged ops bootstrap did not install the staged workflow"
cmp -s "$BOOT/install/previous/test/workflows/job.toml" <(printf 'live\n') \
	|| fail "staged ops bootstrap did not stash the live workflow"
[ ! -e "$BOOT/install/previous/test/workflows/workflows" ] \
	|| fail "staged ops bootstrap still nested previous/test/workflows"
# Restore the tree from test 2 for checks below.
NP_HERE=$SCRATCH/install
NP_LOCAL=$SCRATCH/local
NP_SHARED=$SCRATCH/shared
NP_SHARED_EXEC=$SCRATCH/exec
NP_CONTAINERS=$NP_SHARED_EXEC/containers
NP_OPS_FILE=
NP_STAGED_OPS_APPLIED=

echo "106d. smoke failure without a db snapshot does not claim a restore"
SMK=$SCRATCH/smoke-rollback
mkdir -p "$SMK/install/previous/test" "$SMK/local" "$SMK/exec/containers"
printf 'version = "test"\npreviousVersion = "test"\nlocalDir = "%s"\nsharedExecDir = "%s"\n' \
	"$SMK/local" "$SMK/exec" > "$SMK/install/installed.toml"
printf 'web\n' > "$SMK/install/nextPYP.sif"
printf 'pyp\n' > "$SMK/exec/containers/pyp.sif"
# check must succeed so finish_service reaches smoke.
cat > "$SMK/install/nextpyp" << 'EOF'
#!/bin/bash
exit 0
EOF
chmod 0755 "$SMK/install/nextpyp"
cat > "$SCRATCH/smoke-always-fail" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod 0755 "$SCRATCH/smoke-always-fail"
set +e
out=$(
	NP_HERE=$SMK/install NP_LOCAL=$SMK/local NP_CONTAINERS=$SMK/exec/containers \
		NP_SHARED_EXEC=$SMK/exec NP_MANAGE_SERVICE=1 NP_SERVICE_STOPPED=1 \
		NP_SMOKE=1 NP_APPTAINER=$SCRATCH/smoke-always-fail \
		NP_SYSTEMCTL=$SCRATCH/svc-idle NP_SCRIPT=$SMK/install/nextpyp \
		np_finish_service 2>&1
)
rc=$?
set -e
[ "$rc" != 0 ] || fail "smoke failure exited 0"
printf '%s\n' "$out" | grep -q 'Automatic rollback was not run' \
	|| fail "smoke failure without a snapshot did not say rollback was skipped: $out"
printf '%s\n' "$out" | grep -q -- '--accept-migrated-db' \
	|| fail "smoke failure without a snapshot did not name --accept-migrated-db: $out"
if printf '%s\n' "$out" | grep -q 'The previous files were restored'; then
	fail "smoke failure without a snapshot claimed a restore: $out"
fi

echo "107. activation refreshes per-user processors, and one failure is not fatal"
UP=$SCRATCH/user-procs
mkdir -p "$UP/shared/user-processors" "$UP/install"
chmod 2770 "$UP/shared/user-processors"
printf 'new-processor\n' > "$UP/install/user-processor"
printf 'old-alice\n' > "$UP/shared/user-processors/user-processor-alice"
printf 'old-bad\n' > "$UP/shared/user-processors/user-processor-BAD"
SUDO=$SCRATCH/sudo-as
cat > "$SUDO" << 'EOF'
#!/bin/sh
shift 3
exec "$@"
EOF
chmod +x "$SUDO"
out=$(NP_HERE=$UP/install NP_SHARED=$UP/shared NP_EUID=0 NP_SUDO=$SUDO np_refresh_user_processors)
printf '%s\n' "$out" | grep -q 'Refreshed user processor for alice.' || fail "alice was not refreshed"
printf '%s\n' "$out" | grep -q 'Could not refresh the user processor for BAD.' || fail "an unusable account was not reported"
cmp -s "$UP/shared/user-processors/user-processor-alice" "$UP/install/user-processor" || fail "alice still has the old processor"
cmp -s "$UP/shared/user-processors/user-processor-BAD" <(printf 'old-bad\n') || fail "the unusable account was changed"
[ -u "$UP/shared/user-processors/user-processor-alice" ] || fail "the refreshed processor is not setuid"
empty=$(NP_HERE=$UP/install NP_SHARED=$SCRATCH/empty-users np_refresh_user_processors)
mkdir -p "$SCRATCH/empty-users/user-processors"
empty=$(NP_HERE=$UP/install NP_SHARED=$SCRATCH/empty-users np_refresh_user_processors)
printf '%s\n' "$empty" | grep -q 'No per-user processors to refresh.' || fail "an empty processor folder was not named"
left=$(NP_HERE=$UP/install NP_SHARED=$UP/shared NP_EUID=1000 np_refresh_user_processors)
printf '%s\n' "$left" | grep -q 'sudo nextpyp upgrade-users' || fail "a non-root refresh did not say what to run"
grep -q 'np_refresh_user_processors' "$ROOT/lib/nextpyp-ops.sh" || fail "the refresh function is missing"
grep -q 'np_refresh_user_processors' "$ROOT/nextpyp" || fail "upgrade-users does not use the refresh function"
grep -q 'does not undo the upgrade' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name the automatic refresh"

echo "108. a failed write names disk quota, and an over-quota report is shown"
Q=$SCRATCH/quota-dir
mkdir -p "$Q/db"
echo row > "$Q/db/a"
np_probe_write "$Q"
out=$(NP_QUOTA_WRITE=fail np_quota_blocked "$Q" || true)
printf '%s\n' "$out" | grep -q 'A disk quota is a likely cause.' || fail "a failed probe did not name quota"
QOVER=$SCRATCH/quota-over
printf '#!/bin/sh\nprintf "  /data  26G*  20G  25G\\n"\n' > "$QOVER"
chmod +x "$QOVER"
out=$(NP_QUOTA=$QOVER np_quota_explain "$Q" || true)
printf '%s\n' "$out" | grep -q 'Disk quota is exceeded.' || fail "an over-quota report was not named"
printf '%s\n' "$out" | grep -q '26G\*' || fail "the quota report was not printed"
out=$(NP_LOCAL=$Q NP_QUOTA_WRITE=fail np_snapshot_db 1.0.0 || true)
printf '%s\n' "$out" | grep -q 'A disk quota is a likely cause.' || fail "a snapshot did not name quota"
[ ! -d "$Q/db.previous-1.0.0" ] || fail "a blocked snapshot still copied the database"
grep -q 'A disk quota is a likely cause.' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name the quota warning"

echo "109. a clock more than five minutes off is warned, and a time-based certificate error says so"
OKFETCH=$SCRATCH/fetch-ok
printf '#!/bin/sh\nexit 0\n' > "$OKFETCH"
chmod +x "$OKFETCH"
set +e
out=$(unset PYP_DIST; NP_FETCH=$OKFETCH NP_FETCH_DATE='Tue, 01 Jan 2019 00:00:00 GMT' np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 0 ] || fail "a skewed clock stopped the preflight, exit $rc"
printf '%s\n' "$out" | grep -q 'This machine'"'"'s clock differs from the release server' || fail "a skewed clock was not warned"
now=$(date -u -R)
set +e
out=$(unset PYP_DIST; NP_FETCH=$OKFETCH NP_FETCH_DATE="$now" np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 0 ] || fail "a current clock stopped the preflight, exit $rc"
if printf '%s\n' "$out" | grep -q 'clock differs'; then
	fail "a current clock was called skewed"
fi
printf 'certificate is not yet valid\n' > "$SCRATCH/fetch-clock.txt"
set +e
out=$(unset PYP_DIST; NP_FETCH=$SCRATCH/fetch-fail NP_FETCH_ERROR=$SCRATCH/fetch-clock.txt np_network_preflight "https://nextpyp.app/files/pyp/1/SHA256SUMS" 2>&1)
rc=$?
set -e
[ "$rc" = 4 ] || fail "a not-yet-valid certificate exit was $rc, expected 4"
printf '%s\n' "$out" | grep -q 'makes the certificate look invalid' || fail "a not-yet-valid certificate did not mention the clock"
grep -q 'clock differs from the release server' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name the clock warning"

echo "110. a custom pyp.container path is used instead of sharedExec/containers"
CLI=$SCRATCH/cli-paths
cat > "$CLI" << 'EOF'
#!/bin/sh
case "$1" in
	localdir) printf '%s\n' /cli/local ;;
	shareddatadir) printf '%s\n' /cli/shared ;;
	sharedexecdir) printf '%s\n' /cli/exec ;;
	container) printf '%s\n' /cli/custom/pyp.sif ;;
esac
EOF
chmod +x "$CLI"
LEG=$SCRATCH/legacy-paths
mkdir -p "$LEG"
printf 'localDir = "/recorded/local"\nsharedDir = "/recorded/shared"\nsharedExecDir = "/recorded/exec"\n' > "$LEG/installed.toml"
paths=$(
	unset NP_LOCAL NP_SHARED NP_SHARED_EXEC NP_CONTAINERS NP_CONTAINER_FILE
	NP_HERE=$LEG NP_CLI=$CLI np_load_paths
	printf '%s\n' "$NP_LOCAL" "$NP_CONTAINERS" "$NP_CONTAINER_FILE"
)
printf '%s\n' "$paths" | grep -qx '/recorded/local' || fail "CliKt replaced the recorded local directory"
printf '%s\n' "$paths" | grep -qx '/cli/custom' || fail "the container directory did not follow pyp.container"
printf '%s\n' "$paths" | grep -qx '/cli/custom/pyp.sif' || fail "the container file was not kept"
HAVE=$SCRATCH/have-container
mkdir -p "$HAVE/containers"
printf 'version = "1"\nsharedExecDir = "%s"\n' "$HAVE" > "$HAVE/installed.toml"
printf 'old\n' > "$HAVE/containers/pyp.sif"
cat > "$SCRATCH/cli-hang" << EOF
#!/bin/sh
if [ "\$1" = container ]; then
	touch "$SCRATCH/cli-hang.mark"
fi
printf '%s\\n' /should/not/win
EOF
chmod +x "$SCRATCH/cli-hang"
rm -f "$SCRATCH/cli-hang.mark"
paths=$(
	unset NP_LOCAL NP_SHARED NP_SHARED_EXEC NP_CONTAINERS NP_CONTAINER_FILE
	NP_HERE=$HAVE NP_CLI=$SCRATCH/cli-hang np_load_paths
	printf '%s\n' "$NP_CONTAINER_FILE"
)
[ "$paths" = "$HAVE/containers/pyp.sif" ] || fail "an existing container started the website container: $paths"
[ ! -f "$SCRATCH/cli-hang.mark" ] || fail "an existing container started the website container"
CFG=$SCRATCH/legacy-config
mkdir -p "$CFG"
cat > "$CFG/config.toml" << 'EOF'
[web]
localDir = "/from/config/local"
sharedDir = "/from/config/shared"
sharedExecDir = "/from/config/exec"

[pyp]
container = '/cfg/custom/pyp.sif'
scratch = "/tmp"

[mock]
container = "/cfg/mock/pyp.sif"
EOF
paths=$(
	unset NP_LOCAL NP_SHARED NP_SHARED_EXEC NP_CONTAINERS NP_CONTAINER_FILE NP_CLI
	NP_HERE=$CFG np_load_paths
	printf '%s\n' "$NP_LOCAL" "$NP_CONTAINERS"
)
printf '%s\n' "$paths" | grep -qx '/from/config/local' || fail "config localDir was not read"
printf '%s\n' "$paths" | grep -qx '/cfg/custom' || fail "the [pyp] container path was not used"
if printf '%s\n' "$paths" | grep -qx '/cfg/mock'; then
	fail "mock.container was used as the compute container"
fi
grep -q '"container" -> printContainer()' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/cli.kt" || fail "CliKt has no container command"
grep -q 'pyp.container' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name pyp.container"

echo "111. --nv is used only when a GPU is present"
GPU=$SCRATCH/nvidia0
: > "$GPU"
NONE=$SCRATCH/no-nvidia-device
PROC=$SCRATCH/proc-driver-nvidia
mkdir -p "$PROC"
# the test host may have a GPU, so every probe is pointed at scratch
export NP_NVIDIA_SMI=no-such-nvidia-smi
if NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE np_want_nv; then
	fail "a machine without a GPU asked for --nv"
fi
NP_NVIDIA_DEV=$GPU NP_NVIDIA_PROC=$NONE np_want_nv || fail "a GPU device did not ask for --nv"
NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$PROC np_want_nv || fail "a loaded nvidia module did not ask for --nv"
NP_NVIDIA_SMI=sh NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE np_want_nv || fail "nvidia-smi on PATH did not ask for --nv"
if PYP_NV=false NP_NVIDIA_DEV=$GPU NP_NVIDIA_PROC=$PROC np_want_nv; then
	fail "PYP_NV=false still asked for --nv"
fi
if PYP_NV=off NP_NVIDIA_DEV=$GPU NP_NVIDIA_PROC=$PROC np_want_nv; then
	fail "PYP_NV=off still asked for --nv"
fi
PYP_NV=on NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE np_want_nv || fail "PYP_NV=on did not ask for --nv"
PYP_NV=true NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE np_want_nv || fail "PYP_NV=true did not ask for --nv"
grep -q 'np_want_nv; then PYP_NV=true' "$ROOT/install" || fail "install does not record a detected GPU as PYP_NV=true"
GPUENV=$SCRATCH/gpu-install.env
: > "$GPUENV"
PYP_NV=true np_record_install_choices "$GPUENV"
grep -qx 'PYP_NV=true' "$GPUENV" || fail "PYP_NV=true was not recorded in install.env"
: > "$GPUENV"
PYP_NV= np_record_install_choices "$GPUENV"
if grep -q 'PYP_NV' "$GPUENV"; then
	fail "an absent GPU was recorded in install.env"
fi
grep -q 'np_want_nv' "$ROOT/nextpyp" || fail "start does not use the GPU check"
if grep -q 'ignore these warnings' "$ROOT/nextpyp"; then
	fail "start still tells you to ignore GPU warnings"
fi
grep -q '/dev/nvidia0' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/attach-slurm.rst" || fail "the SLURM page does not name the GPU device"

echo "111b. --rocm is used only when an AMD GPU is present"
KFD=$SCRATCH/kfd
: > "$KFD"
ROCMDIR=$SCRATCH/dri
mkdir -p "$ROCMDIR"
: > "$ROCMDIR/renderD128"
export NP_ROCM_SMI=no-such-rocm-smi
if NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm; then
	fail "a machine without an AMD GPU asked for --rocm"
fi
NP_ROCM_KFD=$KFD NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm || fail "a kfd device did not ask for --rocm"
NP_ROCM_KFD=$NONE NP_ROCM_DRI=$ROCMDIR np_want_rocm || fail "a render node did not ask for --rocm"
NP_ROCM_SMI=sh NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm || fail "rocm-smi on PATH did not ask for --rocm"
if PYP_ROCM=false NP_ROCM_KFD=$KFD NP_ROCM_DRI=$ROCMDIR np_want_rocm; then
	fail "PYP_ROCM=false still asked for --rocm"
fi
if PYP_ROCM=off NP_ROCM_KFD=$KFD np_want_rocm; then
	fail "PYP_ROCM=off still asked for --rocm"
fi
PYP_ROCM=on NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm || fail "PYP_ROCM=on did not ask for --rocm"
PYP_ROCM=true NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm || fail "PYP_ROCM=true did not ask for --rocm"
if PYP_ROCM=true NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE np_want_nv; then
	fail "PYP_ROCM=true asked for --nv"
fi
if PYP_NV=true NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri np_want_rocm; then
	fail "PYP_NV=true asked for --rocm"
fi
grep -q 'np_want_rocm; then PYP_ROCM=true' "$ROOT/install" || fail "install does not record a detected AMD GPU as PYP_ROCM=true"
: > "$GPUENV"
PYP_ROCM=true np_record_install_choices "$GPUENV"
grep -qx 'PYP_ROCM=true' "$GPUENV" || fail "PYP_ROCM=true was not recorded in install.env"
: > "$GPUENV"
PYP_ROCM= np_record_install_choices "$GPUENV"
if grep -q 'PYP_ROCM' "$GPUENV"; then
	fail "an absent AMD GPU was recorded in install.env"
fi
grep -q 'np_want_rocm' "$ROOT/nextpyp" || fail "start does not use the AMD GPU check"
grep -q 'PYP_ROCM' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/cluster/Commands.kt" || fail "GPU jobs do not read PYP_ROCM"
grep -q -- '--rocm' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/cluster/Container.kt" || fail "the launcher has no --rocm flag"
grep -q 'PYP_ROCM' "$(cd "$ROOT/../.." && pwd)/pyp/docs/reference/computing.rst" || fail "the computing page does not name PYP_ROCM"

echo "112. a server without resume is named, and a partial file says where it continues"
unset NP_RANGES_CHECKED
HDR=$SCRATCH/headers-none
printf 'HTTP/1.1 200 OK\r\nContent-Length: 1073741824\r\nAccept-Ranges: none\r\n' > "$HDR"
out=$(NP_HEADERS=$HDR np_check_resume https://nextpyp.app/files/pyp/1/pyp.sif pyp.sif)
printf '%s\n' "$out" | grep -q 'does not advertise resume for pyp.sif' || fail "a server without resume was not named"
printf '%s\n' "$out" | grep -q 'restart that file from byte 0' || fail "the restart warning was missing"
unset NP_RANGES_CHECKED
printf 'HTTP/1.1 200 OK\r\nAccept-Ranges: bytes\r\n' > "$SCRATCH/headers-bytes"
out=$(NP_HEADERS=$SCRATCH/headers-bytes np_check_resume https://nextpyp.app/files/pyp/1/pyp.sif pyp.sif || true)
if printf '%s\n' "$out" | grep -q 'does not advertise resume'; then
	fail "a server that resumes was warned"
fi
PART=$SCRATCH/pyp.sif.partial
printf x > "$PART"
out=$(NP_HEADERS=$HDR np_say_resume pyp.sif "$PART" https://nextpyp.app/files/pyp/1/pyp.sif)
printf '%s\n' "$out" | grep -q 'resuming pyp.sif at 0.0 GiB of 1.0 GiB' || fail "the resume line did not name the sizes"
grep -q -- '--tries=10' "$ROOT/lib/nextpyp-ops.sh" || fail "the upgrade does not retry 10 times"
grep -q -- '--waitretry=30' "$ROOT/install" || fail "install does not wait between retries"
grep -q 'does not advertise resume' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the resume warning"
unset NP_RANGES_CHECKED NP_HEADERS

echo "113. only the 20 newest transcripts are kept, and purge names them"
TRIM=$SCRATCH/trim-logs
mkdir -p "$TRIM"
n=1
while [ "$n" -le 22 ]; do
	printf 'log %s\n' "$n" > "$TRIM/upgrade-$n.log"
	touch -d "@$((1577836800 + n * 60))" "$TRIM/upgrade-$n.log"
	n=$((n + 1))
done
np_trim_transcripts "$TRIM"
count=$(find "$TRIM" -maxdepth 1 -type f | wc -l)
count=$(printf '%s' "$count" | tr -d ' ')
[ "$count" = 20 ] || fail "transcript trim left $count files, expected 20"
[ -f "$TRIM/upgrade-22.log" ] || fail "the newest transcript was removed"
[ ! -f "$TRIM/upgrade-1.log" ] || fail "the oldest transcript was kept"
[ ! -f "$TRIM/upgrade-2.log" ] || fail "the second oldest transcript was kept"
PTREE=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-purge-logs.XXXXXX")
mkdir -p "$PTREE/local" "$PTREE/shared" "$PTREE/sharedExec" "$PTREE/workflows" "$PTREE/logs"
printf 'cfg' > "$PTREE/sharedExec/config.toml"
printf 'flow' > "$PTREE/workflows/a.toml"
printf 'note\n' > "$PTREE/logs/upgrade-old.log"
if NP_UNINSTALL_HERE="$PTREE" sh "$ROOT/uninstall" --purge > "$PTREE/refused" 2>&1; then
	fail "purge without a terminal succeeded"
fi
grep -q 'transcript: '"$PTREE/logs/upgrade-old.log" "$PTREE/refused" || fail "purge did not name the transcript"
[ -f "$PTREE/logs/upgrade-old.log" ] || fail "an unconfirmed purge deleted the transcript"
NP_UNINSTALL_HERE="$PTREE" NP_READ_LINE=purge sh "$ROOT/uninstall" --purge > "$PTREE/yes"
[ ! -e "$PTREE/logs" ] || fail "a confirmed purge left the transcripts"
rm -rf "$PTREE"
grep -q '20 newest transcripts' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name transcript retention"

echo "114. an http download address is refused"
set +e
out=$(unset PYP_DIST; np_require_https "http://files.example/pyp/nextPYP.sif" >"$SCRATCH/http-url.out" 2>&1)
rc=$?
set -e
[ "$rc" = 8 ] || fail "an http URL exited $rc, expected 8"
grep -q 'not HTTPS' "$SCRATCH/http-url.out" || fail "an http URL was not refused"
np_require_https "https://nextpyp.app/files/pyp/1/SHA256SUMS"
set +e
out=$(unset PYP_DIST; np_network_preflight "http://files.example/SHA256SUMS" >"$SCRATCH/http-preflight.out" 2>&1)
rc=$?
set -e
[ "$rc" = 8 ] || fail "preflight of an http URL exited $rc, expected 8"
grep -q 'not HTTPS' "$SCRATCH/http-preflight.out" || fail "preflight did not refuse http"
grep -q 'not HTTPS' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not name the HTTPS refusal"

echo "115. a support bundle is refused when another account asks for it"
OWN=$SCRATCH/bundle-owner
mkdir -p "$OWN"
printf 'owner = "alice"\n' > "$OWN/installed.toml"
set +e
( NP_HERE=$OWN NP_USER_NAME=mallory np_support_bundle >"$SCRATCH/bundle-mallory.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 8 ] || fail "a support bundle for another account exited $rc, expected 8"
grep -q 'owned by alice' "$SCRATCH/bundle-mallory.out" || fail "the owner was not named"
[ ! -e "$OWN"/support-*.tar.gz ] || fail "a refused bundle still wrote an archive"
NP_HERE=$OWN NP_USER_NAME=alice np_support_bundle >"$SCRATCH/bundle-alice.out"
[ -e "$OWN"/support-*.tar.gz ] || fail "the owner could not write a support bundle"

echo "116. the upgrade running copy stays in the install directory"
EXEC=$SCRATCH/exec-home
mkdir -p "$EXEC/lib"
cp "$ROOT/nextpyp" "$EXEC/nextpyp"
cp "$ROOT/lib/nextpyp-ops.sh" "$EXEC/lib/nextpyp-ops.sh"
chmod 0755 "$EXEC/nextpyp"
NP_HERE=$EXEC bash -x "$EXEC/nextpyp" upgrade --help >"$SCRATCH/exec-help.out" 2>"$SCRATCH/exec-help.err"
grep -q "mktemp $EXEC/.nextpyp-running" "$SCRATCH/exec-help.err" || fail "the running copy was not created in the install directory"
grep -q 'chmod 0600' "$SCRATCH/exec-help.err" || fail "the running copy was not mode 0600"
if grep -q 'mktemp$' "$SCRATCH/exec-help.err"; then
	fail "the running copy used a bare mktemp, which writes in /tmp"
fi
[ ! -e "$EXEC"/.nextpyp-running.* ] || fail "the running copy was left behind"
chmod a-w "$EXEC"
set +e
( NP_HERE=$EXEC "$EXEC/nextpyp" upgrade --help >"$SCRATCH/exec-ro.out" 2>&1 )
rc=$?
set -e
chmod u+w "$EXEC"
[ "$rc" = 8 ] || fail "an unwritable install directory exited $rc, expected 8"
grep -q 'not in /tmp' "$SCRATCH/exec-ro.out" || fail "an unwritable install directory did not refuse /tmp"
grep -q '0600' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not describe the running copy"
grep -q 'support-bundle' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name who may write a support bundle"

echo "116b. post-activate check runs a mode-0600 upgrade copy with bash"
CHECK0600=$SCRATCH/check-0600
mkdir -p "$CHECK0600"
cat > "$CHECK0600/nextpyp" <<'EOF'
#!/bin/bash
case "${1:-}" in
	check) echo check-ok; exit 0 ;;
	activejobs) echo "0 nextPYP jobs"; exit 0 ;;
	*) echo "unexpected: $*" >&2; exit 2 ;;
esac
EOF
chmod 0600 "$CHECK0600/nextpyp"
set +e
"$CHECK0600/nextpyp" check >/dev/null 2>&1
rc=$?
set -e
[ "$rc" != 0 ] || fail "a mode-0600 nextpyp was directly executable"
out=$(NP_SCRIPT=$CHECK0600/nextpyp np_run_script check)
printf '%s\n' "$out" | grep -q 'check-ok' || fail "np_run_script did not run the mode-0600 copy with bash"
NP_SCRIPT=$CHECK0600/nextpyp np_slurm_job_count
[ "$NP_JOB_SOURCE" = nextpyp ] || fail "activejobs through a mode-0600 copy did not use nextpyp"
[ "$NP_JOB_COUNT" = 0 ] || fail "activejobs through a mode-0600 copy counted $NP_JOB_COUNT"
FAKECTL=$SCRATCH/check-0600-systemctl
mkdir -p "$FAKECTL"
LOG0600=$SCRATCH/check-0600-systemctl.log
: > "$LOG0600"
cat > "$FAKECTL/systemctl" <<'EOF'
#!/bin/sh
echo "$@" >> "$NP_SYSTEMCTL_LOG"
case "$1" in
	cat) exit 0 ;;
	is-active) exit 0 ;;
	stop|start) exit 0 ;;
	*) exit 0 ;;
esac
EOF
chmod 0755 "$FAKECTL/systemctl"
# np_finish_service must not treat Permission denied on the 0600 copy as a failed check.
NP_MANAGE_SERVICE=1 NP_SERVICE_STOPPED=1 NP_SKIP_CHECK= \
	NP_SCRIPT=$CHECK0600/nextpyp \
	NP_SYSTEMCTL=$FAKECTL/systemctl NP_SYSTEMCTL_LOG=$LOG0600 \
	NP_HEALTH_CMD=true \
	np_finish_service
grep -q '^start ' "$LOG0600" || fail "finish_service did not start after a mode-0600 check"

echo "117. a release note containing an escape sequence prints sanitised"
NOTE=$SCRATCH/note-tree
DIST=$SCRATCH/note-dist
mkdir -p "$NOTE" "$DIST"
printf 'version = "1.0.0"\n' > "$NOTE/installed.toml"
esc=$(printf '\033')
bel=$(printf '\007')
cr=$(printf '\r')
long=$(printf '%600s' '' | tr ' ' 'a')
{
	printf '[[release]]\n'
	printf 'version = "1.2.0"\n'
	printf 'summary = "%s]0;hideme%s%s"\n' "$esc" "$bel" "$long"
	printf 'before_upgrade = "%s[31mRead%sthis%s[0m"\n' "$esc" "$cr" "$esc"
} > "$DIST/releases.toml"
out=$(PYP_DIST=$DIST NP_HERE=$NOTE PYP_YES=1 np_show_release_notes "1.2.0")
printf '%s\n' "$out" | grep -q 'Release 1.2.0:' || fail "the release note was not printed"
body=$(printf '%s\n' "$out" | sed -n 's/^Release 1.2.0: //p')
[ "${#body}" = 500 ] || fail "the release note was ${#body} characters, expected 500"
printf '%s\n' "$out" | grep -q 'Before upgrading: Readthis' || fail "the before-upgrade line was not printed: $out"
if printf '%s' "$out" | grep -q "$esc"; then
	fail "an escape byte was printed"
fi
if printf '%s' "$out" | grep -q '\[31m'; then
	fail "a colour sequence was printed"
fi
if printf '%s' "$out" | grep -q 'hideme'; then
	fail "a window-title sequence was printed"
fi
if printf '%s' "$out" | grep -q "$cr"; then
	fail "a carriage return was printed"
fi
MAN=$SCRATCH/man-note
mkdir -p "$MAN"
printf 'hello\n' > "$MAN/nextPYP.sif"
hash=$(np_sha256_file "$MAN/nextPYP.sif")
printf '# %s[31mdo-not-print\n%s  nextPYP.sif # %s[31mtrailing\n' "$esc" "$hash" "$esc" > "$MAN/SHA256SUMS"
files=$(np_manifest_files "$MAN/SHA256SUMS")
[ "$files" = "nextPYP.sif" ] || fail "a manifest comment was used as a file name: $files"
out=$(np_verify_tree "$MAN" "$MAN/SHA256SUMS")
printf '%s\n' "$out" | grep -q 'checksum ok: nextPYP.sif' || fail "the real file was not checked: $out"
if printf '%s' "$out" | grep -q 'do-not-print'; then
	fail "a manifest comment was printed"
fi
if printf '%s' "$out" | grep -q 'trailing'; then
	fail "a trailing manifest comment was printed"
fi
grep -q '500 characters' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not describe note cleaning"

echo "118. a filesystem check that does not answer names the hung mount"
HUNG=$SCRATCH/fake-timeout
cat > "$HUNG" << 'EOF'
#!/bin/sh
exit 124
EOF
chmod 0755 "$HUNG"
NP_TIMEOUT=$HUNG np_free_kib /tmp >"$SCRATCH/hung-kib.out" 2>"$SCRATCH/hung-kib.err"
[ ! -s "$SCRATCH/hung-kib.out" ] || fail "a hung disk check still printed a size"
grep -q '/tmp is not responding (hung mount?)' "$SCRATCH/hung-kib.err" || fail "a hung disk check was not named"
me=$(id -un)
mkdir -p "$SCRATCH/hung-dir"
set +e
( NP_TIMEOUT=$HUNG np_can_reach "$me" "$SCRATCH/hung-dir" >"$SCRATCH/hung-reach.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 1 ] || fail "a hung permission check exited $rc, expected 1"
grep -q 'not responding (hung mount?)' "$SCRATCH/hung-reach.out" || fail "a hung permission check was not named"
if grep -q 'cannot open' "$SCRATCH/hung-reach.out"; then
	fail "a hung permission check was reported as access denied"
fi
set +e
( NP_TIMEOUT=$HUNG np_reflink_supported "$SCRATCH" >"$SCRATCH/hung-reflink.out" 2>&1 )
rc=$?
set -e
[ "$rc" != 0 ] || fail "a hung reflink probe reported success"
grep -q 'not responding (hung mount?)' "$SCRATCH/hung-reflink.out" || fail "a hung reflink probe was not named"
NP_TIMEOUT=$HUNG np_sample_size "$SCRATCH/hung-dir" 0 >"$SCRATCH/hung-stat.out" 2>"$SCRATCH/hung-stat.err"
[ "$(cat "$SCRATCH/hung-stat.out")" = 0 ] || fail "a hung stat did not return 0"
grep -q 'not responding (hung mount?)' "$SCRATCH/hung-stat.err" || fail "a hung stat was not named"
kib=$(np_free_kib "${TMPDIR:-/tmp}")
case "$kib" in
	''|*[!0-9]*) fail "free space was not a number: [$kib]" ;;
esac
grep -q 'not responding (hung mount?)' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name a hung mount"

echo "119. an interrupted download keeps the partial file and exits 130"
PAUSE=$SCRATCH/pause-dl
mkdir -p "$PAUSE"
printf 'live\n' > "$PAUSE/nextPYP.sif"
printf 'partial-bytes\n' > "$PAUSE/nextPYP.sif.partial"
WGET130=$SCRATCH/wget130
printf '#!/bin/sh\nexit 130\n' > "$WGET130"
chmod 0755 "$WGET130"
printf 'HTTP/1.1 200 OK\nAccept-Ranges: bytes\nContent-Length: 1073741824\n' > "$SCRATCH/pause-headers"
set +e
( unset PYP_DIST
  NP_WGET=$WGET130 NP_HEADERS=$SCRATCH/pause-headers \
    np_fetch_file "https://nextpyp.app/files/pyp/1/nextPYP.sif" "$PAUSE/nextPYP.sif" nextPYP.sif 1 \
    >"$SCRATCH/pause.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 130 ] || fail "an interrupted download exited $rc, expected 130"
grep -q 'paused at 0.0 GiB of 1.0 GiB; re-run the same command to resume.' "$SCRATCH/pause.out" || fail "the pause line was not printed: $(cat "$SCRATCH/pause.out")"
[ "$(cat "$PAUSE/nextPYP.sif")" = "live" ] || fail "an interrupted download replaced the live file"
grep -q 'partial-bytes' "$PAUSE/nextPYP.sif.partial" || fail "the partial file was not kept"
grep -q 'paused at N GiB of M GiB' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not describe an interrupted download"

echo "120. a damaged installed.toml is treated as unknown"
BROKE=$SCRATCH/broke-installed
mkdir -p "$BROKE/containers" "$BROKE/local"
printf 'version = "9.9.9"\nthis is not a setting\n' > "$BROKE/installed.toml"
NP_HERE=$BROKE np_installed_get version >"$SCRATCH/broke.out" 2>"$SCRATCH/broke.err"
[ ! -s "$SCRATCH/broke.out" ] || fail "a damaged record still supplied a version: [$(cat "$SCRATCH/broke.out")]"
grep -q 'could not be parsed' "$SCRATCH/broke.err" || fail "a damaged record was not named"
ver=$(NP_HERE=$BROKE np_current_version 2>/dev/null)
case "$ver" in
	unknown-*) ;;
	*) fail "a damaged record version was $ver" ;;
esac
NP_HERE=$BROKE np_installed_get owner >"$SCRATCH/broke-again.out" 2>"$SCRATCH/broke-again.err"
[ ! -s "$SCRATCH/broke-again.err" ] || fail "the parse warning was repeated"
printf 'version = "1.2.0\n' > "$BROKE/installed.toml"
NP_INSTALLED_BROKEN_FILE=""
out=$(NP_HERE=$BROKE np_installed_get version 2>"$SCRATCH/broke-quote.err")
[ -z "$out" ] || fail "an unclosed quote still supplied a version: [$out]"
grep -q 'could not be parsed' "$SCRATCH/broke-quote.err" || fail "an unclosed quote was accepted"
hex=$(awk 'BEGIN { for (i = 0; i < 64; i++) printf "a" }')
printf 'version = "1.2.0"\nsha256 %s workflows/job.toml\n' "$hex" > "$BROKE/installed.toml"
NP_INSTALLED_BROKEN_FILE=""
got=$(NP_HERE=$BROKE np_installed_get version)
[ "$got" = "1.2.0" ] || fail "a checksum line made a valid record fail: [$got]"
NP_INSTALLED_BROKEN=0
grep -q 'could not be parsed' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not describe a damaged installed.toml"

echo "121. a machine that is not x86_64 is refused before a download"
set +e
( NP_ARCH=aarch64 np_require_arch >"$SCRATCH/arch.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "aarch64 exited $rc, expected 3"
grep -q 'This machine is aarch64.' "$SCRATCH/arch.out" || fail "the machine type was not named"
grep -q 'x86_64 only' "$SCRATCH/arch.out" || fail "the supported architecture was not named"
NP_ARCH=x86_64 np_require_arch
stage=$(NP_HERE=$NP_HERE np_staging_dir 8.8.8)
rm -rf "$stage"
set +e
( NP_ARCH=aarch64 np_prefetch 8.8.8 >"$SCRATCH/arch-prefetch.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "an aarch64 prefetch exited $rc, expected 3"
[ ! -d "$stage" ] || fail "an aarch64 prefetch created a staging directory"
grep -q '``x86_64`` only' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install.rst" || fail "the install page does not name the architecture"

echo "122. the docs name the residual wget -O risk"
PYDOCS=$(cd "$ROOT/../.." && pwd)/pyp/docs
grep -q 'wget -O containers/pyp.sif' "$PYDOCS/start/upgrade.rst" || fail "the upgrade page does not name wget -O"
grep -q 'can write the shared executables directory' "$PYDOCS/start/upgrade.rst" || fail "the upgrade page does not name who can still replace the container"
grep -q 'Do not replace it with wget -O' "$PYDOCS/help/troubleshooting.rst" || fail "troubleshooting does not quote the regular-file warning"
grep -q 'truncates the live container while jobs are using it' "$PYDOCS/help/troubleshooting.rst" || fail "troubleshooting does not quote the truncated-container warning"

echo "123. a terminal can drop the previous container when the peak does not fit"
PEAK=$SCRATCH/peak-container.sif
printf 'container-bytes\n' > "$PEAK"
pkib=$(du -sk "$PEAK" | awk '{print $1}')
[ "$pkib" -ge 1 ] || fail "the staged container size was $pkib"
pmid=$((pkib + 1))
set +e
( NP_FREE_KIB=$pmid np_confirm_peak_space "$PEAK" </dev/null >"$SCRATCH/peak-no.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "a non-interactive peak check exited $rc, expected 3"
grep -q 'PYP_KEEP_PREVIOUS=false' "$SCRATCH/peak-no.out" || fail "the non-interactive peak check did not name the setting"
set +e
( NP_FREE_KIB=$pmid NP_TTY=1 NP_READ_LINE=n np_confirm_peak_space "$PEAK" >"$SCRATCH/peak-n.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "a declined peak question exited $rc, expected 3"
kept=$(NP_FREE_KIB=$pmid NP_TTY=1 NP_READ_LINE=y np_confirm_peak_space "$PEAK" >"$SCRATCH/peak-y.out" 2>&1
	printf '%s' "$PYP_KEEP_PREVIOUS")
[ "$kept" = "false" ] || fail "accepting the question did not drop the previous container: [$kept]"
grep -q 'will not be kept' "$SCRATCH/peak-y.out" || fail "the accepted question did not say what happens"
set +e
( NP_FREE_KIB=0 NP_TTY=1 NP_READ_LINE=y np_confirm_peak_space "$PEAK" >"$SCRATCH/peak-tiny.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "a filesystem that cannot hold the new container exited $rc, expected 3"
grep -q 'stage the container' "$SCRATCH/peak-tiny.out" || fail "a too-small filesystem was treated as a previous-container question"
grep -q 'Continue without keeping the previous container?' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not describe the peak question"

echo "124. upgrade progress lines are numbered"
NP_PHASE_I=0
NP_PHASE_N=3
numbered=$(np_phase_begin "download"; np_phase_end)
printf '%s\n' "$numbered" | grep -q '\[1/3\] download$' || fail "the phase did not start numbered: $numbered"
printf '%s\n' "$numbered" | grep -q '\[1/3\] download done in ' || fail "the phase did not finish numbered: $numbered"
plain=$(unset NP_PHASE_N; NP_PHASE_I=0 np_phase_begin "snapshot")
printf '%s\n' "$plain" | grep -q '\[1\] snapshot' || fail "a phase without a total was not numbered: $plain"
grep -q '\[1/3\] download' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not show a numbered phase"

echo "125. a terminal chooses drain, wait, or proceed while jobs are running"
JOBBIN=$SCRATCH/job-bin
JOBHERE=$SCRATCH/job-choice
mkdir -p "$JOBBIN" "$JOBHERE"
printf 'version = "1.0.0"\n' > "$JOBHERE/installed.toml"
cat > "$JOBBIN/activejobs" << 'EOF'
#!/bin/sh
if [ -n "${NP_JOB_FLAG:-}" ] && [ -f "$NP_JOB_FLAG" ]; then
	exit 0
fi
if [ -n "${NP_JOB_FLAG:-}" ]; then
	touch "$NP_JOB_FLAG"
fi
printf '%s\n' "$NP_JOB_ROW"
EOF
chmod 0755 "$JOBBIN/activejobs"
legacy=$'JOB\trunning\t\tlegacy'
printf 'p\nnope\n' > "$SCRATCH/answers-bad"
rc=0
( trap - EXIT
	NP_TTY=1 NP_ANSWER_FILE=$SCRATCH/answers-bad NP_SCRIPT=$JOBBIN/activejobs NP_JOB_ROW="$legacy" \
	NP_HERE=$JOBHERE np_confirm_upgrade 1.2.0 >"$SCRATCH/jobs-badver.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "proceed with the wrong version exited $rc, expected 8"
grep -q 'version did not match' "$SCRATCH/jobs-badver.out" || fail "the version check was not named"
[ ! -e "$JOBHERE/maintenance" ] || fail "a refused proceed turned maintenance on"
printf 'p\n1.2.0\n' > "$SCRATCH/answers-ok"
rc=0
( trap - EXIT
	NP_TTY=1 NP_ANSWER_FILE=$SCRATCH/answers-ok NP_SCRIPT=$JOBBIN/activejobs NP_JOB_ROW="$legacy" \
	NP_HERE=$JOBHERE np_confirm_upgrade 1.2.0 >"$SCRATCH/jobs-proceed.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || { cat "$SCRATCH/jobs-proceed.out" >&2; fail "proceed with the right version exited $rc"; }
grep -q 'Pause new jobs and wait for running ones to finish (recommended)' "$SCRATCH/jobs-proceed.out" || fail "drain was not offered"
grep -q 'Wait without pausing' "$SCRATCH/jobs-proceed.out" || fail "wait was not offered"
grep -q 'Upgrade now; running jobs finish on the old version' "$SCRATCH/jobs-proceed.out" || fail "proceed was not offered"
[ ! -e "$JOBHERE/maintenance" ] || fail "proceed turned maintenance on"
rm -f "$SCRATCH/job-flag"
printf 'd\n' > "$SCRATCH/answers-d"
rc=0
( trap - EXIT
	NP_TTY=1 NP_ANSWER_FILE=$SCRATCH/answers-d NP_JOB_FLAG=$SCRATCH/job-flag NP_SCRIPT=$JOBBIN/activejobs \
	NP_JOB_ROW="$legacy" NP_HERE=$JOBHERE np_confirm_upgrade 1.2.0 >"$SCRATCH/jobs-drain.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || { cat "$SCRATCH/jobs-drain.out" >&2; fail "drain exited $rc"; }
[ -f "$JOBHERE/maintenance" ] || fail "drain did not turn maintenance on"
grep -q 'No running or queued SLURM jobs remain.' "$SCRATCH/jobs-drain.out" || fail "drain did not wait until idle"
rm -f "$JOBHERE/maintenance" "$SCRATCH/job-flag"
printf 'w\n' > "$SCRATCH/answers-w"
rc=0
( trap - EXIT
	NP_TTY=1 NP_ANSWER_FILE=$SCRATCH/answers-w NP_JOB_FLAG=$SCRATCH/job-flag NP_SCRIPT=$JOBBIN/activejobs \
	NP_JOB_ROW="$legacy" NP_HERE=$JOBHERE np_confirm_upgrade 1.2.0 >"$SCRATCH/jobs-wait.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || { cat "$SCRATCH/jobs-wait.out" >&2; fail "wait exited $rc"; }
[ ! -e "$JOBHERE/maintenance" ] || fail "wait turned maintenance on"
grep -q 'No running or queued SLURM jobs remain.' "$SCRATCH/jobs-wait.out" || fail "wait did not wait until idle"
retry=$'JOB\trunning\t/containers/pyp-1.2.0.sif\trefine'
printf '\n' > "$SCRATCH/answers-empty"
rc=0
( trap - EXIT
	NP_TTY=1 NP_ANSWER_FILE=$SCRATCH/answers-empty NP_SCRIPT=$JOBBIN/activejobs NP_JOB_ROW="$retry" \
	NP_HERE=$JOBHERE np_confirm_upgrade 1.2.0 >"$SCRATCH/jobs-now.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || { cat "$SCRATCH/jobs-now.out" >&2; fail "the default proceed exited $rc"; }
grep -q 'Upgrading now is the default' "$SCRATCH/jobs-now.out" || fail "a retrying job did not default to upgrading now"
[ ! -e "$JOBHERE/maintenance" ] || fail "the default proceed turned maintenance on"
grep -q 'Pause new jobs and wait for running ones to finish (recommended)' \
	"$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the job choices"

echo "126. a local distribution copy uses rsync --partial when rsync is available"
RSYNCDIST=$SCRATCH/rsync-dist
mkdir -p "$RSYNCDIST" "$SCRATCH/rsync-out"
printf 'payload\n' > "$RSYNCDIST/nextPYP.sif"
cat > "$SCRATCH/fake-rsync" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" > "$NP_RSYNC_LOG"
while [ "$#" -gt 2 ]; do
	shift
done
cp -a "$1" "$2"
EOF
chmod 0755 "$SCRATCH/fake-rsync"
PYP_DIST=$RSYNCDIST NP_RSYNC=$SCRATCH/fake-rsync NP_RSYNC_LOG=$SCRATCH/rsync.log \
	np_fetch_file "https://nextpyp.app/files/pyp/1/nextPYP.sif" \
	"$SCRATCH/rsync-out/nextPYP.sif" nextPYP.sif 1
grep -q -- '--partial' "$SCRATCH/rsync.log" || fail "the local copy did not ask rsync to keep a partial file"
[ "$(cat "$SCRATCH/rsync-out/nextPYP.sif")" = "payload" ] || fail "the rsync copy did not land in the destination"
PYP_DIST=$RSYNCDIST NP_NO_RSYNC=1 \
	np_fetch_file "https://nextpyp.app/files/pyp/1/nextPYP.sif" \
	"$SCRATCH/rsync-out/plain.sif" nextPYP.sif 1
[ "$(cat "$SCRATCH/rsync-out/plain.sif")" = "payload" ] || fail "the plain copy did not land in the destination"
grep -q 'rsync -a --partial' "$ROOT/install" || fail "the installer does not use rsync --partial"
grep -q 'rsync -a --partial' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install-offline.rst" || fail "the offline page does not name rsync --partial"

echo "127. doctor prints the verdict first and the details with -v"
OKDOC=$SCRATCH/doctor-ok
mkdir -p "$OKDOC/containers"
printf 'container\n' > "$OKDOC/containers/pyp-1.2.0.sif"
ln -s pyp-1.2.0.sif "$OKDOC/containers/pyp.sif"
printf 'version = "1.2.0"\n' > "$OKDOC/installed.toml"
brief=$(NP_HERE=$OKDOC NP_LOCAL=$OKDOC NP_SHARED=$OKDOC NP_SHARED_EXEC=$OKDOC NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= np_doctor)
first=$(printf '%s\n' "$brief" | head -n 1)
[ "$first" = "doctor: ok" ] || fail "the first doctor line was [$first]"
if printf '%s\n' "$brief" | grep -q '^version:'; then
	fail "doctor printed details without -v"
fi
full=$(NP_HERE=$OKDOC NP_LOCAL=$OKDOC NP_SHARED=$OKDOC NP_SHARED_EXEC=$OKDOC NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= NP_DOCTOR_VERBOSE=1 np_doctor)
first=$(printf '%s\n' "$full" | head -n 1)
[ "$first" = "doctor: ok" ] || fail "the verbose doctor line was [$first]"
printf '%s\n' "$full" | grep -q '^version:' || fail "doctor -v did not print the version"
BADDOC=$SCRATCH/doctor-brief
mkdir -p "$BADDOC/containers"
printf 'container\n' > "$BADDOC/containers/pyp-1.2.0.sif"
ln -s pyp-1.2.0.sif "$BADDOC/containers/pyp.sif"
printf 'not a record\n' > "$BADDOC/installed.toml"
rc=0
brief=$(NP_HERE=$BADDOC NP_LOCAL=$BADDOC NP_SHARED=$BADDOC NP_SHARED_EXEC=$BADDOC NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= np_doctor 2>/dev/null) || rc=$?
[ "$rc" = 1 ] || fail "a damaged install exited $rc, expected 1"
first=$(printf '%s\n' "$brief" | head -n 1)
[ "$first" = "doctor: problems found" ] || fail "the problem line was [$first]"
printf '%s\n' "$brief" | grep -q '^PROBLEM:.*could not be read or parsed' || fail "doctor did not name the damaged record without -v: $brief"
if printf '%s\n' "$brief" | grep -q '^version:'; then
	fail "doctor printed advisory details without -v"
fi
full=$(NP_HERE=$BADDOC NP_LOCAL=$BADDOC NP_SHARED=$BADDOC NP_SHARED_EXEC=$BADDOC NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= NP_DOCTOR_VERBOSE=1 np_doctor 2>/dev/null || true)
printf '%s\n' "$full" | grep -q 'could not be read or parsed' || fail "doctor -v did not name the damaged record"
grep -q -- '--verbose' "$ROOT/nextpyp" || fail "nextpyp doctor does not accept -v"
PYP_DOCS=${PYP_DOCS:-/fastrs/bartesaghi/ab690/nextpyp/pyp/docs}
grep -q 'doctor: ok' "$PYP_DOCS/start/operate.rst" || fail "the operate page does not name the doctor verdict"
grep -q 'PROBLEM:' "$PYP_DOCS/start/operate.rst" || fail "the operate page does not name PROBLEM lines"

echo "128. a mistyped command names the nearest subcommand"
assert_eq "$(np_suggest_command upgarde)" "upgrade"
assert_eq "$(np_suggest_command docter)" "doctor"
assert_eq "$(np_suggest_command activjobs)" "activejobs"
assert_eq "$(np_suggest_command UPGRADE)" "upgrade"
assert_eq "$(np_suggest_command back)" "backup-db"
assert_eq "$(np_suggest_command prun)" "prune"
assert_eq "$(np_suggest_command user-ad)" "user-add"
if np_suggest_command zzzz >/dev/null; then
	fail "an unrelated word was given a suggestion"
fi
if np_suggest_command up >/dev/null; then
	fail "upgrade and upgrade-users were both suggested"
fi
if np_suggest_command user >/dev/null; then
	fail "user-add and user-remove were both suggested"
fi
while IFS= read -r cmd; do
	[ -n "$cmd" ] || continue
	grep -q "^  $cmd)" "$ROOT/nextpyp" || fail "nextpyp has no command $cmd"
done < <(np_command_names)
out=$(bash "$ROOT/nextpyp" upgarde 2>&1 || true)
printf '%s\n' "$out" | grep -q 'Unknown command: upgarde' || fail "the typo was not named"
printf '%s\n' "$out" | grep -q 'Did you mean: nextpyp upgrade' || fail "upgrade was not suggested"
out=$(bash "$ROOT/nextpyp" 2>&1 || true)
printf '%s\n' "$out" | grep -q '^Usage:' || fail "a missing command did not print usage"
if printf '%s\n' "$out" | grep -q 'Unknown command'; then
	fail "a missing command was called unknown"
fi
grep -q 'Did you mean: nextpyp upgrade' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name the suggestion"

echo "129. the success summary is an ASCII box"
SUMBOX=$SCRATCH/summary-box
mkdir -p "$SUMBOX"
printf 'version = "1.2.0"\nmode = "script"\n' > "$SUMBOX/installed.toml"
printf 'webhost = "http://127.0.0.1:8080"\n' > "$SUMBOX/config.toml"
box=$(NP_HERE=$SUMBOX NP_LOCAL=$SUMBOX/local NP_SHARED=$SUMBOX/shared NP_SHARED_EXEC=$SUMBOX/exec \
	NP_CONTAINERS=$SUMBOX/missing-containers NP_TRANSCRIPT=$SUMBOX/logs/upgrade.log \
	np_summary 1.2.0)
first=$(printf '%s\n' "$box" | head -n 1)
last=$(printf '%s\n' "$box" | tail -n 1)
case "$first" in
	'+-'*'+') ;;
	*) fail "the summary did not open with an ASCII rule [$first]" ;;
esac
[ "$first" = "$last" ] || fail "the summary rules differ"
printf '%s\n' "$box" | grep -q '^| nextPYP 1.2.0 is installed\. *|$' || fail "the version line is not inside the box"
printf '%s\n' "$box" | grep -q "^| start: \"$SUMBOX/nextpyp\" start *|$" || fail "the start line is not inside the box"
width=$(printf '%s' "$first" | wc -c)
while IFS= read -r line || [ -n "$line" ]; do
	[ "$(printf '%s' "$line" | wc -c)" = "$width" ] || fail "a summary line is a different width [$line]"
done <<EOF
$box
EOF
if printf '%s\n' "$box" | LC_ALL=C grep -q '[^ -~]'; then
	fail "the summary box contains a non-ASCII character"
fi
grep -q 'box made only of' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the ASCII box"

echo "130. a terminal asks every 10 minutes who still has a job"
WAITBIN=$SCRATCH/wait-bin
mkdir -p "$WAITBIN"
cat > "$WAITBIN/activejobs" << 'EOF'
#!/bin/sh
printf '%s\n' "$NP_JOB_ROW"
EOF
chmod 0755 "$WAITBIN/activejobs"
printf 'p\n' > "$SCRATCH/wait-proceed"
asked=$(NP_TTY=1 NP_WAIT_PROMPT_SEC=0 NP_POLL_SECONDS=30 NP_UPGRADE_TIMEOUT=1h \
	NP_ANSWER_FILE=$SCRATCH/wait-proceed NP_SCRIPT=$WAITBIN/activejobs \
	NP_JOB_ROW=$'JOB\trunning\t/containers/pyp.sif\trefine\talice' \
	np_wait_for_jobs)
printf '%s\n' "$asked" | grep -q 'Still waiting on 1 jobs.' || fail "the 10-minute question was not asked"
printf '%s\n' "$asked" | grep -q '  alice  running  refine' || fail "the waiting job did not name its owner"
printf '%s\n' "$asked" | grep -q 'Keep waiting \[w\] or upgrade now \[p\]?' || fail "the wait choice was not offered"
if printf '%s\n' "$asked" | grep -q 'Timeout reached'; then
	fail "a 10-minute question was reported as the timeout"
fi
printf 'w\n' > "$SCRATCH/wait-again"
cat > "$WAITBIN/activejobs" << 'EOF'
#!/bin/sh
n=0
[ -f "$NP_WAIT_CALLS" ] && n=$(cat "$NP_WAIT_CALLS")
n=$((n + 1))
printf '%s\n' "$n" > "$NP_WAIT_CALLS"
if [ "$n" -le 2 ]; then
	printf '%s\n' "$NP_JOB_ROW"
fi
EOF
: > "$SCRATCH/wait-calls"
kept=$(NP_TTY=1 NP_WAIT_PROMPT_SEC=0 NP_POLL_SECONDS=1 NP_UPGRADE_TIMEOUT=1h \
	NP_ANSWER_FILE=$SCRATCH/wait-again NP_SCRIPT=$WAITBIN/activejobs \
	NP_WAIT_CALLS=$SCRATCH/wait-calls \
	NP_JOB_ROW=$'JOB\trunning\t/containers/pyp.sif\trefine\talice' \
	np_wait_for_jobs)
printf '%s\n' "$kept" | grep -q 'No running or queued SLURM jobs remain.' || fail "keeping the wait did not finish when the job ended"
rc=0
( trap - EXIT
	NP_WAIT_PROMPT_SEC=0 NP_POLL_SECONDS=30 NP_UPGRADE_TIMEOUT=0 \
	NP_SCRIPT=$WAITBIN/activejobs NP_WAIT_CALLS=$SCRATCH/wait-hard-calls \
	NP_JOB_ROW=$'JOB\trunning\t/containers/pyp.sif\trefine\talice' \
	np_wait_for_jobs </dev/null >"$SCRATCH/wait-hard.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "a non-interactive timeout exited $rc, expected 8"
grep -q 'when the timeout ended' "$SCRATCH/wait-hard.out" || fail "the non-interactive timeout was not named"
if grep -q 'Keep waiting' "$SCRATCH/wait-hard.out"; then
	fail "a non-interactive timeout asked the terminal"
fi
grep -q 'every 10 minutes' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the 10-minute question"

echo "131. a root-owned install is given to the administrator once"
OWN=$SCRATCH/own-install
mkdir -p "$OWN/install/workflows" "$OWN/local/db" "$OWN/shared/user-processors" "$OWN/exec/containers" "$OWN/exec/workflows"
printf 'web\n' > "$OWN/install/nextPYP.sif"
printf 'flow\n' > "$OWN/install/workflows/job.toml"
printf 'db\n' > "$OWN/local/db/mongod.lock"
printf 'user\n' > "$OWN/shared/user-processors/user-processor-bob"
printf 'container\n' > "$OWN/exec/containers/pyp.sif"
printf 'flow\n' > "$OWN/exec/workflows/a.toml"
printf 'version = "1.0.0"\nowner = "root"\n' > "$OWN/install/installed.toml"
cat > "$SCRATCH/stat-owner" << 'EOF'
#!/bin/sh
case "$1" in
	*/local|*/local/*|*/shared|*/shared/*) printf '%s\n' bob ;;
	*) printf '%s\n' root ;;
esac
EOF
chmod 0755 "$SCRATCH/stat-owner"
cat > "$SCRATCH/fake-chown" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_CHOWN_LOG"
EOF
chmod 0755 "$SCRATCH/fake-chown"
: > "$SCRATCH/chown.log"
conv=$(NP_HERE=$OWN/install NP_LOCAL=$OWN/local NP_SHARED=$OWN/shared NP_SHARED_EXEC=$OWN/exec \
	NP_STAT_OWNER=$SCRATCH/stat-owner NP_CHOWN=$SCRATCH/fake-chown NP_CHOWN_LOG=$SCRATCH/chown.log \
	np_convert_root_install alice)
printf '%s\n' "$conv" | grep -q 'Converting a root-owned install to admin-owned. This happens once.' || fail "the conversion was not announced"
grep -q 'nextPYP.sif' "$SCRATCH/chown.log" || fail "the website container was not given to the administrator"
grep -q 'containers/pyp.sif' "$SCRATCH/chown.log" || fail "the compute container was not given to the administrator"
grep -q 'workflows/job.toml' "$SCRATCH/chown.log" || fail "a workflow was not given to the administrator"
if grep -q 'mongod.lock' "$SCRATCH/chown.log"; then
	fail "the database was given to the administrator"
fi
if grep -q 'user-processor-bob' "$SCRATCH/chown.log"; then
	fail "a shared user helper was given to the administrator"
fi
assert_eq "$(NP_HERE=$OWN/install np_installed_get owner)" "alice"
: > "$SCRATCH/chown.log"
PYP_ALLOW_ROOT_OWNER=true NP_HERE=$OWN/install NP_LOCAL=$OWN/local NP_SHARED=$OWN/shared \
	NP_SHARED_EXEC=$OWN/exec NP_STAT_OWNER=$SCRATCH/stat-owner NP_CHOWN=$SCRATCH/fake-chown \
	NP_CHOWN_LOG=$SCRATCH/chown.log np_convert_root_install alice
[ ! -s "$SCRATCH/chown.log" ] || fail "PYP_ALLOW_ROOT_OWNER still changed ownership"
cat > "$SCRATCH/stat-mixed" << 'EOF'
#!/bin/sh
case "$1" in
	*/nextPYP.sif) printf '%s\n' root ;;
	*) printf '%s\n' alice ;;
esac
EOF
chmod 0755 "$SCRATCH/stat-mixed"
rc=0
mixed=$(NP_HERE=$OWN/install NP_LOCAL=$OWN/local NP_SHARED=$OWN/shared NP_SHARED_EXEC=$OWN/exec \
	NP_STAT_OWNER=$SCRATCH/stat-mixed np_doctor_ownership) || rc=$?
[ "$rc" = 0 ] || fail "mixed ownership exited $rc, expected 0"
printf '%s\n' "$mixed" | grep -q 'mixed ownership' || fail "mixed ownership was not named"
printf 'version = "1.0.0"\nowner = "root"\n' > "$OWN/install/installed.toml"
rootlay=$(NP_HERE=$OWN/install NP_LOCAL=$OWN/local NP_SHARED=$OWN/shared NP_SHARED_EXEC=$OWN/exec \
	NP_STAT_OWNER=$SCRATCH/stat-owner np_doctor_ownership)
printf '%s\n' "$rootlay" | grep -q 'layout: root-owned' || fail "a root-owned install was not named"
grep -q 'mixed ownership' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not name mixed ownership"

echo "131b. program-file listing prunes local/shared when config uses another mount path"
ALIAS=$SCRATCH/alias-install
mkdir -p "$ALIAS/install/workflows" "$ALIAS/install/local/db" "$ALIAS/install/shared/sessions/deep"
printf 'web\n' > "$ALIAS/install/nextPYP.sif"
printf 'db\n' > "$ALIAS/install/local/db/mongod.lock"
printf 'session\n' > "$ALIAS/install/shared/sessions/deep/huge.dat"
# Config names the same trees through a path find would not prune by string match.
listed=$(NP_HERE=$ALIAS/install \
	NP_LOCAL=$ALIAS/other/local \
	NP_SHARED=$ALIAS/other/shared \
	NP_SHARED_EXEC=$ALIAS/install \
	np_list_program_files)
printf '%s\n' "$listed" | grep -q 'nextPYP.sif' || fail "program files omitted the website container"
if printf '%s\n' "$listed" | grep -q 'mongod.lock'; then
	fail "program files walked local/ when NP_LOCAL used another mount path"
fi
if printf '%s\n' "$listed" | grep -q 'huge.dat'; then
	fail "program files walked shared/ when NP_SHARED used another mount path"
fi
: > "$SCRATCH/alias-chown.log"
conv=$(NP_HERE=$ALIAS/install \
	NP_LOCAL=$ALIAS/other/local \
	NP_SHARED=$ALIAS/other/shared \
	NP_SHARED_EXEC=$ALIAS/install \
	NP_STAT_OWNER=$SCRATCH/stat-owner \
	NP_CHOWN=$SCRATCH/fake-chown \
	NP_CHOWN_LOG=$SCRATCH/alias-chown.log \
	np_convert_root_install alice)
printf '%s\n' "$conv" | grep -q 'Converting a root-owned install' || fail "alias-path conversion was not announced"
if grep -q 'huge.dat\|mongod.lock' "$SCRATCH/alias-chown.log"; then
	fail "alias-path conversion chowned a data file under local/ or shared/"
fi
grep -q 'nextPYP.sif' "$SCRATCH/alias-chown.log" || fail "alias-path conversion skipped the website container"

echo "132. the SLURM template is installed with the release"
PEBDIST=$SCRATCH/peb-dist
PEBHOME=$SCRATCH/peb-home
mkdir -p "$PEBHOME" "$PEBDIST/templates"
stage_release "$PEBDIST" peb
printf '#SBATCH --account=lab\n' > "$PEBDIST/templates/default.peb"
if grep -q 'templates/default.peb' "$PEBDIST/SHA256SUMS"; then
	fail "the fixture manifest named the template"
fi
saved_here=$NP_HERE
NP_HERE=$PEBHOME
NP_LOCK_HELD=1 PYP_DIST=$PEBDIST np_prefetch 5.0.0
cmp -s "$(np_staging_dir 5.0.0)/templates/default.peb" "$PEBDIST/templates/default.peb" \
	|| fail "a manifest that omits the template did not stage it"
rm -f "$PEBDIST/SHA256SUMS"
NP_LOCK_HELD=1 PYP_DIST=$PEBDIST np_prefetch 5.0.1
cmp -s "$(np_staging_dir 5.0.1)/templates/default.peb" "$PEBDIST/templates/default.peb" \
	|| fail "the built-in file list did not stage the template"
rm -rf "$PEBDIST/templates"
NP_LOCK_HELD=1 PYP_DIST=$PEBDIST np_prefetch 5.0.2
[ ! -f "$(np_staging_dir 5.0.2)/templates/default.peb" ] || fail "a missing template stopped being optional"
mkdir -p "$PEBHOME/.staging/9/templates" "$PEBHOME/.staging/9/lib" "$PEBHOME/exec"
printf '#SBATCH --account=lab\n' > "$PEBHOME/.staging/9/templates/default.peb"
printf 'phase2\n' > "$PEBHOME/.staging/9/lib/nextpyp-phase2.sh"
printf 'config\n' > "$PEBHOME/.staging/9/nextpyp-config"
np_install_publish_tree "$PEBHOME" 9 "$PEBHOME/exec"
cmp -s "$PEBHOME/templates/default.peb" <(printf '#SBATCH --account=lab\n') \
	|| fail "publishing did not put the template in the install directory"
[ ! -f "$PEBHOME/.staging/9/templates/default.peb" ] || fail "the staged template was not moved"
cmp -s "$PEBHOME/lib/nextpyp-phase2.sh" <(printf 'phase2\n') \
	|| fail "publishing did not put the wizard library in the install directory"
cmp -s "$PEBHOME/nextpyp-config" <(printf 'config\n') \
	|| fail "publishing did not put nextpyp-config in the install directory"
[ ! -f "$PEBHOME/.staging/9/lib/nextpyp-phase2.sh" ] || fail "the staged wizard library was not moved"
NP_HERE=$saved_here
grep -q 'templates/default.peb' "$ROOT/install" || fail "the installer does not download the SLURM template"
grep -q 'stage_file "$NEXT_DIR/run/cluster-templates/default.peb" templates/default.peb' "$ROOT/../scripts/release-version.sh" || fail "the nightly release does not publish templates/default.peb"
grep -q 'stage_versioned "$NEXT_DIR/run/install-rprox" install-rprox' "$ROOT/../scripts/release-version.sh" || fail "the nightly release does not stamp install-rprox"
grep -q 'stage_file "$NEXT_DIR/run/reverse-proxy.sif" reverse-proxy.sif' "$ROOT/../scripts/release-version.sh" || fail "the nightly release does not publish reverse-proxy.sif"
grep -q 'chmod a+rX,go-w' "$ROOT/../scripts/release-version.sh" || fail "publish still keeps group-write from the build tree"
grep -q 'dirname "$0"' "$ROOT/install-rprox" || fail "install-rprox saves the container in the caller's directory"
grep -q 'vmBuildReverseProxy' "$ROOT/../scripts/release-version.sh" || fail "the nightly release does not build the reverse proxy"
if grep -q 'tls =' "$ROOT/../reverse-proxy.def"; then
	fail "the reverse proxy start script runs tls as a command"
fi
grep -q 'SuccessExitStatus=SIGKILL' "$ROOT/packaging/nextPYP-rprox.service" || fail "the packaged reverse proxy treats a killed instance as a failed stop"
grep -q 'SuccessExitStatus=SIGKILL' "$ROOT/install-rprox" || fail "install-rprox treats a killed instance as a failed stop"
grep -q 'SuccessExitStatus=SIGKILL' "$ROOT/lib/nextpyp-phase2.sh" || fail "the installer reverse proxy unit treats a killed instance as a failed stop"
grep -q 'fetch_installer_file "lib/nextpyp-phase2.sh"' "$ROOT/install" || fail "the installer does not fetch the wizard library before the questions"
grep -q 'stdbuf -o0' "$ROOT/install" || fail "the install transcript is block-buffered, so wizard prompts never appear"
grep -q '%s \[%s\]:\\n' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard prompt has no newline, so it stays hidden while read waits"
[ "$(np_prompt_without_yesno_hint 'Install Apptainer now? [Y/n]')" = "Install Apptainer now?" ] || fail "a yes/no question keeps two defaults"
[ "$(np_prompt_without_yesno_hint 'Use it anyway? [y/N]')" = "Use it anyway?" ] || fail "a no-default question keeps two defaults"
[ "$(np_yesno_shown Y)" = "Y/n" ] || fail "a yes default hides the no answer"
[ "$(np_yesno_shown N)" = "y/N" ] || fail "a no default hides the yes answer"
printf '0\n' > "$SCRATCH/yn.count"
out=$(
	np_ask() {
		n=$(cat "$SCRATCH/yn.count")
		n=$((n + 1))
		printf '%s\n' "$n" > "$SCRATCH/yn.count"
		if [ "$n" = 1 ]; then
			printf '%s\n' k
		else
			printf '%s\n' n
		fi
	}
	unset PYP_YES
	np_ask_yesno "Install Apptainer and wget now?" Y
) 2>"$SCRATCH/yn.err"
assert_eq "$(printf '%s\n' "$out" | tail -n 1)" "N"
printf '%s\n' "$out" | grep -q 'Answer y or n' || fail "an invalid yes/no answer was not rejected: $out"
printf '0\n' > "$SCRATCH/yn.count"
out=$(
	np_ask() {
		n=$(cat "$SCRATCH/yn.count")
		n=$((n + 1))
		printf '%s\n' "$n" > "$SCRATCH/yn.count"
		if [ "$n" = 1 ]; then
			printf '%s\n' relative
		else
			printf '%s\n' /opt/nextpyp
		fi
	}
	unset PYP_YES
	np_ask_abs_path "Install directory" /opt/nextpyp
) 2>"$SCRATCH/path.err"
assert_eq "$(printf '%s\n' "$out" | tail -n 1)" "/opt/nextpyp"
printf '%s\n' "$out" | grep -q 'absolute path' || fail "a relative path was not rejected: $out"
grep -q 'getent passwd' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard summary does not check for an existing service account"
grep -q 'Use the existing service account' "$ROOT/lib/nextpyp-phase2.sh" || fail "an existing service account is still described as created"
grep -q 'np_ask "Service account"' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not ask for the service account"
grep -q 'Only root can create a service account' "$ROOT/lib/nextpyp-phase2.sh" || fail "the service-account question is not limited to root"
if [ "$(id -u)" != 0 ]; then
	nowrite=$SCRATCH/install-nowrite
	mkdir -p "$nowrite"
	chmod a-w "$nowrite"
	if np_can_write_install "$nowrite"; then
		fail "a directory this user cannot write was accepted as an install location"
	fi
	chmod u+w "$nowrite"
	np_can_write_install "$nowrite" || fail "a writable directory was refused as an install location"
fi
grep -q 'Use ${PYP_USER} anyway?' "$ROOT/lib/nextpyp-phase2.sh" || fail "a non-service account is not confirmed"
grep -q 'np_ask "Service group"' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not ask for the service group"
grep -q 'Create the group' "$ROOT/lib/nextpyp-phase2.sh" || fail "creating a group is not confirmed"
if grep -q 'PYP_ADVANCED' "$ROOT/lib/nextpyp-phase2.sh"; then
	fail "the service-account question is still limited to PYP_ADVANCED"
fi
printf '%s\n' 'nextpyp:x:999:988::/home/nextpyp:/bin/sh' > "$SCRATCH/getent-loginsh"
printf '%s\n' 'svc:x:998:988::/nonexistent:/usr/sbin/nologin' > "$SCRATCH/getent-nologin"
printf '%s\n' 'person:x:1001:1001::/home/person:/bin/bash' > "$SCRATCH/getent-person"
cat > "$SCRATCH/getent-kind" << 'EOF'
#!/bin/sh
case "$2" in
	nextpyp) cat "$NP_GETENT_ROW" ;;
	svc) printf '%s\n' 'svc:x:998:988::/nonexistent:/usr/sbin/nologin' ;;
	person) printf '%s\n' 'person:x:1001:1001::/home/person:/bin/bash' ;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/getent-kind"
assert_eq "$(NP_GETENT=$SCRATCH/getent-kind NP_GETENT_ROW=$SCRATCH/getent-loginsh np_account_kind nextpyp)" "system-login"
assert_eq "$(NP_GETENT=$SCRATCH/getent-kind np_account_kind svc)" "service"
assert_eq "$(NP_GETENT=$SCRATCH/getent-kind NP_LOGIN_UID_MIN=1000 np_account_kind person)" "login"
assert_eq "$(NP_GETENT=$SCRATCH/getent-kind np_account_kind nobody-here)" "missing"
# Directory logins are allowed as the service account on cluster installs.
PYP_PROFILE=cluster NP_GETENT=$SCRATCH/getent-kind NP_LOGIN_UID_MIN=1000 \
	np_require_service_account person \
	|| fail "a cluster install rejected a directory login as the service account"
# np_fail exits the process; run the refusal in a subshell.
if ( PYP_PROFILE=workstation NP_GETENT=$SCRATCH/getent-kind NP_LOGIN_UID_MIN=1000 \
	np_require_service_account person ) 2>/dev/null; then
	fail "a workstation install accepted a directory login as the service account"
fi
PYP_ALLOW_LOGIN_SERVICE=true PYP_PROFILE=workstation NP_GETENT=$SCRATCH/getent-kind NP_LOGIN_UID_MIN=1000 \
	np_require_service_account person \
	|| fail "PYP_ALLOW_LOGIN_SERVICE did not allow a directory login"
grep -q 'np_allow_login_service_account' "$ROOT/lib/nextpyp-phase2.sh" || fail "cluster directory accounts are not gated"
grep -q 'directory account' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not explain directory accounts"
printf 'efivarfs /sys/firmware/efi/efivars 131072 131033\nrootdev / 197062656 185632160\nbig /mnt/data 2000000000 1900000000\n' > "$SCRATCH/df-storage"
store=$(NP_DF=$SCRATCH/df-storage np_pick_storage 2>"$SCRATCH/df-storage.err")
assert_eq "$store" "/mnt/data"
grep -q '/sys/firmware/efi/efivars has' "$SCRATCH/df-storage.err" || fail "the disk survey was not shown separately"
if printf '%s\n' "$store" | grep -q 'KiB'; then
	fail "the recommended storage path included the disk survey"
fi
grep -q 'Command-line installs skip the wizard, so there is no .wizard.env to copy.' "$ROOT/install" \
	|| fail "a command-line install still requires .wizard.env when relocating"
grep -q 'download "$hereDo" "lib/nextpyp-phase2.sh"' "$ROOT/install" || fail "the installer does not download the wizard library"
grep -q 'download "$hereDo" "nextpyp-config"' "$ROOT/install" || fail "the installer does not download nextpyp-config"
grep -q 'lib/nextpyp-phase2.sh' "$ROOT/../scripts/release-version.sh" || fail "the nightly release does not publish the wizard library"
grep -q 'templates/default.peb' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/attach-slurm.rst" || fail "the SLURM page does not name the installed template"

echo "133. a second install names the lock holder's pid"
LOCKHOME=$SCRATCH/lock-pid
mkdir -p "$LOCKHOME"
cat > "$SCRATCH/hold-lock" << 'EOF'
#!/bin/bash
lock=$1
: >> "$lock"
exec 8<>"$lock"
flock 8
printf '%s\n' "$$" > "$lock"
sleep 30
EOF
chmod 0755 "$SCRATCH/hold-lock"
bash "$SCRATCH/hold-lock" "$LOCKHOME/.install.lock" &
holder=$!
i=0
while [ "$i" -lt 50 ]; do
	[ -s "$LOCKHOME/.install.lock" ] && break
	i=$((i + 1))
	sleep 0.1
done
[ -s "$LOCKHOME/.install.lock" ] || fail "the lock holder did not record its pid"
rc=0
( trap - EXIT
	NP_HERE=$LOCKHOME NP_LOCK_HELD=0 np_lock >"$SCRATCH/lock-flock.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "a held flock exited $rc, expected 8"
grep -q "Another install is in progress (pid $holder)." "$SCRATCH/lock-flock.out" || fail "the flock holder pid was not named"
kill "$holder" 2>/dev/null || true
wait "$holder" 2>/dev/null || true
(
	trap - EXIT
	NP_HERE=$LOCKHOME NP_LOCK_MKDIR=1 NP_LOCK_HELD=0 np_lock
	sleep 30
) &
holder=$!
i=0
while [ "$i" -lt 50 ]; do
	[ -s "$LOCKHOME/.install.lock.d/pid" ] && break
	i=$((i + 1))
	sleep 0.1
done
[ -s "$LOCKHOME/.install.lock.d/pid" ] || fail "the directory lock did not record its pid"
held=$(head -n 1 "$LOCKHOME/.install.lock.d/pid")
kill -0 "$held" 2>/dev/null || fail "the directory lock recorded a process that is not running"
rc=0
( trap - EXIT
	NP_HERE=$LOCKHOME NP_LOCK_MKDIR=1 NP_LOCK_HELD=0 np_lock >"$SCRATCH/lock-dir.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "a held directory lock exited $rc, expected 8"
grep -q "Another install is in progress (pid $held)." "$SCRATCH/lock-dir.out" || fail "the directory lock pid was not named"
kill "$holder" "$held" 2>/dev/null || true
wait "$holder" 2>/dev/null || true
i=0
while [ "$i" -lt 50 ]; do
	kill -0 "$held" 2>/dev/null || break
	i=$((i + 1))
	sleep 0.1
done
kill -0 "$held" 2>/dev/null && fail "the directory lock holder was still running"
rc=0
( trap - EXIT
	NP_HERE=$LOCKHOME NP_LOCK_MKDIR=1 NP_LOCK_HELD=0 np_lock >"$SCRATCH/lock-stale.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || fail "a directory lock for a finished process exited $rc"
grep -q 'in progress (pid' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name the lock pid"

echo "134. nextpyp logs shows one log file"
LOGHOME=$SCRATCH/log-home
mkdir -p "$LOGHOME/logs"
i=1
while [ "$i" -le 250 ]; do
	printf 'line %s\n' "$i" >> "$LOGHOME/logs/micromon"
	i=$((i + 1))
done
printf 'init-line\n' > "$LOGHOME/logs/init.log"
printf 'hp\n' > "$LOGHOME/logs/hostprocessor"
out=$(NP_HERE=$LOGHOME NP_LOCAL=$LOGHOME np_logs)
printf '%s\n' "$out" | grep -qx 'line 250' || fail "the newest website log line was omitted"
printf '%s\n' "$out" | grep -qx 'line 51' || fail "the 200-line window did not start at line 51"
if printf '%s\n' "$out" | grep -qx 'line 50'; then
	fail "logs printed more than 200 lines"
fi
out=$(NP_HERE=$LOGHOME NP_LOCAL=$LOGHOME np_logs init)
printf '%s\n' "$out" | grep -qx 'init-line' || fail "logs init did not show init.log"
cat > "$SCRATCH/fake-tail" << 'EOF'
#!/bin/sh
printf '%s\n' "$*"
exit 0
EOF
chmod 0755 "$SCRATCH/fake-tail"
out=$(NP_HERE=$LOGHOME NP_LOCAL=$LOGHOME NP_TAIL=$SCRATCH/fake-tail np_logs -f hostprocessor)
printf '%s\n' "$out" | grep -q -- '-n 200 -f' || fail "logs -f did not follow"
printf '%s\n' "$out" | grep -q 'logs/hostprocessor' || fail "logs -f did not select hostprocessor"
rc=0
( trap - EXIT
	NP_HERE=$LOGHOME NP_LOCAL=$LOGHOME np_logs nope >"$SCRATCH/logs-bad.out" 2>&1 ) || rc=$?
[ "$rc" = 2 ] || fail "an unknown log name exited $rc, expected 2"
rc=0
( trap - EXIT
	NP_HERE=$LOGHOME NP_LOCAL=$LOGHOME np_logs slurm >"$SCRATCH/logs-missing.out" 2>&1 ) || rc=$?
[ "$rc" = 1 ] || fail "a missing log exited $rc, expected 1"
grep -q 'No log at' "$SCRATCH/logs-missing.out" || fail "a missing log was not named"
grep -q 'last 200 lines' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not describe nextpyp logs"

echo "135. install stages every file named in SHA256SUMS"
REST=$SCRATCH/manifest-rest
mkdir -p "$REST/stage" "$REST/dist/workflows" "$REST/live/.staging/1" "$REST/exec"
printf 'staged\n' > "$REST/stage/nextPYP.sif"
printf 'from-dist\n' > "$REST/dist/nextPYP.sif"
printf 'extra workflow\n' > "$REST/dist/workflows/extra.toml"
printf 'container\n' > "$REST/dist/pyp.sif"
cat > "$REST/stage/SHA256SUMS" << 'EOF'
deadbeef  nextPYP.sif
deadbeef  workflows/extra.toml
deadbeef  pyp.sif
deadbeef  workflows/missing.toml
EOF
PYP_DIST=$REST/dist np_install_manifest_rest "$REST/stage" "https://nextpyp.app/files/pyp/1" >"$SCRATCH/manifest-rest.out"
cmp -s "$REST/stage/nextPYP.sif" <(printf 'staged\n') || fail "an already staged file was copied again"
cmp -s "$REST/stage/workflows/extra.toml" <(printf 'extra workflow\n') || fail "the extra workflow was not staged"
[ ! -e "$REST/stage/pyp.sif" ] || fail "pyp.sif was staged in the install directory"
[ ! -e "$REST/stage/workflows/missing.toml" ] || fail "a missing manifest file was created"
grep -q 'workflows/missing.toml is listed in SHA256SUMS but was not installed.' "$SCRATCH/manifest-rest.out" || fail "a missing manifest file was not named"
cp -a "$REST/stage/workflows" "$REST/live/.staging/1/workflows"
np_install_publish_tree "$REST/live" 1 "$REST/exec"
cmp -s "$REST/live/workflows/extra.toml" <(printf 'extra workflow\n') || fail "publishing left the extra workflow in staging"
grep -q 'np_install_manifest_rest' "$ROOT/install" || fail "the installer does not read the manifest"
grep -q 'not in the built-in list' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install-offline.rst" || fail "the offline page does not name extra manifest files"

echo "136. a verified interrupted swap is finished, and an unverified one is undone"
REC=$SCRATCH/recover
mkdir -p "$REC/previous/0.9.0" "$REC/containers" "$REC/.staging/1.2.0"
printf 'old-web\n' > "$REC/nextPYP.sif"
NP_JOURNAL=$REC/.swap-in-progress
: > "$NP_JOURNAL"
printf 'new=1.2.0\nold=0.9.0\n' >> "$NP_JOURNAL"
NP_HERE=$REC np_mv "$REC/nextPYP.sif" "$REC/previous/0.9.0/nextPYP.sif"
[ ! -f "$REC/nextPYP.sif" ]
undone=$(NP_HERE=$REC NP_CONTAINERS=$REC/containers np_recover_journal)
printf '%s\n' "$undone" | grep -q 'The staged release is not verified. The previous version was restored.' || fail "an unverified swap was not restored"
cmp -s "$REC/nextPYP.sif" <(printf 'old-web\n') || fail "the previous file was not restored"
[ ! -f "$REC/.swap-in-progress" ] || fail "the unverified journal was left in place"
printf 'new-web\n' > "$REC/.staging/1.2.0/nextPYP.sif"
sum=$(sha256sum "$REC/.staging/1.2.0/nextPYP.sif" | awk '{ print $1 }')
printf '%s  nextPYP.sif\n' "$sum" > "$REC/.staging/1.2.0/SHA256SUMS"
printf 'old-web\n' > "$REC/nextPYP.sif"
: > "$REC/.swap-in-progress"
printf 'new=1.2.0\nold=0.9.0\n' >> "$REC/.swap-in-progress"
NP_HERE=$REC np_mv "$REC/nextPYP.sif" "$REC/previous/0.9.0/nextPYP.sif"
done_swap=$(NP_HERE=$REC NP_CONTAINERS=$REC/containers np_recover_journal)
printf '%s\n' "$done_swap" | grep -q 'The staged release 1.2.0 is verified. The interrupted swap was completed.' || fail "a verified swap was not completed"
cmp -s "$REC/nextPYP.sif" <(printf 'new-web\n') || fail "the verified swap did not install the new file"
assert_eq "$(NP_HERE=$REC np_installed_get version)" "1.2.0"
[ ! -f "$REC/.swap-in-progress" ] || fail "the completed journal was left in place"
grep -q 'The interrupted swap was completed.' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name a completed swap"

echo "137. a container that does not start names the likely cause"
HINT=$SCRATCH/smoke-hint
mkdir -p "$HINT/containers"
printf 'web\n' > "$HINT/nextPYP.sif"
printf 'pyp\n' > "$HINT/containers/pyp.sif"
cat > "$SCRATCH/smoke-fail" << 'EOF'
#!/bin/sh
exit 1
EOF
chmod 0755 "$SCRATCH/smoke-fail"
printf 'Enforcing\n' > "$SCRATCH/not-used"
cat > "$SCRATCH/say-enforcing" << 'EOF'
#!/bin/sh
printf '%s\n' Enforcing
EOF
cat > "$SCRATCH/say-disabled" << 'EOF'
#!/bin/sh
printf '%s\n' Disabled
EOF
chmod 0755 "$SCRATCH/say-enforcing" "$SCRATCH/say-disabled"
: > "$SCRATCH/starter-present"
out=$(NP_HERE=$HINT NP_CONTAINERS=$HINT/containers NP_APPTAINER=$SCRATCH/smoke-fail \
	NP_APPARMOR_RESTRICT=1 NP_APPARMOR_PROFILE=$SCRATCH/no-such-profile \
	NP_GETENFORCE=$SCRATCH/say-disabled NP_APPTAINER_STARTER=$SCRATCH/starter-present \
	np_smoke || true)
printf '%s\n' "$out" | grep -q 'AppArmor restricts unprivileged user namespaces' || fail "a missing AppArmor profile was not named"
out=$(NP_HERE=$HINT NP_CONTAINERS=$HINT/containers NP_APPTAINER=$SCRATCH/smoke-fail \
	NP_APPARMOR_RESTRICT=0 NP_GETENFORCE=$SCRATCH/say-enforcing \
	NP_APPTAINER_STARTER=$SCRATCH/starter-present \
	np_smoke || true)
printf '%s\n' "$out" | grep -q 'SELinux is Enforcing' || fail "SELinux was not named"
out=$(NP_HERE=$HINT NP_CONTAINERS=$HINT/containers NP_APPTAINER=$SCRATCH/smoke-fail \
	NP_APPARMOR_RESTRICT=0 NP_GETENFORCE=$SCRATCH/say-disabled \
	NP_APPTAINER_STARTER=$SCRATCH/no-such-starter \
	np_smoke || true)
printf '%s\n' "$out" | grep -q "Apptainer's setuid starter is not installed." || fail "a missing setuid starter was not named"
cat > "$SCRATCH/smoke-gpu" << 'EOF'
#!/bin/sh
case "$*" in
	*nvidia-smi*) exit 1 ;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/smoke-gpu"
out=$(NP_HERE=$HINT NP_CONTAINERS=$HINT/containers NP_APPTAINER=$SCRATCH/smoke-gpu \
	NP_SMOKE_GPU=1 NP_APPARMOR_RESTRICT=1 NP_APPARMOR_PROFILE=$SCRATCH/no-such-profile \
	np_smoke || true)
printf '%s\n' "$out" | grep -q 'The compute container did not see the GPU.' || fail "the GPU failure was not named"
if printf '%s\n' "$out" | grep -q 'AppArmor restricts'; then
	fail "a GPU failure was blamed on AppArmor"
fi
grep -q 'missing setuid starter' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name the smoke causes"

echo "138. the GPU smoke test reports the driver and CUDA versions"
GPUH=$SCRATCH/gpu-hint
mkdir -p "$GPUH/containers"
printf 'web\n' > "$GPUH/nextPYP.sif"
printf 'pyp\n' > "$GPUH/containers/pyp.sif"
cat > "$SCRATCH/smi-ok" << 'EOF'
#!/bin/sh
case "$*" in
	*nvidia-smi*)
		printf '%s\n' 'NVIDIA-SMI 550.54.14    Driver Version: 550.54.14    CUDA Version: 12.4'
		;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/smi-ok"
out=$(NP_HERE=$GPUH NP_CONTAINERS=$GPUH/containers NP_APPTAINER=$SCRATCH/smi-ok NP_SMOKE_GPU=1 np_smoke)
printf '%s\n' "$out" | grep -q 'GPU driver: 550.54.14. CUDA: 12.4.' || fail "the driver and CUDA versions were not reported"
cat > "$SCRATCH/smi-bad" << 'EOF'
#!/bin/sh
case "$*" in
	*nvidia-smi*) exit 1 ;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/smi-bad"
out=$(NP_HERE=$GPUH NP_CONTAINERS=$GPUH/containers NP_APPTAINER=$SCRATCH/smi-bad NP_SMOKE_GPU=1 np_smoke || true)
printf '%s\n' "$out" | grep -q 'The driver inside the container must match the host driver.' || fail "a GPU failure did not name the driver"
grep -q 'GPU driver:' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name the GPU driver line"

echo "138b. the AMD smoke test checks /dev/kfd"
cat > "$SCRATCH/rocm-ok" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_APPTAINER_LOG"
exit 0
EOF
chmod 0755 "$SCRATCH/rocm-ok"
: > "$SCRATCH/rocm-smoke.log"
out=$(NP_HERE=$GPUH NP_CONTAINERS=$GPUH/containers NP_APPTAINER=$SCRATCH/rocm-ok \
	NP_APPTAINER_LOG=$SCRATCH/rocm-smoke.log NP_SMOKE_ROCM=1 \
	NP_NVIDIA_SMI=no-such-nvidia-smi NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE \
	NP_ROCM_SMI=no-such-rocm-smi NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri \
	np_smoke)
printf '%s\n' "$out" | grep -q 'AMD GPU: /dev/kfd is visible.' || fail "a visible AMD device was not reported: $out"
grep -q -- '--rocm' "$SCRATCH/rocm-smoke.log" || fail "the AMD smoke did not pass --rocm"
grep -q 'test -e /dev/kfd' "$SCRATCH/rocm-smoke.log" || fail "the AMD smoke did not check /dev/kfd"
cat > "$SCRATCH/rocm-bad" << 'EOF'
#!/bin/sh
case "$*" in
	*--rocm*) exit 1 ;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/rocm-bad"
out=$(NP_HERE=$GPUH NP_CONTAINERS=$GPUH/containers NP_APPTAINER=$SCRATCH/rocm-bad NP_SMOKE_ROCM=1 \
	NP_NVIDIA_SMI=no-such-nvidia-smi NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$NONE \
	NP_ROCM_SMI=no-such-rocm-smi NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri \
	np_smoke || true)
printf '%s\n' "$out" | grep -q 'The compute container did not see the AMD GPU.' || fail "a missing AMD device was not named: $out"
printf '%s\n' "$out" | grep -q 'Expected /dev/kfd inside the container.' || fail "the AMD smoke did not name /dev/kfd: $out"
grep -q 'did not see the AMD GPU' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name the AMD GPU smoke warning"

echo "139. activation refuses a live socket, a user service, or an Apptainer instance"
LIVE=$SCRATCH/live-svc
mkdir -p "$LIVE/local/sock"
SOCK="$LIVE/local/sock/host-processor-$$" python3 -c 'import os,socket; s=socket.socket(socket.AF_UNIX); s.bind(os.environ["SOCK"])'
rc=0
( trap - EXIT
	NP_HERE=$LIVE NP_LOCAL=$LIVE/local NP_MANAGE_SERVICE=1 np_refuse_live_service >"$SCRATCH/live-manage.out" 2>&1 ) || rc=$?
[ "$rc" = 0 ] || fail "upgrade was refused while it is allowed to stop the website, exit $rc"
rc=0
( trap - EXIT
	NP_HERE=$LIVE NP_LOCAL=$LIVE/local np_refuse_live_service >"$SCRATCH/live-sock.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "a live socket exited $rc, expected 8"
grep -q "A live socket is still open: $LIVE/local/sock/host-processor-$$" "$SCRATCH/live-sock.out" || fail "the live socket was not named"
rm -f "$LIVE/local/sock/host-processor-$$"
printf '#!/bin/sh\nprintf "nextPYP\\n"\n' > "$SCRATCH/instances"
chmod 0755 "$SCRATCH/instances"
rc=0
( trap - EXIT
	NP_HERE=$LIVE NP_LOCAL=$LIVE/local NP_INSTANCE_LIST=$SCRATCH/instances np_refuse_live_service >"$SCRATCH/live-inst.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "an Apptainer instance exited $rc, expected 8"
grep -q 'An Apptainer instance named nextPYP is running.' "$SCRATCH/live-inst.out" || fail "the instance was not named"
printf '#!/bin/sh\ncase "$*" in *"--user is-active --quiet nextpyp"*) exit 0 ;; *) exit 1 ;; esac\n' > "$SCRATCH/user-unit"
chmod 0755 "$SCRATCH/user-unit"
rc=0
( trap - EXIT
	NP_HERE=$LIVE NP_LOCAL=$LIVE/local NP_SYSTEMCTL=$SCRATCH/user-unit np_refuse_live_service >"$SCRATCH/live-user.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "a user service exited $rc, expected 8"
grep -q 'The user service nextpyp is running.' "$SCRATCH/live-user.out" || fail "the user service was not named"
grep -q 'Apptainer instance named' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name a live instance"

echo "140. version-info.js is only a list of versions and is never executed"
INFO=$SCRATCH/version-info.js
MARK=$SCRATCH/version-info-ran
cat > "$INFO" << 'EOF'
var versions = [
  "0.7.6",
  "latest"
];
EOF
got=$(np_parse_version_info "$INFO") || fail "parser rejected a version list, exit $?"
printf '%s\n' "$got" | grep -qx '0.7.6' || fail "the version list omitted 0.7.6"
printf '%s\n' "$got" | grep -qx 'latest' || fail "the version list omitted latest"
cat > "$INFO" << EOF
var versions = ["0.7.0"];
require("child_process").execSync("touch $MARK")
EOF
rc=0
np_parse_version_info "$INFO" >/dev/null || rc=$?
[ "$rc" = 1 ] || fail "a version list with code exited $rc, expected 1"
[ ! -e "$MARK" ] || fail "version-info.js was executed"
VHOME=$SCRATCH/version-home
mkdir -p "$VHOME"
printf 'version = "1.2.0"\n' > "$VHOME/installed.toml"
cp "$INFO" "$VHOME/version-info.js"
rc=0
bad=$(NP_HERE=$VHOME NP_LOCAL=$VHOME NP_SHARED=$VHOME NP_SHARED_EXEC=$VHOME NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= NP_DOCTOR_VERBOSE=1 np_doctor) || rc=$?
[ "$rc" = 1 ] || fail "doctor accepted a version list with code, exit $rc"
printf '%s\n' "$bad" | grep -q 'version-info.js was not used' || fail "doctor did not reject the version list"
printf 'var versions = ["1.2.0"];\n' > "$VHOME/version-info.js"
ok=$(NP_HERE=$VHOME NP_LOCAL=$VHOME NP_SHARED=$VHOME NP_SHARED_EXEC=$VHOME NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= NP_DOCTOR_VERBOSE=1 np_doctor || true)
printf '%s\n' "$ok" | grep -q 'version-info.js: 1.2.0' || fail "doctor did not report the version list"

echo "140b. nextpyp latest prints the last published version number"
printf 'var versions = ["0.7.0", "0.8.1", "latest"];\n' > "$INFO"
assert_eq "$(NP_VERSION_INFO=$INFO np_print_latest)" "0.8.1"
printf 'var versions = ["latest"];\n' > "$INFO"
rc=0
( trap - EXIT
	NP_VERSION_INFO=$INFO np_print_latest >"$SCRATCH/latest-empty.out" 2>&1 ) || rc=$?
[ "$rc" = 5 ] || fail "a list with no version number exited $rc, expected 5"
grep -q 'no version number' "$SCRATCH/latest-empty.out" || fail "a list with no version number was not named"
printf 'var versions = ["0.9.0"]; require("child_process")\n' > "$INFO"
rc=0
( trap - EXIT
	NP_VERSION_INFO=$INFO np_print_latest >"$SCRATCH/latest-bad.out" 2>&1 ) || rc=$?
[ "$rc" = 5 ] || fail "a version list with code exited $rc, expected 5"
grep -q 'never executed' "$SCRATCH/latest-bad.out" || fail "a version list with code was accepted"
cat > "$SCRATCH/wget-latest" << EOF
#!/bin/sh
out=""
url=""
while [ "\$#" -gt 0 ]; do
	if [ "\$1" = "-O" ]; then
		out=\$2
		shift 2
		continue
	fi
	url=\$1
	shift
done
printf '%s\n' "\$url" > "$SCRATCH/wget-latest.url"
printf 'var versions = ["0.7.6", "0.9.2", "latest"];\n' > "\$out"
EOF
chmod 0755 "$SCRATCH/wget-latest"
unset NP_VERSION_INFO PYP_DIST
assert_eq "$(NP_HERE=$VHOME NP_WGET=$SCRATCH/wget-latest np_print_latest)" "0.9.2"
grep -q 'https://nextpyp.app/files/pyp/version-info.js' "$SCRATCH/wget-latest.url" || fail "the version list was not fetched from the release server: $(cat "$SCRATCH/wget-latest.url")"
[ ! -e "$VHOME"/.version-info.* ] || fail "the downloaded version list was left in the install directory"
grep -q 'nextpyp latest' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name nextpyp latest"
grep -q 'nextpyp latest' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/upgrade.rst" || fail "the upgrade page does not name nextpyp latest"
grep -q 'never executed' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not say version-info.js is never executed"

echo "141. the service account cannot set maintenance or the download status"
SVC=$SCRATCH/svc-writer
mkdir -p "$SVC/containers"
printf 'version = "1.2.0"\nowner = "alice"\n' > "$SVC/installed.toml"
printf 'PYP_USER=nextpyp\n' > "$SVC/install.env"
rc=0
( trap - EXIT
	NP_HERE=$SVC NP_LOCAL=$SVC NP_SHARED_EXEC=$SVC NP_CONTAINERS=$SVC/containers \
	NP_USER_NAME=nextpyp np_maintenance_on "from the website" >"$SCRATCH/svc-maint.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "maintenance by the service account exited $rc, expected 8"
[ ! -e "$SVC/maintenance" ] || fail "the service account created the maintenance flag"
grep -q 'The service account nextpyp cannot change this.' "$SCRATCH/svc-maint.out" || fail "the refusal did not name the service account"
rc=0
( trap - EXIT
	NP_HERE=$SVC NP_LOCAL=$SVC NP_SHARED_EXEC=$SVC NP_CONTAINERS=$SVC/containers \
	NP_USER_NAME=nextpyp np_write_fetch_status downloading 1 2 >"$SCRATCH/svc-fetch.out" 2>&1 ) || rc=$?
[ "$rc" = 8 ] || fail "download status by the service account exited $rc, expected 8"
[ ! -e "$SVC/containers/fetch-status.json" ] || fail "the service account wrote the download status"
NP_HERE=$SVC NP_LOCAL=$SVC NP_SHARED_EXEC=$SVC NP_CONTAINERS=$SVC/containers \
	NP_USER_NAME=alice np_maintenance_on "planned"
[ -f "$SVC/maintenance" ] || fail "the administrator could not turn maintenance on"
printf 'version = "1.2.0"\nowner = "nextpyp"\n' > "$SVC/installed.toml"
rm -f "$SVC/maintenance"
NP_HERE=$SVC NP_LOCAL=$SVC NP_SHARED_EXEC=$SVC NP_CONTAINERS=$SVC/containers \
	NP_USER_NAME=nextpyp np_maintenance_on "user mode"
[ -f "$SVC/maintenance" ] || fail "a user-mode owner could not turn maintenance on"
grep -q 'cannot turn maintenance on' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not name the service-account refusal"

echo "141b. the service account may prune --when-idle when the containers folder is writable"
PRUNE=$SCRATCH/svc-prune
mkdir -p "$PRUNE/containers"
printf 'version = "1.2.0"\npreviousVersion = "1.0.0"\nowner = "alice"\n' > "$PRUNE/installed.toml"
printf 'PYP_USER=nextpyp\n' > "$PRUNE/install.env"
printf 'old\n' > "$PRUNE/containers/pyp-1.0.0.sif"
printf 'new\n' > "$PRUNE/containers/pyp-1.2.0.sif"
ln -sfn pyp-1.2.0.sif "$PRUNE/containers/pyp.sif"
IDLE=$SCRATCH/idle-jobs.sh
cat > "$IDLE" << 'EOF'
#!/bin/sh
printf '%s\n' 'No nextPYP jobs are running.'
EOF
chmod +x "$IDLE"
NP_HERE=$PRUNE NP_LOCAL=$PRUNE NP_SHARED_EXEC=$PRUNE NP_CONTAINERS=$PRUNE/containers \
	NP_SCRIPT=$IDLE NP_USER_NAME=nextpyp \
	np_prune --when-idle >"$SCRATCH/svc-prune.out" 2>&1
[ ! -f "$PRUNE/containers/pyp-1.0.0.sif" ] || fail "the service account could not prune when idle: $(cat "$SCRATCH/svc-prune.out")"
[ -f "$PRUNE/containers/pyp-1.2.0.sif" ] || fail "prune removed the live container"
printf 'old\n' > "$PRUNE/containers/pyp-1.0.0.sif"
chmod a-w "$PRUNE/containers"
rc=0
NP_HERE=$PRUNE NP_LOCAL=$PRUNE NP_SHARED_EXEC=$PRUNE NP_CONTAINERS=$PRUNE/containers \
	NP_SCRIPT=$IDLE NP_USER_NAME=nextpyp \
	np_prune --when-idle >"$SCRATCH/svc-prune-ro.out" 2>&1 || rc=$?
chmod u+w "$PRUNE/containers"
[ "$rc" = 0 ] || fail "an unwritable prune exited $rc"
[ -f "$PRUNE/containers/pyp-1.0.0.sif" ] || fail "an unwritable prune deleted the previous container"
grep -q 'not writable' "$SCRATCH/svc-prune-ro.out" || fail "an unwritable prune did not say so: $(cat "$SCRATCH/svc-prune-ro.out")"
grep -q 'NEXTPYP_BIN=' "$ROOT/nextpyp" || fail "start does not export NEXTPYP_BIN for website prune"
grep -q 'host-processor' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/cluster/PreviousContainerPrune.kt" \
	|| fail "website prune does not use the host-processor"

echo "142. a support bundle keeps the three newest install transcripts"
BUN=$SCRATCH/bundle-three
mkdir -p "$BUN/logs" "$BUN/local/logs"
printf 'version = "1.0.0"\nowner = "%s"\n' "$(id -un)" > "$BUN/installed.toml"
base=$(date +%s)
i=1
while [ "$i" -le 5 ]; do
	printf 'transcript %s\n' "$i" > "$BUN/logs/upgrade-2020010${i}T000000Z.log"
	touch -d "@$((base + i))" "$BUN/logs/upgrade-2020010${i}T000000Z.log"
	i=$((i + 1))
done
printf 'web log\n' > "$BUN/local/logs/micromon"
NP_HERE=$BUN NP_LOCAL=$BUN/local NP_SHARED=$BUN NP_SHARED_EXEC=$BUN NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= \
	np_support_bundle >"$SCRATCH/bundle-three.out"
archive=$(echo "$BUN"/support-*.tar.gz)
[ -f "$archive" ] || fail "no support archive was written"
tar -tzf "$archive" > "$SCRATCH/bundle-three-list"
grep -q 'bundle/logs/logs-upgrade-20200105T000000Z.log' "$SCRATCH/bundle-three-list" || fail "the newest transcript was omitted"
grep -q 'bundle/logs/logs-upgrade-20200104T000000Z.log' "$SCRATCH/bundle-three-list" || fail "the second newest transcript was omitted"
grep -q 'bundle/logs/logs-upgrade-20200103T000000Z.log' "$SCRATCH/bundle-three-list" || fail "the third newest transcript was omitted"
if grep -q 'upgrade-20200101T000000Z.log' "$SCRATCH/bundle-three-list"; then
	fail "an older transcript was packed"
fi
if grep -q 'upgrade-20200102T000000Z.log' "$SCRATCH/bundle-three-list"; then
	fail "the fourth transcript was packed"
fi
grep -q 'bundle/logs/logs-micromon' "$SCRATCH/bundle-three-list" || fail "the website log was omitted"
grep -q 'Up to three of the newest install transcripts are included.' "$SCRATCH/bundle-three.out" || fail "the transcript limit was not announced"
grep -q 'three newest install transcripts' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name the transcript limit"

echo "143. reverse-proxy docs say how to forward /pyp and drop the user header"
AUTH=$SCRATCH/rpc-auth
mkdir -p "$AUTH"
printf 'auth = "reverse-proxy"\n' > "$AUTH/config.toml"
out=$(NP_HERE=$AUTH np_doctor_auth)
printf '%s\n' "$out" | grep -q 'The /pyp path uses a token.' || fail "doctor did not name the /pyp token"
printf '%s\n' "$out" | grep -q 'Drop a client-supplied X-userid' || fail "doctor did not say to drop the client header"
page=$(cd "$ROOT/../.." && pwd)/pyp/docs/start/enable-remote-access.rst
grep -q 'proxy_set_header X-userid ""' "$page" || fail "the login page has no nginx snippet"
grep -q 'RequestHeader unset X-userid' "$page" || fail "the login page has no Apache snippet"
grep -q 'without an interactive login page' "$page" || fail "the login page does not say to forward /pyp"

echo "144. the signature check keeps its gpg home in the install directory"
GPGH=$SCRATCH/gpg-home
mkdir -p "$GPGH"
printf 'abc  nextPYP.sif\n' > "$GPGH/SHA256SUMS"
printf 'sig\n' > "$GPGH/SHA256SUMS.asc"
cat > "$SCRATCH/gpg-home-bin" << 'EOF'
#!/bin/sh
prev=
for a in "$@"; do
	if [ "$prev" = "--homedir" ]; then
		printf '%s\n' "$a" > "$NP_GPG_HOME_OUT"
		stat -c '%a' "$a" > "$NP_GPG_MODE_OUT"
	fi
	prev=$a
done
printf '%s\n' "[GNUPG:] VALIDSIG B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32 2026-11-05 1793845069 0 4 0 1 8 00 B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32"
exit 0
EOF
chmod 0755 "$SCRATCH/gpg-home-bin"
NP_HERE=$GPGH NP_GPG=$SCRATCH/gpg-home-bin NP_GPG_HOME_OUT=$SCRATCH/gpg-home-path \
	NP_GPG_MODE_OUT=$SCRATCH/gpg-home-mode np_verify_signature "$GPGH/SHA256SUMS" >/dev/null
home=$(cat "$SCRATCH/gpg-home-path")
case "$home" in
	"$GPGH"/.gpg.*) ;;
	*) fail "the gpg home was not in the install directory: $home" ;;
esac
[ "$(cat "$SCRATCH/gpg-home-mode")" = "700" ] || fail "the gpg home was not mode 700"
[ ! -d "$home" ] || fail "the gpg home was left behind"
find "$GPGH" -name '.gpg-status.*' | grep -q . && fail "the gpg status file was left behind"
grep -q 'mode ``0700``' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not name the private gpg home"

echo "145. a support bundle is assembled in a private install directory"
PRIV=$SCRATCH/support-private
mkdir -p "$PRIV"
printf 'version = "1.0.0"\nowner = "%s"\n' "$(id -un)" > "$PRIV/installed.toml"
work=$(NP_HERE=$PRIV np_support_work)
case "$work" in
	"$PRIV"/.support.*) ;;
	*) fail "the bundle directory was not in the install folder: $work" ;;
esac
[ "$(stat -c '%a' "$work")" = "700" ] || fail "the bundle directory was not mode 700"
rm -rf "$work"
NP_HERE=$PRIV NP_LOCAL=$PRIV NP_SHARED=$PRIV NP_SHARED_EXEC=$PRIV NP_CLI= NP_SUMMARY= PYP_DOMAIN= PYP_USER= \
	np_support_bundle >/dev/null
if find "$PRIV" -name '.support.*' | grep -q .; then
	fail "the bundle directory was left behind"
fi
grep -q 'private directory in that same folder' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not name the private bundle directory"

echo "146. a root file write is staged beside the step, not in /tmp"
APPLY=$SCRATCH/root-apply
mkdir -p "$APPLY/step" "$APPLY/bin" "$APPLY/dest"
printf 'unit-body\n' > "$APPLY/step/body"
printf '%s\n' "$APPLY/dest/nextPYP.service" > "$APPLY/step/dest"
printf '644\n' > "$APPLY/step/mode"
cat > "$APPLY/bin/mktemp" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" > "$NP_MKTEMP_LOG"
exec /usr/bin/mktemp "$@"
EOF
chmod 0755 "$APPLY/bin/mktemp"
PATH="$APPLY/bin:/usr/bin:/bin" NP_EUID=0 NP_MKTEMP_LOG=$SCRATCH/mktemp-apply.log \
	np_root_apply_file "$APPLY/step"
case "$(cat "$SCRATCH/mktemp-apply.log")" in
	"$APPLY/step/.apply."*) ;;
	*) fail "the staged copy was not beside the step: $(cat "$SCRATCH/mktemp-apply.log")" ;;
esac
cmp -s "$APPLY/dest/nextPYP.service" "$APPLY/step/body" || fail "the installed file does not match the step"
if find "$APPLY/step" -name '.apply.*' | grep -q .; then
	fail "the staged copy was left behind"
fi
grep -q 'not placed in' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not say the staged copy stays out of /tmp"

echo "147. a user-processor is refused unless it runs as the expected uid"
EXPECT=$SCRATCH/expect-uid
mkdir -p "$EXPECT/shared/user-processors" "$EXPECT/bin" "$EXPECT/local"
printf 'helper\n' > "$EXPECT/shared/user-processors/user-processor-alice"
chmod 0755 "$EXPECT/shared/user-processors/user-processor-alice"
uid=$(stat -c %u "$EXPECT/shared/user-processors/user-processor-alice")
cat > "$EXPECT/bin/prove-fail" << 'EOF'
#!/bin/sh
printf '%s %s %s\n' "$1" "$2" "$3" > "$NP_PROVE_LOG"
echo "expected uid $2, but the effective uid is 9. The setuid bit did not change the user, so this command was not run." >&2
exit 1
EOF
chmod 0755 "$EXPECT/bin/prove-fail"
out=$(NP_HERE=$EXPECT NP_SHARED=$EXPECT/shared NP_LOCAL=$EXPECT/local NP_DOCTOR_VERBOSE=1 \
	NP_PROVE_USER=$EXPECT/bin/prove-fail NP_PROVE_LOG=$SCRATCH/prove.log \
	np_doctor || true)
printf '%s\n' "$out" | grep -q "did not run as uid $uid" || fail "doctor did not refuse the helper: $out"
printf '%s\n' "$out" | grep -q 'setuid bit did not change the user' || fail "doctor did not quote the uid mismatch"
grep -q "$EXPECT/shared/user-processors/user-processor-alice $uid" "$SCRATCH/prove.log" || fail "the probe was not given the helper and the expected uid"
cat > "$EXPECT/bin/prove-ok" << 'EOF'
#!/bin/sh
exit 0
EOF
chmod 0755 "$EXPECT/bin/prove-ok"
ok=$(NP_HERE=$EXPECT NP_SHARED=$EXPECT/shared NP_LOCAL=$EXPECT/local NP_DOCTOR_VERBOSE=1 \
	NP_PROVE_USER=$EXPECT/bin/prove-ok \
	np_doctor || true)
printf '%s\n' "$ok" | grep -q "runs as uid $uid" || fail "doctor did not accept a helper that runs as its owner"
grep -q 'np_prove_user_processor' "$ROOT/nextpyp" || fail "user-add does not prove the new helper"
grep -q -- '--expect-uid' "$ROOT/../src/backendMain/kotlin/edu/duke/bartesaghi/micromon/linux/userprocessor/UserSwitchCommands.kt" || fail "the website does not pass --expect-uid"
grep -q 'setuid bit did not change the user' "$ROOT/../src/userProcessor/src/identity.rs" || fail "user-processor does not refuse a uid mismatch"
grep -q -- '--expect-uid' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/linked-users.rst" || fail "the linked-users page does not name --expect-uid"

echo "148. a release check keeps its error text in the install directory"
PRE=$SCRATCH/preflight-home
mkdir -p "$PRE/bin"
cat > "$PRE/bin/mktemp" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_MKTEMP_LOG"
exec /usr/bin/mktemp "$@"
EOF
chmod 0755 "$PRE/bin/mktemp"
cat > "$PRE/bin/fetch" << 'EOF'
#!/bin/sh
err=$(ls "$NP_HERE"/.fetch-err.* 2>/dev/null | head -n 1)
hdr=$(ls "$NP_HERE"/.fetch-hdr.* 2>/dev/null | head -n 1)
stat -c %a "$err" > "$NP_MODE_LOG"
stat -c %a "$hdr" > "$NP_HDR_MODE"
echo "certificate problem" >&2
exit 1
EOF
chmod 0755 "$PRE/bin/fetch"
rc=0
(
	trap - EXIT
	unset PYP_DIST
	PATH="$PRE/bin:/usr/bin:/bin" NP_HERE=$PRE NP_FETCH=$PRE/bin/fetch \
		NP_MKTEMP_LOG=$SCRATCH/fetch-mktemp.log NP_MODE_LOG=$SCRATCH/fetch-mode.log \
		NP_HDR_MODE=$SCRATCH/fetch-hdr-mode.log \
		np_network_preflight "https://example.invalid/SHA256SUMS" >"$SCRATCH/fetch-preflight.out" 2>&1
) || rc=$?
[ "$rc" != 0 ] || fail "a failed release check succeeded"
grep -q "$PRE/.fetch-err." "$SCRATCH/fetch-mktemp.log" || fail "the error file was not in the install directory"
grep -q "$PRE/.fetch-hdr." "$SCRATCH/fetch-mktemp.log" || fail "the header file was not in the install directory"
assert_eq "$(cat "$SCRATCH/fetch-mode.log")" "600"
assert_eq "$(cat "$SCRATCH/fetch-hdr-mode.log")" "600"
if find "$PRE" -name '.fetch-*' | grep -q .; then
	fail "the release-check files were left behind"
fi
grep -q 'mode ``0600``' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/security.rst" || fail "the security page does not say the release check files are mode 0600"

echo "149. doctor warns when a standalone website counted no GPUs on a GPU machine"
GD=$SCRATCH/gpu-doctor
mkdir -p "$GD/local/logs" "$GD/containers"
printf "[web]\nlocalDir = '%s/local'\n" "$GD" > "$GD/config.toml"
printf 'Configuration:\n[standalone]\n     available cpus:  7\n     available gpus:  0\n' > "$GD/local/logs/micromon"
gpu_doctor() { # extra env
	( export NP_HERE=$GD NP_LOCAL=$GD/local NP_SHARED=$GD/shared NP_SHARED_EXEC=$GD NP_NVIDIA_SMI=no-such-nvidia-smi NP_NVIDIA_DEV=$NONE NP_NVIDIA_PROC=$PROC NP_ROCM_SMI=no-such-rocm-smi NP_ROCM_KFD=$NONE NP_ROCM_DRI=$SCRATCH/no-such-dri "$@"; np_doctor_gpu )
}
out=$(gpu_doctor PYP_NV= 2>&1) && fail "a GPU machine with 0 counted GPUs passed"
printf '%s\n' "$out" | grep -q 'This machine has a GPU, but the website counted 0 GPUs.' || fail "the zero count was not named: $out"
printf '%s\n' "$out" | grep -q "Add PYP_NV=true to $GD/install.env and run: nextpyp restart" || fail "the fix was not named: $out"
out=$(gpu_doctor PYP_NV= NP_NVIDIA_PROC=$NONE 2>&1) || fail "a machine without a GPU was warned: $out"
[ -z "$out" ] || fail "a machine without a GPU printed: $out"
out=$(gpu_doctor PYP_NV=false 2>&1) || fail "PYP_NV=false was warned: $out"
out=$(gpu_doctor PYP_NV=false PYP_ROCM= NP_NVIDIA_PROC=$NONE NP_ROCM_KFD=$GPU 2>&1) && fail "an AMD machine with 0 counted GPUs passed"
printf '%s\n' "$out" | grep -q "Add PYP_ROCM=true to $GD/install.env and run: nextpyp restart" || fail "the AMD fix was not named: $out"
printf 'Configuration:\n     available gpus:  0\nlater\n     available gpus:  2\n' > "$GD/local/logs/micromon"
out=$(gpu_doctor PYP_NV= 2>&1) || fail "a counted GPU was warned: $out"
printf '%s\n' "$out" | grep -q 'standalone GPUs: 2' || fail "the last count was not read: $out"
printf '     available gpus:  0\n' > "$GD/local/logs/micromon"
printf "[web]\nlocalDir = '%s/local'\n[standalone]\navailableGpus = 0\n" "$GD" > "$GD/config.toml"
out=$(gpu_doctor PYP_NV= 2>&1) || fail "an explicit availableGpus = 0 was warned: $out"
printf '%s\n' "$out" | grep -q 'set by \[standalone\] availableGpus' || fail "the explicit setting was not named: $out"
printf "[web]\nlocalDir = '%s/local'\n[slurm]\nhost = 'login'\n" "$GD" > "$GD/config.toml"
out=$(gpu_doctor PYP_NV= 2>&1) || fail "a SLURM install was warned: $out"
[ -z "$out" ] || fail "a SLURM install printed: $out"
grep -q 'np_doctor_gpu' "$ROOT/lib/nextpyp-ops.sh" && grep -q 'np_doctor_gpu || problems=1' "$ROOT/lib/nextpyp-ops.sh" || fail "doctor does not run the GPU count check"
grep -q 'counted 0 GPUs' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not quote the GPU count warning"

echo "150. a small download names the file and does not print wget's connection report"
QUIETDL=$SCRATCH/quiet-dl
mkdir -p "$QUIETDL"
cat > "$SCRATCH/wget-record" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" > "$NP_WGET_LOG"
out=""
while [ "$#" -gt 0 ]; do
	if [ "$1" = "-O" ]; then
		out=$2
		break
	fi
	shift
done
printf 'body\n' > "$out"
EOF
chmod 0755 "$SCRATCH/wget-record"
unset PYP_DIST
NP_WGET=$SCRATCH/wget-record NP_WGET_LOG=$SCRATCH/wget-small.log \
	np_fetch_file "https://nextpyp.app/files/pyp/1/cli/pyp.sh" "$QUIETDL/pyp.sh" "cli/pyp.sh" 1 \
	>"$SCRATCH/quiet-small.out"
grep -q '^-q ' "$SCRATCH/wget-small.log" || fail "a small file was not fetched quietly: $(cat "$SCRATCH/wget-small.log")"
grep -q 'progress=bar' "$SCRATCH/wget-small.log" && fail "a small file printed a progress bar"
grep -q 'Downloading cli/pyp.sh' "$SCRATCH/quiet-small.out" || fail "a small file was not named"
[ "$(cat "$QUIETDL/pyp.sh")" = "body" ] || fail "the quiet download did not land"
NP_WGET=$SCRATCH/wget-record NP_WGET_LOG=$SCRATCH/wget-sif.log \
	np_fetch_file "https://nextpyp.app/files/pyp/1/pyp.sif" "$QUIETDL/pyp.sif" "pyp.sif" 1 \
	>"$SCRATCH/quiet-sif.out"
grep -q '^-q ' "$SCRATCH/wget-sif.log" || fail "a container download still uses wget's own progress: $(cat "$SCRATCH/wget-sif.log")"
grep -q 'progress=' "$SCRATCH/wget-sif.log" && fail "wget progress was left on for a container: $(cat "$SCRATCH/wget-sif.log")"
grep -q 'np_download_progress' "$ROOT/lib/nextpyp-ops.sh" || fail "a container download does not report its size"
NP_SHA256_CMD=1 np_download_progress "pyp.sif" 2684354560 46942507008 >"$SCRATCH/redraw.out" 2>"$SCRATCH/redraw.err"
NP_SHA256_CMD=1 np_download_progress "pyp.sif" 3221225472 46942507008 >>"$SCRATCH/redraw.out" 2>>"$SCRATCH/redraw.err"
grep -F -q 'pyp.sif  2.5/43.7 GiB' "$SCRATCH/redraw.err" || fail "a container update did not redraw: $(cat "$SCRATCH/redraw.err")"
grep -F -q $'\033[1A\rpyp.sif  3.0/43.7 GiB' "$SCRATCH/redraw.err" || fail "a later container update did not replace the line: $(cat "$SCRATCH/redraw.err")"
grep -q 'wgetquiet=' "$ROOT/install" || fail "the installer still uses the verbose wget options for every file"

echo "151. an Apptainer that cannot read its configuration stops the install"
cat > "$SCRATCH/apptainer-ok" << 'EOF'
#!/bin/sh
printf '%s\n' "apptainer version 1.3.4"
EOF
cat > "$SCRATCH/apptainer-bad" << 'EOF'
#!/bin/sh
printf '%s\n' "FATAL: couldn't parse configuration file /etc/apptainer/apptainer.conf: open /etc/apptainer/apptainer.conf: permission denied" >&2
exit 1
EOF
chmod 0755 "$SCRATCH/apptainer-ok" "$SCRATCH/apptainer-bad"
out=$(NP_APPTAINER=$SCRATCH/apptainer-ok np_require_apptainer)
printf '%s\n' "$out" | grep -q 'Apptainer: apptainer version 1.3.4' || fail "a working Apptainer was not accepted: $out"
set +e
( NP_APPTAINER=$SCRATCH/apptainer-bad np_require_apptainer >"$SCRATCH/apptainer-bad.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "a broken Apptainer exited $rc, expected 3"
grep -q 'Apptainer is installed, but it does not run.' "$SCRATCH/apptainer-bad.out" || fail "a broken Apptainer was not named"
grep -q 'permission denied' "$SCRATCH/apptainer-bad.out" || fail "the configuration error was not shown"
CONF=$SCRATCH/etc-apptainer
mkdir -p "$CONF"
printf 'allow setuid = no\n' > "$CONF/apptainer.conf"
chmod 700 "$CONF"
chmod 600 "$CONF/apptainer.conf"
set +e
( NP_EUID=0 NP_APPTAINER=$SCRATCH/apptainer-ok NP_APPTAINER_CONF=$CONF/apptainer.conf \
	np_require_apptainer >"$SCRATCH/apptainer-mode.out" 2>&1 )
rc=$?
set -e
[ "$rc" = 3 ] || fail "a root-only configuration exited $rc, expected 3"
grep -q 'not readable by other accounts' "$SCRATCH/apptainer-mode.out" || fail "a root-only configuration was accepted: $(cat "$SCRATCH/apptainer-mode.out")"
chmod 755 "$CONF"
chmod 644 "$CONF/apptainer.conf"
out=$(NP_EUID=0 NP_APPTAINER=$SCRATCH/apptainer-ok NP_APPTAINER_CONF=$CONF/apptainer.conf np_require_apptainer)
printf '%s\n' "$out" | grep -q 'Apptainer: apptainer version 1.3.4' || fail "a readable configuration was refused: $out"
grep -q 'np_require_apptainer' "$ROOT/install" || fail "install does not check that Apptainer runs"
grep -q 'for script in uninstall install-rprox' "$ROOT/install" || fail "install does not make uninstall executable"
grep -q 'apptainer --version' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install.rst" || fail "the install page does not say Apptainer is run"

echo "152. an administrator start runs as the service account"
SW=$SCRATCH/as-service
mkdir -p "$SW/local/sock"
printf 'owner = "alice"\n' > "$SW/installed.toml"
printf 'PYP_USER=nextpyp\n' > "$SW/install.env"
: > "$SCRATCH/reexec.log"
PYP_USER= NP_HERE=$SW NP_USER_NAME=alice NP_REEXEC_LOG=$SCRATCH/reexec.log np_reexec_as_service start
grep -qx 'nextpyp' "$SCRATCH/reexec.log" || fail "start did not switch to the service account: $(cat "$SCRATCH/reexec.log")"
: > "$SCRATCH/reexec.log"
PYP_USER= NP_HERE=$SW NP_USER_NAME=nextpyp NP_REEXEC_LOG=$SCRATCH/reexec.log np_reexec_as_service start
[ ! -s "$SCRATCH/reexec.log" ] || fail "the service account tried to switch again: $(cat "$SCRATCH/reexec.log")"
dead=999999
while [ -d "/proc/$dead" ]; do
	dead=$((dead + 1))
done
python3 -c 'import socket; s=socket.socket(socket.AF_UNIX); s.bind("'"$SW"'/local/sock/host-processor-'"$dead"'")'
chmod +t "$SW/local/sock"
cat > "$SCRATCH/sudo-rm" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" > "$NP_SUDO_LOG"
while [ "$#" -gt 1 ]; do
	shift
done
/bin/rm -f -- "$1"
EOF
chmod 0755 "$SCRATCH/sudo-rm"
(
	rm() { return 1; }
	id() { printf '%s\n' rapiduser; }
	NP_SUDO=$SCRATCH/sudo-rm NP_SUDO_LOG=$SCRATCH/sudo-rm.log np_clean_stale_sockets "$SW/local/sock"
)
[ ! -S "$SW/local/sock/host-processor-$dead" ] || fail "a socket the current account could not remove was kept"
grep -q -- '-u' "$SCRATCH/sudo-rm.log" || fail "the socket was not removed as its owner: $(cat "$SCRATCH/sudo-rm.log")"
grep -q 'np_reexec_as_service' "$ROOT/nextpyp" || fail "start does not switch to the service account"
grep -q 'continues as the service account' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not say start runs as the service account"
idle=$(np_warn_stop_idle 0)
printf '%s\n' "$idle" | grep -q 'WARN: nextPYP is not running.' || fail "stop of a stopped website was silent: $idle"
busy=$(np_warn_stop_idle 1)
printf '%s\n' "$busy" | grep -q 'not running' && fail "stop warned after it found something to stop"
quiet=$(NP_QUIET_SETUP=1 np_warn_stop_idle 0)
printf '%s\n' "$quiet" | grep -q 'not running' && fail "restart warned that the website was not running"
grep -q 'np_warn_stop_idle' "$ROOT/nextpyp" || fail "nextpyp stop does not warn when nothing is running"
grep -q 'WARN: nextPYP is not running.' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/operate.rst" || fail "the operate page does not name the idle stop warning"
mkdir -p "$SCRATCH/private-cwd"
chmod 700 "$SCRATCH/private-cwd"
cat > "$SCRATCH/sudo-cwd" << 'EOF'
#!/bin/sh
pwd > "$NP_CWD_LOG"
exit 0
EOF
chmod 0755 "$SCRATCH/sudo-cwd"
(
	cd "$SCRATCH/private-cwd"
	NP_SUDO=$SCRATCH/sudo-cwd NP_CWD_LOG=$SCRATCH/cwd.txt \
		NP_USER_NAME=alice NP_HERE=$SW \
		np_reexec_as_service stop
)
grep -qx "$SW" "$SCRATCH/cwd.txt" || fail "stop kept the caller's directory: $(cat "$SCRATCH/cwd.txt")"
got=$(
	cd "$SW"
	NP_USER_NAME=nextpyp NP_HERE=$SW np_reexec_as_service stop
	pwd
)
[ "$got" = "$SW" ] || fail "a usable directory was replaced: $got"

echo "153. a second install uses the saved wizard answers"
MEM=$SCRATCH/wizard-memory
mkdir -p "$MEM"
cat > "$MEM/.wizard.env" << 'EOF'
PYP_WIZARD_DONE=1
PYP_INSTALL_DIR=/opt/nextpyp
PYP_STORAGE=/data/nextpyp
PYP_PROFILE=workstation
EOF
out=$(
	unset PYP_WIZARD_DONE PYP_INSTALL_DIR PYP_STORAGE PYP_PROFILE PYP_WIZARD PYP_YES PYP_NONINTERACTIVE
	np_wizard_maybe "$MEM"
	printf 'STORAGE=%s\n' "${PYP_STORAGE:-}"
	printf 'DIR=%s\n' "${PYP_INSTALL_DIR:-}"
)
printf '%s\n' "$out" | grep -q 'Using the answers saved' || fail "a saved wizard run asked again: $out"
printf '%s\n' "$out" | grep -q -- '--interactive' || fail "the saved-answer note did not say how to change them"
printf '%s\n' "$out" | grep -q 'STORAGE=/data/nextpyp' || fail "the saved storage path was not loaded: $out"
printf '%s\n' "$out" | grep -q 'DIR=/opt/nextpyp' || fail "the saved install directory was not loaded: $out"
out=$(
	unset PYP_WIZARD_DONE PYP_INSTALL_DIR PYP_PROFILE PYP_WIZARD
	PYP_STORAGE=/keep
	np_wizard_load "$MEM/.wizard.env"
	printf 'STORAGE=%s\n' "${PYP_STORAGE:-}"
	printf 'DIR=%s\n' "${PYP_INSTALL_DIR:-}"
)
printf '%s\n' "$out" | grep -q 'STORAGE=/keep' || fail "a command-line answer was replaced by the saved file: $out"
printf '%s\n' "$out" | grep -q 'DIR=/opt/nextpyp' || fail "an unset answer was not filled from the saved file: $out"
grep -q 'np_wizard_load' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not load saved answers"
CANCEL=$SCRATCH/wizard-cancel
mkdir -p "$CANCEL"
(
	unset PYP_WIZARD_DONE
	PYP_INSTALL_DIR=/tmp/nextpyp PYP_STORAGE=/tmp/nextpyp PYP_AUTH=login PYP_WIZARD_DONE=1 \
		np_wizard_save "$CANCEL/.wizard.env" 0
)
grep -q 'PYP_INSTALL_DIR=/tmp/nextpyp' "$CANCEL/.wizard.env" || fail "a cancelled wizard did not keep the install directory"
grep -q 'PYP_WIZARD_DONE=' "$CANCEL/.wizard.env" && fail "a cancelled wizard was marked finished"
out=$(
	unset PYP_WIZARD_DONE PYP_INSTALL_DIR PYP_STORAGE PYP_AUTH PYP_WIZARD PYP_YES PYP_NONINTERACTIVE
	np_wizard_maybe "$CANCEL"
	printf 'DIR=%s\n' "${PYP_INSTALL_DIR:-}"
)
printf '%s\n' "$out" | grep -q 'DIR=/tmp/nextpyp' || fail "a cancelled wizard did not restore the install directory: $out"
printf '%s\n' "$out" | grep -q 'Using the answers saved' && fail "a cancelled wizard skipped the questions"
grep -q 'They are used again only if the install did not finish' "$(cd "$ROOT/../.." && pwd)/pyp/docs/start/install.rst" || fail "the install page does not say when saved answers are reused"

echo "154. a command outside the install tree finds the library, and a failed fetch unit is replaced"
FIND=$SCRATCH/find-install
mkdir -p "$FIND/bin" "$FIND/install/lib" "$FIND/home/.config/systemd/user"
ln -s "$ROOT/lib/nextpyp-ops.sh" "$FIND/install/lib/nextpyp-ops.sh"
ln -s "$ROOT/lib/nextpyp-phase2.sh" "$FIND/install/lib/nextpyp-phase2.sh"
printf 'version = "test"\n' > "$FIND/install/installed.toml"
cp "$ROOT/nextpyp" "$FIND/bin/nextpyp"
chmod 0755 "$FIND/bin/nextpyp"
printf 'ExecStart=%s/nextpyp start\n' "$FIND/install" > "$FIND/home/.config/systemd/user/nextpyp.service"
out=$(HOME=$FIND/home XDG_CONFIG_HOME=$FIND/home/.config NP_CANON_DIR=$FIND/missing \
	"$FIND/bin/nextpyp" fetch-status 2>&1) || fail "fetch-status could not find the install: $out"
printf '%s\n' "$out" | grep -q 'No container download is recorded.' || fail "the user install was not used: $out"
printf '%s\n' "$out" | grep -q 'operations library not found' && fail "the library was still missing: $out"
cat > "$SCRATCH/userctl" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_USERCTL_LOG"
exit 0
EOF
cat > "$SCRATCH/systemd-run" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" > "$NP_RUN_LOG"
exit 0
EOF
chmod 0755 "$SCRATCH/userctl" "$SCRATCH/systemd-run"
: > "$SCRATCH/userctl.log"
(
	PYP_FETCH=background NP_USER_SYSTEMD=1 NP_HERE=$FIND/install NP_SCRIPT=$FIND/install/nextpyp \
		NP_SYSTEMCTL_USER=$SCRATCH/userctl NP_USERCTL_LOG=$SCRATCH/userctl.log \
		NP_SYSTEMD_RUN=$SCRATCH/systemd-run NP_RUN_LOG=$SCRATCH/systemd-run.log \
		np_enable_background_fetch >"$SCRATCH/fetch-replace.out"
)
grep -q 'Replacing the previous nextpyp-fetch service.' "$SCRATCH/fetch-replace.out" || fail "a loaded fetch unit was not replaced"
grep -q -- '--user stop nextpyp-fetch' "$SCRATCH/userctl.log" || fail "the old fetch unit was not stopped"
grep -q -- '--user reset-failed nextpyp-fetch' "$SCRATCH/userctl.log" || fail "the old fetch unit was not cleared"
grep -q -- '--unit nextpyp-fetch' "$SCRATCH/systemd-run.log" || fail "the download was not started again: $(cat "$SCRATCH/systemd-run.log")"

echo "155. a live nextPYP instance is left alone, and a leftover name is replaced"
dead=999999
while [ -d "/proc/$dead" ]; do
	dead=$((dead + 1))
done
cat > "$SCRATCH/instance-list" << EOF
#!/bin/sh
printf '%s\n' "\$NP_INSTANCE_ROW"
EOF
cat > "$SCRATCH/instance-bin" << 'EOF'
#!/bin/sh
printf '%s\n' "$*" >> "$NP_APPTAINER_LOG"
case "$*" in
	"instance start "*)
		n=$(grep -c 'instance start' "$NP_APPTAINER_LOG" || true)
		if [ "$n" = 1 ] && [ "${NP_START_FAIL:-}" = 1 ]; then
			echo "FATAL: instance nextPYP already exists" >&2
			exit 255
		fi
		;;
esac
exit 0
EOF
chmod 0755 "$SCRATCH/instance-list" "$SCRATCH/instance-bin"
: > "$SCRATCH/instance.log"
rc=0
NP_INSTANCE_LIST=$SCRATCH/instance-list NP_INSTANCE_ROW="nextPYP $$ img" \
	NP_APPTAINER=$SCRATCH/instance-bin NP_APPTAINER_LOG=$SCRATCH/instance.log \
	np_clear_stale_instance >"$SCRATCH/instance-live.out" || rc=$?
[ "$rc" = 1 ] || fail "a live instance returned $rc, expected 1"
[ "$NP_INSTANCE_PID" = "$$" ] || fail "the live pid was $NP_INSTANCE_PID"
[ ! -s "$SCRATCH/instance.log" ] || fail "a live instance was stopped: $(cat "$SCRATCH/instance.log")"
: > "$SCRATCH/instance.log"
NP_INSTANCE_LIST=$SCRATCH/instance-list NP_INSTANCE_ROW="nextPYP $dead img" \
	NP_APPTAINER=$SCRATCH/instance-bin NP_APPTAINER_LOG=$SCRATCH/instance.log \
	np_clear_stale_instance >"$SCRATCH/instance-dead.out"
grep -q 'Replacing a leftover nextPYP instance.' "$SCRATCH/instance-dead.out" || fail "a dead instance was not replaced"
grep -q 'instance stop nextPYP' "$SCRATCH/instance.log" || fail "the leftover instance was not stopped"
: > "$SCRATCH/instance.log"
NP_INSTANCE_LIST=$SCRATCH/instance-list NP_INSTANCE_ROW="" \
	NP_APPTAINER=$SCRATCH/instance-bin NP_APPTAINER_LOG=$SCRATCH/instance.log NP_START_FAIL=1 \
	np_instance_start --no-home >"$SCRATCH/instance-retry.out"
grep -q 'Replacing a leftover nextPYP instance.' "$SCRATCH/instance-retry.out" || fail "a reserved name was not replaced"
grep -q 'instance stop nextPYP' "$SCRATCH/instance.log" || fail "the reserved name was not stopped"
[ "$(grep -c 'instance start' "$SCRATCH/instance.log")" = 2 ] || fail "the instance was not started again: $(cat "$SCRATCH/instance.log")"
: > "$SCRATCH/instance.log"
rc=0
NP_INSTANCE_LIST=$SCRATCH/instance-list NP_INSTANCE_ROW="nextPYP $$ img" \
	NP_APPTAINER=$SCRATCH/instance-bin NP_APPTAINER_LOG=$SCRATCH/instance.log NP_START_FAIL=1 \
	np_instance_start --no-home >"$SCRATCH/instance-busy.out" || rc=$?
[ "$rc" = 2 ] || fail "a live name returned $rc, expected 2"
grep -q 'instance stop nextPYP' "$SCRATCH/instance.log" && fail "a live name was stopped on retry"

echo "156. package drop-ins, package configure, slurm.key, the cluster guard, and the sudo helper steps"
DROP=$SCRATCH/dropins
mkdir -p "$DROP"
NP_UNIT_DROPIN_DIR=$DROP np_write_package_dropins /opt/nextpyp/install.env nextpyp alice /opt/nextpyp/sharedExec >/dev/null
grep -q '^User=nextpyp$' "$DROP/nextPYP.service.d/install.conf" || fail "the service drop-in did not set the user"
grep -q 'EnvironmentFile=.*/opt/nextpyp/install.env' "$DROP/nextPYP.service.d/install.conf" || fail "the service drop-in did not name install.env"
grep -q '^ConditionPathExists=!/opt/nextpyp/sharedExec/containers/pyp.sif$' "$DROP/nextPYP-fetch.service.d/install.conf" || fail "the fetch drop-in did not skip a finished download"
grep -q '^User=alice$' "$DROP/nextPYP-fetch.service.d/install.conf" || fail "the fetch drop-in did not run as the download account"
[ "$(stat -c %a "$DROP/nextPYP.service.d/install.conf")" = 644 ] || fail "the drop-in is not 0644"
NP_FORCE=1 NP_UNIT_DROPIN_DIR=$DROP np_write_package_dropins /opt/nextpyp/install.env nextpyp alice /opt/nextpyp/sharedExec 9.9.9 >/dev/null
grep -q '^ConditionPathExists=!/opt/nextpyp/sharedExec/containers/pyp-9.9.9.sif$' "$DROP/nextPYP-fetch.service.d/install.conf" \
	|| fail "a forced package drop-in did not wait for the versioned container"
NP_UNIT_DROPIN_DIR=$DROP np_write_package_dropins /opt/nextpyp/install.env nextpyp root "" >/dev/null
grep -q '^User=' "$DROP/nextPYP-fetch.service.d/install.conf" && fail "a root download account was written as User="
grep -q 'ConditionPathExists' "$DROP/nextPYP-fetch.service.d/install.conf" && fail "an empty exec dir still wrote a condition"
PKG=$SCRATCH/package-configure
mkdir -p "$PKG/root" "$PKG/lib" "$PKG/storage"
: > "$PKG/lib/install"
out=$(
	NP_PACKAGE=1 NP_PACKAGE_DRY=1 NP_PACKAGE_FREE=99999999 NP_INSTALL_ENV=$PKG/install.env NP_PACKAGE_ROOT=$PKG/root \
		NP_PACKAGE_LIB=$PKG/lib PYP_STORAGE=$PKG/storage PYP_YES=1 PYP_ADMIN=alice \
		np_package_configure 2>&1
) || fail "package configure dry run failed: $out"
printf '%s\n' "$out" | grep -q "\[root\] (cd $PKG/root && $PKG/lib/install --non-interactive)" || fail "package configure does not run the packaged installer: $out"
grep -q "^PYP_STORAGE=$PKG/storage$" "$PKG/install.env" || fail "package configure did not record the storage folder"
grep -q '^PYP_ADMIN=alice$' "$PKG/install.env" || fail "package configure did not record the administrator"
grep -q '^PYP_FETCH=background$' "$PKG/install.env" || fail "package configure did not pick the background download"
rc=0
out=$(
	NP_PACKAGE=1 NP_PACKAGE_DRY=1 NP_PACKAGE_FREE=99999999 NP_INSTALL_ENV=$PKG/install.env NP_PACKAGE_ROOT=$PKG/root \
		NP_PACKAGE_LIB=$PKG/missing PYP_STORAGE=$PKG/storage PYP_YES=1 \
		np_package_configure 2>&1
) || rc=$?
[ "$rc" != 0 ] || fail "package configure ran without a packaged installer"
printf '%s\n' "$out" | grep -q 'package installer is missing' || fail "a missing packaged installer was not named: $out"
grep -q 'ConditionPathExists=!' "$ROOT/lib/nextpyp-ops.sh" || fail "the fetch unit has no skip-when-done condition"
grep -q 'nextPYP.service.d' "$ROOT/packaging/scripts/postremove.sh" || fail "package removal leaves the drop-ins behind"
grep -q 'nextpyp-login' "$ROOT/packaging/build-packages.sh" || fail "the build does not produce nextpyp-login"
grep -q '__TARGET_VERSION__' "$ROOT/packaging/build-packages.sh" || fail "the build does not stamp the packaged installer's version"
grep -q 'usr/lib/nextpyp' "$ROOT/nextpyp" || fail "nextpyp does not look for the library in /usr/lib/nextpyp"
KEYHOME=$SCRATCH/keyhome
mkdir -p "$KEYHOME/.ssh"
[ "$(NP_SERVICE_HOME=$KEYHOME np_slurm_key_path)" = "$KEYHOME/.ssh/id_ed25519" ] || fail "a fresh home did not pick id_ed25519"
: > "$KEYHOME/.ssh/id_rsa"
[ -z "$(NP_SERVICE_HOME=$KEYHOME np_slurm_key_path)" ] || fail "an existing id_rsa (the app's default) still got a key line"
: > "$KEYHOME/.ssh/id_ed25519"
[ "$(NP_SERVICE_HOME=$KEYHOME np_slurm_key_path)" = "$KEYHOME/.ssh/id_ed25519" ] || fail "id_ed25519 did not win when both keys exist"
[ -z "$(NP_SERVICE_HOME= np_slurm_key_path)" ] || fail "an unknown home still produced a key path"
out=$(
	NP_SERVICE_HOME=$KEYHOME PYP_SLURM_HOST=login.example PYP_REMOTE=true PYP_AUTH=login \
		np_render_config /scratch /local /shared /sharedExec /workflows
)
printf '%s\n' "$out" | grep -q "^key = '$KEYHOME/.ssh/id_ed25519'$" || fail "config.toml does not name the installer's key: $out"
printf '%s\n' "$out" | grep -q "^host = 'login.example'$" || fail "config.toml lost the SLURM host: $out"
out=$(NP_SERVICE_HOME=$KEYHOME PYP_AUTH=login np_render_config /scratch /local /shared /sharedExec /workflows)
printf '%s\n' "$out" | grep -q '^key = ' && fail "a workstation config.toml has a slurm key: $out"
rc=0
out=$(PYP_BINDS=/opt/nextpyp/data np_render_config /scratch /local /shared /sharedExec /workflows 2>&1) || rc=$?
[ "$rc" = "$NP_REFUSED" ] || fail "a system data folder exited $rc, expected $NP_REFUSED: $out"
printf '%s\n' "$out" | grep -q '/opt/nextpyp/data is not allowed as a data folder.' || fail "the refusal did not name the folder: $out"
printf '%s\n' "$out" | grep -q 'binds = ' && fail "a refused data folder was written into the config: $out"
out=$(PYP_BINDS=/data/microscopy np_render_config /scratch /local /shared /sharedExec /workflows)
printf '%s\n' "$out" | grep -Fq "binds = ['/data/microscopy']" || fail "a real data folder was not written: $out"
unset PYP_BINDS
grep -q 'np_bind_denied "$part"' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard does not reject a system data folder"
grep -q 'is not allowed as a data folder' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name a refused data folder"
rc=0
out=$( PYP_SLURM_HOST=login.example PYP_REMOTE=false PYP_AUTH=login np_remote_auth_guard 2>&1 ) || rc=$?
[ "$rc" = "$NP_USAGE" ] || fail "cluster with PYP_REMOTE=false exit $rc, expected $NP_USAGE"
printf '%s\n' "$out" | grep -q '127.0.0.1 is this machine only' || fail "the cluster guard did not explain itself: $out"
( PYP_SLURM_HOST=login.example PYP_REMOTE=true PYP_AUTH=login np_remote_auth_guard ) || fail "a cluster with remote access and a login was refused"
( PYP_REMOTE=false np_remote_auth_guard ) || fail "a workstation with PYP_REMOTE=false was refused"
grep -q 'Will people use nextPYP only from this computer?' "$ROOT/lib/nextpyp-phase2.sh" || fail "the wizard lost the plain remote-access question"
grep -q 'cluster install, so the website listens on the network' "$ROOT/lib/nextpyp-phase2.sh" || fail "a cluster wizard run still asks about remote access"
out=$(
	unset PYP_AUTH PYP_FETCH PYP_CREATE
	PYP_INSTALL_DEPS=true np_cli_defaults_note
)
printf '%s\n' "$out" | grep -q 'PYP_AUTH is not set' || fail "the command-line note skipped PYP_AUTH: $out"
printf '%s\n' "$out" | grep -q 'PYP_FETCH is not set' || fail "the command-line note skipped PYP_FETCH: $out"
printf '%s\n' "$out" | grep -q 'PYP_CREATE is not set' || fail "the command-line note skipped PYP_CREATE: $out"
out=$(PYP_AUTH=login PYP_FETCH=background PYP_CREATE=true PYP_INSTALL_DEPS=true np_cli_defaults_note)
[ -z "$out" ] || fail "matching answers still printed the command-line note: $out"
EXIST=$SCRATCH/existing-fetch
mkdir -p "$EXIST/local"
mode=$(unset PYP_FETCH; np_fetch_mode "$EXIST")
[ "$mode" = "background" ] || fail "an existing install waited for the compute container, got ${mode:-empty}"
mode=$(unset PYP_FETCH; np_fetch_mode "$SCRATCH/brand-new-fetch")
[ -z "$mode" ] || fail "a fresh command-line install no longer waits, got $mode"
mode=$(PYP_FETCH=wait np_fetch_mode "$EXIST")
[ "$mode" = "wait" ] || fail "an explicit wait was replaced with $mode"
grep -q 'np_fetch_mode' "$ROOT/install" || fail "install does not use the existing-install download default"
grep -q 'np_cli_defaults_note' "$ROOT/install" || fail "the installer does not print the command-line note"
HELP=$SCRATCH/helper-steps
mkdir -p "$HELP/local/sock"
: > "$HELP/user-processor"
out=$(
	NP_EUID=0 NP_HERE=$HELP PYP_USER_SWITCH=sudo PYP_USERS_GROUP=labusers \
		NP_ROOT_DRY=1 np_run_sudo_helper_steps "$HELP" 2>&1
) || fail "the sudo helper steps failed: $out"
printf '%s\n' "$out" | grep -q 'Installing the user-switch helper' || fail "the helper steps did not announce themselves: $out"
printf '%s\n' "$out" | grep -q '\[root\] groupadd --system labusers' || fail "the helper steps did not plan the group: $out"
printf '%s\n' "$out" | grep -q '/usr/libexec/nextpyp/user-processor' || fail "the helper steps did not plan the helper: $out"
printf '%s\n' "$out" | grep -q 'install -d -o root -g root -m 0755 -- /usr/libexec/nextpyp' || fail "the helper directory is not created: $out"
dirline=$(printf '%s\n' "$out" | grep -n 'install -d -o root -g root -m 0755' | head -n 1 | cut -d: -f1)
fileline=$(printf '%s\n' "$out" | grep -n 'install -o root -g root -m 0755' | head -n 1 | cut -d: -f1)
[ -n "$dirline" ] && [ -n "$fileline" ] && [ "$dirline" -lt "$fileline" ] || fail "the helper directory is not created before the file: $out"
out=$(NP_EUID=0 NP_HERE=$HELP PYP_USER_SWITCH=setuid np_run_sudo_helper_steps "$HELP" 2>&1) || fail "setuid mode failed: $out"
[ -z "$out" ] || fail "setuid mode still planned the sudo helper: $out"
grep -q 'np_run_sudo_helper_steps' "$ROOT/install" || fail "the installer never runs the sudo helper steps"
grep -q 'slurm.key' "$ROOT/nextpyp-config" || fail "nextpyp-config does not know slurm.key"
grep -q 'slurm.userSwitch' "$ROOT/nextpyp-config" || fail "nextpyp-config does not know slurm.userSwitch"
grep -q 'ansible_become\|become: true' "$(cd "$ROOT/.." && pwd)/deploy/ansible/workstation.yml" || fail "the Ansible playbook does not become root"
grep -q 'nextpyp_slurm_host' "$(cd "$ROOT/.." && pwd)/deploy/ansible/roles/nextpyp/defaults/main.yml" || fail "the Ansible role has no cluster variables"
grep -q 'nextpyp upgrade' "$(cd "$ROOT/.." && pwd)/deploy/ansible/roles/nextpyp/tasks/main.yml" || fail "the Ansible role does not upgrade"
echo "157. a broken local symlink is replaced, and a link to a directory is kept"
RE=$SCRATCH/reinstall-local
mkdir -p "$RE/dist" "$RE/real/db"
printf 'rows\n' > "$RE/real/db/marker"
cat > "$RE/apptainer" << 'EOF'
#!/bin/sh
printf '%s\n' "apptainer version 1.3.4"
EOF
chmod 0755 "$RE/apptainer"
reinstall_local() { # directory
	set +e
	( cd "$1" && NP_APPTAINER=$RE/apptainer NP_CANON_LINK=$RE/no-canon \
		PYP_NONINTERACTIVE=1 PYP_STORAGE="$1" PYP_STORAGE_OK=true PYP_DIST=$RE/dist \
		PYP_CREATE=true sh "$ROOT/install" >"$1.out" 2>&1 )
	set -e
}
mkdir -p "$RE/dangle"
ln -s missing-target "$RE/dangle/local"
reinstall_local "$RE/dangle"
[ -d "$RE/dangle/local" ] && [ ! -L "$RE/dangle/local" ] || fail "a dangling local symlink was not replaced with a directory"
grep -q 'Replacing broken symlink' "$RE/dangle.out" || fail "a dangling symlink was not announced"
grep -q "cannot create directory" "$RE/dangle.out" && fail "mkdir still failed on a dangling symlink"
mkdir -p "$RE/loop"
ln -s local "$RE/loop/local"
reinstall_local "$RE/loop"
[ -d "$RE/loop/local" ] && [ ! -L "$RE/loop/local" ] || fail "a symlink to itself was not replaced"
grep -q "cannot create directory" "$RE/loop.out" && fail "mkdir still failed on a symlink to itself"
mkdir -p "$RE/file"
printf 'notdir\n' > "$RE/file/local"
set +e
( cd "$RE/file" && NP_APPTAINER=$RE/apptainer NP_CANON_LINK=$RE/no-canon \
	PYP_NONINTERACTIVE=1 PYP_STORAGE="$RE/file" PYP_STORAGE_OK=true PYP_DIST=$RE/dist \
	PYP_CREATE=true sh "$ROOT/install" >"$RE/file.out" 2>&1 )
rc=$?
set -e
[ "$rc" != 0 ] || fail "a file named local was accepted"
grep -q 'exists and is not a directory' "$RE/file.out" || fail "a file named local was not explained"
[ -f "$RE/file/local" ] || fail "the file named local was deleted"
mkdir -p "$RE/keep"
ln -s "$RE/real" "$RE/keep/local"
reinstall_local "$RE/keep"
[ -L "$RE/keep/local" ] || fail "a local symlink to a directory was replaced"
[ "$(readlink "$RE/keep/local")" = "$RE/real" ] || fail "the local symlink no longer points at the data: $(readlink "$RE/keep/local")"
[ -f "$RE/real/db/marker" ] || fail "the database marker was lost"
grep -q 'Too many levels of symbolic links' "$RE/keep.out" && fail "the install pointed local at itself"

echo "158. --interactive asks once when the install directory is somewhere else"
REASK=$(mktemp -d "$ROOT/../.np-wizard-reexec.XXXXXX")
REASK=$(cd "$REASK" && pwd -P)
trap 'rm -rf "$SCRATCH" "$REASK"' EXIT
mkdir -p "$REASK/launch" "$REASK/install" "$REASK/dist" "$REASK/home"
cat > "$REASK/apptainer" << 'EOF'
#!/bin/sh
printf '%s\n' "apptainer version 1.3.4"
EOF
chmod 0755 "$REASK/apptainer"
(
	cd "$REASK/launch"
	HOME=$REASK/home NP_APPTAINER=$REASK/apptainer NP_CANON_LINK=$REASK/no-canon \
		PYP_INSTALL_DIR=$REASK/install PYP_STORAGE=$REASK/install PYP_STORAGE_OK=true \
		PYP_PROFILE=workstation PYP_DIST=$REASK/dist \
		sh "$ROOT/install" --interactive </dev/null >"$REASK/twice.out" 2>&1
) || true
setups=$(grep -c 'nextPYP setup' "$REASK/twice.out" || true)
[ "$setups" = 1 ] || fail "--interactive asked $setups times, expected 1: $(cat "$REASK/twice.out")"
saves=$(grep -c 'Saved answers' "$REASK/twice.out" || true)
[ "$saves" = 1 ] || fail "the wizard saved answers $saves times: $(cat "$REASK/twice.out")"
grep -q 'Installing nextPYP' "$REASK/twice.out" || fail "the install did not continue after the wizard: $(cat "$REASK/twice.out")"
mkdir -p "$REASK/same"
(
	cd "$REASK/same"
	HOME=$REASK/home NP_APPTAINER=$REASK/apptainer NP_CANON_LINK=$REASK/no-canon \
		PYP_INSTALL_DIR=$REASK/same PYP_STORAGE=$REASK/same PYP_STORAGE_OK=true \
		PYP_PROFILE=workstation PYP_DIST=$REASK/dist \
		sh "$ROOT/install" --interactive </dev/null >"$REASK/once.out" 2>&1
) || true
setups=$(grep -c 'nextPYP setup' "$REASK/once.out" || true)
[ "$setups" = 1 ] || fail "a wizard in the install directory asked $setups times: $(cat "$REASK/once.out")"
rm -rf "$REASK"
trap 'rm -rf "$SCRATCH"' EXIT

echo "159. uninstall refuses a running server and keeps nextpyp when a folder stays"
RUN=$(mktemp -d "${TMPDIR:-/tmp}/nextpyp-uninstall-live.XXXXXX")
mkdir -p "$RUN/local/db" "$RUN/shared" "$RUN/sharedExec" "$RUN/workflows" "$RUN/bin"
printf 'cfg\n' > "$RUN/sharedExec/config.toml"
printf 'rows\n' > "$RUN/local/db/mongod.lock"
printf 'sif\n' > "$RUN/nextPYP.sif"
printf '#!/bin/sh\necho nextpyp\n' > "$RUN/nextpyp"
chmod 0755 "$RUN/nextpyp"
printf 'keep\n' > "$RUN/uninstall"
cat > "$RUN/instances" << EOF
#!/bin/sh
printf '%s\n' "nextPYP 4242 $RUN/nextPYP.sif"
EOF
chmod 0755 "$RUN/instances"
set +e
NP_UNINSTALL_HERE="$RUN" NP_INSTANCE_LIST="$RUN/instances" NP_READ_LINE=purge \
	sh "$ROOT/uninstall" --purge > "$RUN/running.out" 2>&1
rc=$?
set -e
[ "$rc" != 0 ] || fail "uninstall removed a running server"
[ -f "$RUN/nextPYP.sif" ] || fail "the container was deleted while the server was running"
[ -f "$RUN/nextpyp" ] || fail "nextpyp was deleted while the server was running"
[ -f "$RUN/local/db/mongod.lock" ] || fail "the database was deleted while the server was running"
grep -q 'still running' "$RUN/running.out" || fail "a running server was not explained: $(cat "$RUN/running.out")"
grep -q "$RUN/nextpyp\" stop" "$RUN/running.out" || fail "the stop command was not named: $(cat "$RUN/running.out")"
printf '#!/bin/sh\nexit 0\n' > "$RUN/instances"
cat > "$RUN/bin/rm" << 'EOF'
#!/bin/sh
for arg in "$@"; do
	case "$arg" in
		*/local|*/local/*)
			echo "rm: cannot remove '$arg': Directory not empty" >&2
			exit 1
			;;
	esac
done
exec /bin/rm "$@"
EOF
chmod 0755 "$RUN/bin/rm"
set +e
PATH="$RUN/bin:$PATH" NP_UNINSTALL_HERE="$RUN" NP_INSTANCE_LIST="$RUN/instances" NP_READ_LINE=purge \
	sh "$ROOT/uninstall" --purge > "$RUN/busy.out" 2>&1
rc=$?
set -e
[ "$rc" != 0 ] || fail "a busy database was deleted"
[ -f "$RUN/nextpyp" ] || fail "a failed purge removed nextpyp"
[ -f "$RUN/nextPYP.sif" ] || fail "a failed purge removed the container"
[ -f "$RUN/local/db/mongod.lock" ] || fail "a failed purge removed the database"
[ -d "$RUN/shared" ] || fail "a failed purge kept deleting after the first folder"
[ -f "$RUN/sharedExec/config.toml" ] || fail "a failed purge removed the configuration"
grep -q 'may still have files open' "$RUN/busy.out" || fail "a busy folder was not explained: $(cat "$RUN/busy.out")"
grep -q 'left in place' "$RUN/busy.out" || fail "a failed purge did not say the program was kept: $(cat "$RUN/busy.out")"
grep -q 'apptainer instance stop nextPYP' "$RUN/busy.out" || fail "a failed purge did not name the instance stop: $(cat "$RUN/busy.out")"
NP_UNINSTALL_HERE="$RUN" NP_INSTANCE_LIST="$RUN/instances" NP_READ_LINE=purge \
	sh "$ROOT/uninstall" --purge > "$RUN/stopped.out" 2>&1
[ ! -e "$RUN/local" ] || fail "a stopped server was not purged: $(cat "$RUN/stopped.out")"
grep -q 'owned by some other user' "$RUN/stopped.out" && fail "the retry could not identify the install: $(cat "$RUN/stopped.out")"
rm -rf "$RUN"

echo "160. a private home directory is named when the service account cannot enter it"
PRIV=$SCRATCH/private-home
mkdir -p "$PRIV/home/rapiduser/test"
# The scratch directory itself is private. Open every folder we own above the home
# so the stand-in account is stopped by the home directory, as nextpyp is on a mode 750 home.
opened=$PRIV
while [ "$opened" != "/" ] && [ -O "$opened" ]; do
	chmod a+x "$opened"
	opened=$(dirname "$opened")
done
chmod 755 "$PRIV/home" "$PRIV/home/rapiduser/test"
chmod 750 "$PRIV/home/rapiduser"
cat > "$PRIV/enter" << 'EOF'
#!/bin/sh
shift
if [ "$1" = test ] && [ "$2" = -x ]; then
	mode=$(stat -c %a "$3")
	other=${mode#"${mode%?}"}
	case $other in
		1|3|5|7) exit 0 ;;
	esac
	exit 1
fi
exec "$@"
EOF
chmod 0755 "$PRIV/enter"
blocked=$(NP_ENTER_AS=$PRIV/enter np_blocked_ancestor "$PRIV/home/rapiduser/test" nextpyp)
[ "$blocked" = "$PRIV/home/rapiduser" ] || fail "the private home was not the blocker: ${blocked:-<empty>}"
NP_ENTER_AS=$PRIV/enter np_mkdir_unreachable "$PRIV/home/rapiduser/test/local" nextpyp "$blocked" > "$PRIV/out"
grep -q "Could not create $PRIV/home/rapiduser/test/local as nextpyp." "$PRIV/out" || fail "the folder being created was not named: $(cat "$PRIV/out")"
grep -q "nextpyp cannot enter $PRIV/home/rapiduser." "$PRIV/out" || fail "the private directory was not named: $(cat "$PRIV/out")"
grep -q 'mode 750' "$PRIV/out" || fail "the mode was not named: $(cat "$PRIV/out")"
grep -q 'Choose a storage folder nextpyp can enter' "$PRIV/out" || fail "the message did not say where to put storage: $(cat "$PRIV/out")"
chmod 755 "$PRIV/home/rapiduser"
blocked=$(NP_ENTER_AS=$PRIV/enter np_blocked_ancestor "$PRIV/home/rapiduser/test" nextpyp || true)
[ -z "$blocked" ] || fail "a searchable home was blocked: $blocked"
owned=$(awk '/^mkdir_owned\(\)/,/^}/' "$ROOT/install")
printf '%s\n' "$owned" | grep -q 'exit 1' || fail "mkdir_owned does not exit when an existing folder has the wrong owner"
grep -q 'sudo_bin" -n true' "$ROOT/install" || fail "sudo_preflight still uses sudo -n -v instead of sudo -n true"
grep -q 'could not give \$sharedExecDir/containers' "$ROOT/install" \
	|| fail "a failed containers chown is not a hard error"
grep -q 'Setuid user-processors inherit that group' "$ROOT/install" \
	|| fail "a failed user-processors group fix is not a hard error in root mode"
grep -q 'leaving \$updirGroup' "$ROOT/install" \
	|| fail "user mode no longer warns when the user-processors group cannot be fixed"
checkline=$(printf '%s\n' "$owned" | grep -n 'refuse_unreachable' | head -n 1 | cut -d: -f1)
openline=$(printf '%s\n' "$owned" | grep -n 'chmod go+wx' | head -n 1 | cut -d: -f1)
[ -n "$checkline" ] && [ -n "$openline" ] && [ "$checkline" -lt "$openline" ] || fail "the reach check does not run before the parent is opened"
printf '%s\n' "$owned" | grep -q 'chmod "$backup" "$parent" || true' || fail "a failed create does not restore the parent mode"
grep -q 'cannot enter' "$(cd "$ROOT/../.." && pwd)/pyp/docs/help/troubleshooting.rst" || fail "troubleshooting does not name an unreachable directory"

echo "149. sudo user switching"
bash "$ROOT/test-userswitch.sh" || fail "the user-switch checks failed"
grep -q 'nextpyp-login' "$(cd "$ROOT/../.." && pwd)/pyp/docs/reference/hpc-request.rst" || fail "the HPC request page does not name the login package"
grep -q 'userSwitch' "$(cd "$ROOT/../.." && pwd)/pyp/docs/reference/config.rst" || fail "the config page does not name userSwitch"

echo "all upgrade tests passed"
