#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=240
# A release stages a complete build beside the channel, signs and checks it there, and then
# switches the channel to it. The channel never holds a mix of two builds, strays do not get
# into the manifest, the previous build is kept, and the switch can be undone. (E1, E2)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/release.sh"
npt_test
npt_release_world

# ---- a channel in the old form: a plain directory, with strays and the documentation ---------
old=$REL_ROOT/test
mkdir -p "$old/cli" "$old/docs" "$old/.staging"
echo "old installer" > "$old/install"
echo "a container somebody copied here by hand" > "$old/nextPYP_04.sif"
echo "<html>docs</html>" > "$old/docs/index.html"
echo "old launcher" > "$old/cli/launcher"

npt_release
npt_rc 1 "a release into a channel that is still a plain directory"
npt_out_has "--convert"
{ [ -d "$old" ] && [ ! -L "$old" ]; } || npt_fail "the refused release changed the channel"
npt_eq "$(cat "$old/install")" "old installer" "the channel after a refused release"

npt_release --convert
npt_rc 0 "converting the channel"
[ -L "$old" ] || npt_fail "the channel is not a link after --convert"
npt_eq "$(cat "$old/install")" "old installer" "the channel right after conversion"
npt_eq "$(cat "$old/nextPYP_04.sif")" "a container somebody copied here by hand" "a stray in the converted channel"
npt_eq "$(cat "$old/docs/index.html")" "<html>docs</html>" "the documentation after conversion"
npt_exists "$REL_ROOT/.docs/test/index.html"
converted=$(npt_channel_build)
npt_release --convert
npt_rc 0 "converting twice"
npt_out_has "already a link"

# ---- the first release -------------------------------------------------------------------------
npt_release --from publish --version 1.2.3
npt_rc 0 "the first release"
npt_channel_is_whole
first=$(npt_channel_build)
case "$first" in
	test@*) ;;
	*) npt_fail "the channel points at [$first], not at a build of this channel" ;;
esac
npt_eq "$(sed -n 2p "$REL_ROOT/test/install")" 'version="1.2.3"' "the stamped installer"
npt_absent "$REL_ROOT/test/nextPYP_04.sif"
grep -q "nextPYP_04" "$REL_ROOT/test/SHA256SUMS" && npt_fail "a stray file reached the manifest"
grep -q "  cli/launcher$" "$REL_ROOT/test/SHA256SUMS" || npt_fail "cli/launcher is not in the manifest"
npt_eq "$(cat "$REL_ROOT/test/cli/launcher")" "launcher binary" "the launcher that was built"
npt_eq "$(cat "$REL_ROOT/test/docs/index.html")" "<html>docs</html>" "the documentation after a release"
npt_eq "$(stat -c %a "$REL_ROOT/test/install")" 644 "mode of a published script"
npt_exists "$REL_ROOT/.builds/$converted"

# The hash to publish on the documentation site is that of the stamped file.
npt_run -- sh "$REL_SCRIPTS/release-installer-hash.sh" "$REL_ROOT/test"
npt_rc 0 "hashing the published installer"
npt_eq "$(cut -d ' ' -f 1 "$NPT_OUT")" "$(sha256sum < "$REL_ROOT/test/install" | cut -d ' ' -f 1)" "the published installer's hash"

# ---- a numbered version does not change silently ---------------------------------------------
echo "# a fix slipped in" >> "$REL_NEXT/run/nextpyp"
npt_release --from publish --version 1.2.3
npt_rc 1 "publishing the same numbered version again"
npt_out_has "already published"
npt_eq "$(npt_channel_build)" "$first" "the channel after the refused republish"
npt_release --from publish --version 1.2.3 --republish
npt_rc 0 "publishing the same numbered version with --republish"
second=$(npt_channel_build)
[ "$second" != "$first" ] || npt_fail "the republish did not make a new build"
npt_channel_is_whole
grep -q "a fix slipped in" "$REL_ROOT/test/nextpyp" || npt_fail "the new build does not hold the new file"
grep -q "a fix slipped in" "$REL_ROOT/.builds/$first/nextpyp" && npt_fail "the previous build was changed"

# ---- going back, and forward again -------------------------------------------------------------
npt_release --rollback
npt_rc 0 "rollback"
npt_eq "$(npt_channel_build)" "$first" "the channel after rollback"
npt_channel_is_whole

# ---- a rolling channel publishes freely, and old builds go ------------------------------------
export RELEASE_KEEP=2
npt_release --from publish --version test
npt_rc 0 "a rolling release"
third=$(npt_channel_build)
npt_release --from publish --version test
npt_rc 0 "a second rolling release"
fourth=$(npt_channel_build)
npt_channel_is_whole
npt_exists "$REL_ROOT/.builds/$third"
npt_absent "$REL_ROOT/.builds/$first"
npt_absent "$REL_ROOT/.builds/$first.files"
npt_absent "$REL_ROOT/.builds/$second"
npt_exists "$REL_ROOT/.builds/$converted"
npt_eq "$(find "$REL_ROOT/.builds" -maxdepth 1 -type d -name 'test@*' | wc -l)" 3 "builds kept: published, previous, converted"
[ "$fourth" != "$third" ] || npt_fail "two releases share one build"

# ---- stages can be run one at a time ---------------------------------------------------------
npt_release --from publish --version test
fifth_before=$(npt_channel_build)
npt_release --from expose
npt_rc 0 "expose with nothing staged"
npt_out_has "no staged build to expose"
npt_eq "$(npt_channel_build)" "$fifth_before" "the channel after an empty expose"

npt_kill_world
npt_done
