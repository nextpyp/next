#!/usr/bin/env bash
# npt: tier=2 tags=containers,download,verify needs=cli timeout=240
# Verification fails closed. No signature: refused unless PYP_ALLOW_UNSIGNED=true. A signature by
# another key, or over other bytes: refused, always. A container whose hash is not the manifest's:
# discarded, so the next run can heal. A release republished during the download: detected. A
# crash after the download: the next run finishes without downloading again. (D2, D3, D4)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
npt_test
npt_dist_world 300000
npt_httpd "$DIST"
containers=$NPT_W/containers
sum=$(sha256sum < "$DIST/pyp.sif" | cut -d ' ' -f 1)

nothing_installed() { # what was tried
	if ls "$containers"/pyp-test*.sif > /dev/null 2>&1; then
		npt_fail "a container was installed after $1: $(ls "$containers")"
	fi
	npt_absent "$containers/pyp.sif"
}

# ---- no signature -----------------------------------------------------------------------------
mv "$DIST/SHA256SUMS.asc" "$NPT_W/asc.away"
npt_fetch "$containers" test
npt_rc 5 "fetch-containers of an unsigned release"
npt_out_has "publishes no signature"
npt_out_has "PYP_ALLOW_UNSIGNED=true"
nothing_installed "an unsigned release"
[ -z "$(npt_httpd_requests /pyp.sif)" ] || npt_fail "the container was downloaded before the signature was checked"

PYP_ALLOW_UNSIGNED=true npt_fetch "$containers" test
npt_rc 0 "fetch-containers of an unsigned release with PYP_ALLOW_UNSIGNED=true"
npt_out_has "WARN:"
npt_out_has "not signed"
npt_eq "$(readlink "$containers/pyp.sif")" "pyp-test-${sum:0:12}.sif" "the live link after an allowed unsigned fetch"
rm -rf "$containers"
mv "$NPT_W/asc.away" "$DIST/SHA256SUMS.asc"

# ---- a signature over other bytes --------------------------------------------------------------
cp "$DIST/SHA256SUMS" "$NPT_W/sums.good"
echo "$(printf '%064d' 1)  extra.bin" >> "$DIST/SHA256SUMS"
PYP_ALLOW_UNSIGNED=true npt_fetch "$containers" test
npt_rc 5 "fetch-containers with a manifest edited after signing (even with PYP_ALLOW_UNSIGNED)"
npt_out_has "The release signature is not valid."
npt_out_has "cannot be overridden"
nothing_installed "a signature over other bytes"
cp "$NPT_W/sums.good" "$DIST/SHA256SUMS"

# ---- a signature by another key ----------------------------------------------------------------
other=$NPT_W/other-gnupg
mkdir -p "$other" && chmod 700 "$other"
gpg --homedir "$other" --batch --quiet --passphrase '' --quick-generate-key "somebody else" ed25519 sign never 2> /dev/null
gpg --homedir "$other" --batch --yes --quiet --passphrase '' --pinentry-mode loopback --detach-sign --armor -o "$DIST/SHA256SUMS.asc" "$DIST/SHA256SUMS"
npt_fetch "$containers" test
npt_rc 5 "fetch-containers with a signature by another key"
npt_out_has "not the nextPYP release key"
nothing_installed "a signature by another key"
npt_dist_sign

# ---- the real key is the one built in --------------------------------------------------------
unset NP_RELEASE_KEY
npt_fetch "$containers" test
npt_rc 5 "fetch-containers with the test key not trusted"
npt_out_has "The release signature is not valid."
export NP_RELEASE_KEY=$DIST_KEY
npt_run -- "$NPT_CLI" __introspect
npt_out_has "release-key=B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32"

# ---- a key file others can write is not trusted --------------------------------------------
chmod 666 "$DIST_KEY"
npt_fetch "$containers" test
npt_rc 8 "fetch-containers with a world-writable key file"
chmod 600 "$DIST_KEY"

# ---- the served container does not match the manifest -----------------------------------------
cp "$DIST/pyp.sif" "$NPT_W/pyp.good"
head -c 300000 /dev/urandom > "$DIST/pyp.sif"   # the manifest still names the old hash
npt_fetch "$containers" test
npt_rc 5 "fetch-containers of a container that does not match the manifest"
npt_out_has "does not match the release manifest"
npt_eq "$(npt_status_state "$containers")" failed "the status after a mismatch"
grep -q '"error": "checksum mismatch"' "$containers/fetch-status.json" || npt_fail "the status does not name the mismatch: $(cat "$containers/fetch-status.json")"
npt_absent "$containers/.staging/test/pyp.sif.partial"
nothing_installed "a container that does not match the manifest"
# Served right again: the next run heals.
cp "$NPT_W/pyp.good" "$DIST/pyp.sif"
npt_fetch "$containers" test
npt_rc 0 "fetch-containers once the server serves the right bytes"
npt_eq "$(npt_status_state "$containers")" verified "the status after healing"
rm -rf "$containers"

# A release whose bytes stay wrong is not downloaded for ever.
head -c 300000 /dev/urandom > "$DIST/pyp.sif"
npt_fetch "$containers" test
npt_rc 5 "first mismatch"
npt_fetch "$containers" test
npt_rc 5 "second mismatch"
: > "$NPT_HTTPD/requests"
npt_fetch "$containers" test
npt_rc 5 "third run after two mismatches"
npt_out_has "failed its checksum twice"
[ -z "$(npt_httpd_requests /pyp.sif)" ] || npt_fail "the container was downloaded a third time"
# Republished with a matching manifest: downloaded again.
npt_dist_sign
npt_fetch "$containers" test
npt_rc 0 "fetch-containers after the release was republished correctly"
rm -rf "$containers"
cp "$NPT_W/pyp.good" "$DIST/pyp.sif"
npt_dist_sign

# ---- republished during the download -----------------------------------------------------------
other_dist=$NPT_W/dist2
cp -r "$DIST" "$other_dist"
head -c 300000 /dev/urandom > "$other_dist/pyp.sif"
(cd "$other_dist" && find . -maxdepth 1 -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$other_dist/SHA256SUMS"
gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback --detach-sign --armor -o "$other_dist/SHA256SUMS.asc" "$other_dist/SHA256SUMS"
# The connection is cut once. The manifest is read at the start, again before the first
# connection, and again before the second: by then the channel has been republished.
npt_httpd_faults "1 /pyp.sif truncate 100000" "2 /SHA256SUMS noop" "1 /SHA256SUMS swap $other_dist"
NP_TIMINGS=$NPT_W/timings; printf 'download-retry=200\n' > "$NP_TIMINGS"; export NP_TIMINGS
npt_fetch "$containers" test
npt_rc 4 "fetch-containers while the release is republished"
npt_out_has "republished while it was being downloaded"
nothing_installed "a release republished during the download"
unset NP_TIMINGS
# The server now serves the republished copy; start it again on the original.
npt_kill_world
npt_httpd "$DIST"
rm -rf "$containers"

# ---- a crash after the download: the next run verifies and installs, no second download ------
NP_FAULT_PLAN=$NPT_W/plan; printf 'fetch-after-download kill9\n' > "$NP_FAULT_PLAN"; chmod 600 "$NP_FAULT_PLAN"; export NP_FAULT_PLAN
npt_fetch "$containers" test
npt_rc 137 "fetch-containers killed after the download"
npt_eq "$(npt_status_state "$containers")" downloading "the status after the crash"
nothing_installed "a crash after the download"
unset NP_FAULT_PLAN
: > "$NPT_HTTPD/requests"
npt_fetch "$containers" test
npt_rc 0 "fetch-containers after the crash"
npt_eq "$(sha256sum < "$containers/pyp.sif" | cut -d ' ' -f 1)" "$sum" "the container after the crash"
npt_eq "$(npt_status_state "$containers")" verified "the status after the crash"
npt_httpd_requests /pyp.sif | grep -q "status=20[06] sent=[1-9]" && npt_fail "the container was downloaded again after the crash: $(npt_httpd_requests /pyp.sif | tr '\n' ';')"
# The lock of the killed process was reclaimed, not reported as busy.
npt_out_lacks "Another compute container download is in progress"

# ---- a download that is running is not started twice --------------------------------------
rm -rf "$containers"
npt_httpd_faults "1 /pyp.sif slow 20000"
PYP_MIRROR=$NPT_HTTPD_URL "$NPT_CLI" --color=never fetch-containers --containers "$containers" --version test > "$NPT_W/slow.out" 2>&1 &
slow=$!
for _ in $(seq 1 50); do
	[ -d "$containers/.fetch.lock.d" ] && break
	sleep 0.1
done
[ -d "$containers/.fetch.lock.d" ] || npt_fail "the slow download did not take the lock: $(cat "$NPT_W/slow.out")"
npt_fetch "$containers" test
npt_rc 8 "a second fetch-containers while one runs"
npt_out_has "Another compute container download is in progress"
kill "$slow" 2> /dev/null || true
wait "$slow" 2> /dev/null || true
npt_httpd_faults

npt_kill_world
npt_done
