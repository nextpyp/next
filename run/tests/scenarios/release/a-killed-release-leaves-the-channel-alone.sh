#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=240
# A release that dies at any step (kill -9, a lost machine) leaves the channel serving the
# previous build, whole and signed, and the next release works without any cleaning up by
# hand. The same for the one-time conversion: after any interruption, --convert finishes it.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/release.sh"
npt_test
npt_release_world

# ---- the conversion, interrupted at each of its steps ---------------------------------------
mkdir -p "$REL_ROOT/test/docs"
echo "old installer" > "$REL_ROOT/test/install"
echo "<html>docs</html>" > "$REL_ROOT/test/docs/index.html"

RELEASE_STOP_AT=convert-marked npt_release --convert
npt_rc 137 "a conversion killed before it moved anything"
npt_eq "$(cat "$REL_ROOT/test/install")" "old installer" "the channel after a conversion killed early"
[ ! -L "$REL_ROOT/test" ] || npt_fail "the channel is a link although the conversion had moved nothing"

RELEASE_STOP_AT=convert-moved npt_release --convert
npt_rc 137 "a conversion killed between its two renames"
# This is the one instant in which the channel does not exist. The next --convert ends it.
npt_absent "$REL_ROOT/test"
npt_release --from publish
npt_rc 1 "a release while a conversion is half done"
npt_release --convert
npt_rc 0 "finishing the conversion"
npt_out_has "finishing an interrupted conversion"
npt_eq "$(cat "$REL_ROOT/test/install")" "old installer" "the channel after the finished conversion"
npt_eq "$(cat "$REL_ROOT/test/docs/index.html")" "<html>docs</html>" "the documentation after the finished conversion"

# ---- a first good release to stand on --------------------------------------------------------
npt_release
npt_rc 0 "the first release"
npt_channel_is_whole
good=$(npt_channel_build)

# ---- a release killed at each step before the switch ----------------------------------------
for step in staged signed before-switch; do
	echo "# change for $step" >> "$REL_NEXT/run/nextpyp"
	RELEASE_STOP_AT=$step npt_release
	npt_rc 137 "a release killed at '$step'"
	npt_eq "$(npt_channel_build)" "$good" "the channel after a release killed at '$step'"
	npt_channel_is_whole
	grep -q "change for $step" "$REL_ROOT/test/nextpyp" && npt_fail "files of the killed release ($step) are being served"
done

# Killed after signing: the stages that remain can be run on the staged build.
npt_release --from check
npt_rc 0 "check and expose after a release killed before the switch"
npt_channel_is_whole
[ "$(npt_channel_build)" != "$good" ] || npt_fail "the staged build was not exposed"
grep -q "change for before-switch" "$REL_ROOT/test/nextpyp" || npt_fail "the exposed build is not the staged one"
good=$(npt_channel_build)

# ---- killed right after the switch: the new build is served, complete -----------------------
echo "# change for switched" >> "$REL_NEXT/run/nextpyp"
RELEASE_STOP_AT=switched npt_release
npt_rc 137 "a release killed right after the switch"
npt_channel_is_whole
grep -q "change for switched" "$REL_ROOT/test/nextpyp" || npt_fail "the channel does not serve the new build after the switch"

# ---- and the next release needs no help ------------------------------------------------------
echo "# after all that" >> "$REL_NEXT/run/nextpyp"
npt_release
npt_rc 0 "a release after all the killed ones"
npt_channel_is_whole
grep -q "after all that" "$REL_ROOT/test/nextpyp" || npt_fail "the last release is not served"
# Nothing of the killed releases is left: the published build, the ones kept, the old directory.
left=$(find "$REL_ROOT/.builds" -maxdepth 1 -type d -name 'test@*' | wc -l)
[ "$left" -le 4 ] || npt_fail "$left builds are left in .builds: $(cd "$REL_ROOT/.builds" && printf '%s ' *)"
[ "$(npt_count "$REL_ROOT"/.test.link.*)" = 0 ] || npt_fail "a half-made link was left in the release root"

npt_kill_world
npt_done
