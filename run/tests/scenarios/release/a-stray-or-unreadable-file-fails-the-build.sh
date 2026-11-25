#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=240
# The manifest is the release's own file table. A source that cannot be read, a file that is
# missing from the staged build, a file nobody listed, or a file changed after it was signed
# or checked each stop the release before the channel is touched. (E2)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/release.sh"
npt_test
npt_release_world
[ "$(/usr/bin/id -u)" != 0 ] || npt_skip "root can read any file, so an unreadable source cannot be made"

npt_release
npt_rc 0 "a first good release"
good=$(npt_channel_build)

unchanged() { # what was tried
	npt_eq "$(npt_channel_build)" "$good" "the channel after $1"
	npt_channel_is_whole
}
staged() {
	sed -n 1p "$REL_ROOT/.builds/test.pending"
}

# ---- a source file that cannot be read -------------------------------------------------------
chmod 000 "$REL_NEXT/run/host-processor"
npt_release
npt_rc 1 "a release with an unreadable source file"
npt_out_has "cannot read"
unchanged "a release with an unreadable source"
npt_eq "$(staged)" "" "the staged build after a failed publish"
npt_eq "$(find "$REL_ROOT/.builds" -maxdepth 1 -type d -name 'test@*' | wc -l)" 1 "builds left after a failed publish"
chmod 644 "$REL_NEXT/run/host-processor"

# ---- a file nobody listed appears in the staged build ---------------------------------------
# Stage and sign a build, and stop there: the channel is not switched.
stage_only() {
	RELEASE_STOP_AT=signed npt_release --from publish
	npt_rc 137 "staging and signing a build, then stopping"
	build=$(staged)
	[ -n "$build" ] || npt_fail "no staged build was recorded"
}

stage_only
echo "left here by hand" > "$REL_ROOT/.builds/$build/nextPYP_04.sif"
npt_release --from sign
npt_rc 1 "signing a staged build that holds a stray file"
npt_out_has "not in the file list: nextPYP_04.sif"
unchanged "a stray in the staged build"
rm "$REL_ROOT/.builds/$build/nextPYP_04.sif"

# ---- a listed file is gone -------------------------------------------------------------------
rm "$REL_ROOT/.builds/$build/uninstall"
npt_release --from sign
npt_rc 1 "signing a staged build with a listed file missing"
npt_out_has "missing or not a regular file: uninstall"
unchanged "a missing file in the staged build"

# ---- a file changes after it was signed ------------------------------------------------------
stage_only
echo "tampered" >> "$REL_ROOT/.builds/$build/nextpyp"
npt_release --from check
npt_rc 1 "checking a staged build changed after signing"
npt_out_has "checksum mismatch for nextpyp"
unchanged "a file changed after signing"

# ---- the manifest changes after it was signed -----------------------------------------------
stage_only
sed -i 's/^\([0-9a-f]\)/0\1/; s/^0\(.\{64\}\).$/\1/' "$REL_ROOT/.builds/$build/SHA256SUMS"
npt_release --from check
npt_rc 1 "checking a staged build whose manifest was edited"
unchanged "an edited manifest"

# ---- a build that was signed again after its check is not exposed ---------------------------
stage_only
RELEASE_STOP_AT=before-switch npt_release --from check
npt_rc 137 "checking a staged build, then stopping before the switch"
echo "# late edit" >> "$REL_ROOT/.builds/$build/install-rprox"
(cd "$REL_ROOT/.builds/$build" && sed 's/^[^ ]*  *//' SHA256SUMS | xargs sha256sum > SHA256SUMS.edited && mv SHA256SUMS.edited SHA256SUMS)
npt_release --from expose
npt_rc 1 "exposing a build changed after its check"
npt_out_has "after it was checked"
unchanged "a build changed after its check"

# ---- a build that was never checked is not exposed ------------------------------------------
stage_only
npt_release --from expose
npt_rc 1 "exposing a build that was never checked"
npt_out_has "after it was checked"
unchanged "an unchecked build"

# ---- without a keyring nothing is signed ----------------------------------------------------
mv "$REL_ROOT/nextpyp-archive-keyring.gpg" "$NPT_W/keyring.away"
npt_release
npt_rc 5 "a release with no published keyring"
npt_out_has "no published keyring"
npt_absent "$REL_ROOT/nextpyp-archive-keyring.gpg"
mv "$NPT_W/keyring.away" "$REL_ROOT/nextpyp-archive-keyring.gpg"
unchanged "a release with no keyring"

# ---- a numbered release whose program was built for another version ---------------------------
printf '#!/bin/sh\necho "nextpyp 1.2.2"\n' > "$REL_NEXT/build/cli/nextpyp"
npt_release --from publish --version 1.2.3
npt_rc 1 "a numbered release with a program built for another version"
npt_out_has 'its nextpyp program reports "nextpyp 1.2.2"'
npt_out_has "nextpyp.toml"
unchanged "a release whose program reports another version"
# A channel name is not a version: the same program is fine in a rolling build (the next one).

# ---- and a clean release still goes through -------------------------------------------------
npt_release
npt_rc 0 "a clean release after all the refused ones"
npt_channel_is_whole
[ "$(npt_channel_build)" != "$good" ] || npt_fail "the clean release was not exposed"

npt_kill_world
npt_done
