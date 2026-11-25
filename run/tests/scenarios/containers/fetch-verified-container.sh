#!/usr/bin/env bash
# npt: tier=2 tags=containers,download needs=cli timeout=240
# The nextpyp binary fetches the compute container: the manifest and its signature are checked
# first, the file is downloaded with resume, its hash is checked, and only then does it get its
# name behind pyp.sif: pyp-<version>-<start of its SHA-256>.sif, so a file with that name is
# a verified one, and two builds of one version never share a name. A second run downloads
# nothing. A cut connection is resumed, not
# restarted. A local copy (PYP_DIST) goes through the same checks. (D1, D3, D4, D6, F3, F5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
npt_test
npt_dist_world 300000
npt_httpd "$DIST"
containers=$NPT_W/containers
sum=$(sha256sum < "$DIST/pyp.sif" | cut -d ' ' -f 1)
name=pyp-test-${sum:0:12}.sif

# ---- a first fetch --------------------------------------------------------------------------
npt_fetch "$containers" test
npt_rc 0 "fetch-containers"
npt_out_has "[1/5] Check release test"
npt_out_has "[5/5] Install"
npt_out_has "The compute container is $containers/$name"
npt_eq "$(sha256sum < "$containers/$name" | cut -d ' ' -f 1)" "$sum" "the installed container"
npt_eq "$(stat -c %a "$containers/$name")" 444 "mode of the installed container"
npt_eq "$(readlink "$containers/pyp.sif")" "$name" "the live link"
npt_eq "$(npt_status_state "$containers")" verified "the status the website reads"
npt_absent "$containers/.staging/test/pyp.sif.partial"
npt_absent "$containers/.fetch.lock.d"
# No escape codes and no carriage returns in output that went to a file.
if grep -q $'\x1b\|\r' "$NPT_OUT"; then
	npt_fail "escape codes or carriage returns were written to a file: $(npt_tail)"
fi

# ---- the same again: nothing is downloaded --------------------------------------------------
: > "$NPT_HTTPD/requests"
npt_fetch "$containers" test
npt_rc 0 "fetch-containers when the container is installed"
npt_out_has "installed and matches the release"
[ -z "$(npt_httpd_requests /pyp.sif)" ] || npt_fail "the container was fetched again: $(npt_httpd_requests /pyp.sif)"

# ---- fetch-status ----------------------------------------------------------------------------
npt_run -- "$NPT_CLI" fetch-status --containers "$containers"
npt_rc 0 "fetch-status"
npt_out_has "container download: verified"
npt_run -- "$NPT_CLI" fetch-status --containers "$NPT_W/nowhere"
npt_rc 0 "fetch-status with no record"
npt_out_has "No container download is recorded."

# ---- a connection cut twice: the download resumes where it stopped -------------------------
rm -rf "$containers"
npt_httpd_faults "1 /pyp.sif truncate 100000" "1 /pyp.sif truncate 50000"
NP_TIMINGS=$NPT_W/timings; printf 'download-retry=200\n' > "$NP_TIMINGS"; export NP_TIMINGS
npt_fetch "$containers" test
npt_rc 0 "fetch-containers over two cut connections"
npt_eq "$(sha256sum < "$containers/pyp.sif" | cut -d ' ' -f 1)" "$sum" "the container after a resumed download"
npt_httpd_requests /pyp.sif | grep -q "range=100000 " || npt_fail "the second connection did not resume from byte 100000: $(npt_httpd_requests /pyp.sif | tr '\n' ';')"
npt_httpd_requests /pyp.sif | grep -q "range=150000 " || npt_fail "the third connection did not resume from byte 150000: $(npt_httpd_requests /pyp.sif | tr '\n' ';')"
unset NP_TIMINGS
npt_httpd_faults

# ---- a local copy goes through the same checks ---------------------------------------------
rm -rf "$containers"
PYP_DIST=$DIST npt_run --timeout 60 -- "$NPT_CLI" --color=never fetch-containers --containers "$containers" --version test
npt_rc 0 "fetch-containers from PYP_DIST"
npt_eq "$(sha256sum < "$containers/$name" | cut -d ' ' -f 1)" "$sum" "the container from a local copy"
npt_eq "$(npt_status_state "$containers")" verified "the status after a local copy"

# ---- a plain pyp.sif from an older install is kept, under another name ---------------------
rm -rf "$containers"
mkdir -p "$containers"
echo "the container an older install left" > "$containers/pyp.sif"
npt_fetch "$containers" test
npt_rc 0 "fetch-containers over a regular pyp.sif"
npt_eq "$(readlink "$containers/pyp.sif")" "$name" "the live link after replacing a regular file"
[ "$(cat "$containers"/pyp-unknown-*.sif)" = "the container an older install left" ] || npt_fail "the old regular pyp.sif was not kept: $(ls "$containers")"

# ---- a container under the older name that is this release's: it is not downloaded again -----
rm -rf "$containers"
mkdir -p "$containers"
cp "$DIST/pyp.sif" "$containers/pyp-test.sif"
ln -s pyp-test.sif "$containers/pyp.sif"
: > "$NPT_HTTPD/requests"
npt_fetch "$containers" test
npt_rc 0 "fetch-containers over a container with the older name"
[ -z "$(npt_httpd_requests /pyp.sif)" ] || npt_fail "a container that was already there was downloaded again"
npt_eq "$(readlink "$containers/pyp.sif")" "$name" "the live link after taking over the older name"
[ "$containers/$name" -ef "$containers/pyp-test.sif" ] || npt_fail "the older name and the verified name are not the same file"

# ---- the release is republished with another container: a new name, the link is left alone --
: > "$NPT_HTTPD/requests"
head -c 300000 /dev/urandom > "$DIST/pyp.sif"
npt_dist_sign
newsum=$(sha256sum < "$DIST/pyp.sif" | cut -d ' ' -f 1)
npt_fetch "$containers" test
npt_rc 0 "fetch-containers when the release was republished with another container"
npt_out_has "Jobs keep using"
npt_out_has "nextpyp upgrade test"
npt_eq "$(sha256sum < "$containers/$name" | cut -d ' ' -f 1)" "$sum" "the live container is untouched"
npt_eq "$(sha256sum < "$containers/pyp-test-${newsum:0:12}.sif" | cut -d ' ' -f 1)" "$newsum" "the new build's container"
npt_eq "$(npt_status_state "$containers")" verified "the status after fetching the new build's container"
npt_eq "$(readlink "$containers/pyp.sif")" "$name" "the live link after the release was republished"

# ---- verify-dist checks a local copy ---------------------------------------------------------
npt_run -- "$NPT_CLI" --color=never verify-dist "$DIST"
npt_rc 0 "verify-dist of a good copy"
npt_out_has "signature: good"
npt_out_has "verified: 3 files"
echo "stray" > "$DIST/notes.txt"
echo "changed" >> "$DIST/install"
npt_run -- "$NPT_CLI" --color=never verify-dist "$DIST"
npt_rc 5 "verify-dist of a copy with a changed file"
npt_out_has "install: install does not match"
npt_out_has "notes.txt is not part of the release"

npt_kill_world
npt_done
