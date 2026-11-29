#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=480
# The pyp container takes hours to build, and pyp's own code does not need it: every release ships
# that code beside the image, as pyp-code.tar.gz made from the pyp checkout's commit. With
# --pyp auto a release builds the image only when something it is built from changed since its
# last build, and says which. A commit to pyp's code builds nothing and still publishes the new
# code. An image that did not change is linked from the build before instead of copied. An image
# that nothing vouches for is never published as current: one with no record, or one that was
# replaced outside the release, is built again. --pyp reuse accepts the image there is.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/release.sh"
npt_test
npt_release_world

# ---- what a pyp build needs: a remote to pull from, build.sh, the compiler, sudo -------------
git clone --quiet --bare "$REL_PYP" "$NPT_W/pyp-origin.git"
git -C "$REL_PYP" remote add origin "$NPT_W/pyp-origin.git"
git -C "$REL_PYP" fetch --quiet origin
git -C "$REL_PYP" branch --quiet --set-upstream-to="origin/$(git -C "$REL_PYP" rev-parse --abbrev-ref HEAD)"

# The checkouts the definition file clones beside pyp. cryoluge is left out: not every tree has it.
for name in csp2 mojit; do
	mkdir -p "$NPT_W/$name"
	echo "$name source" > "$NPT_W/$name/source"
	git -C "$NPT_W/$name" init --quiet
	git -C "$NPT_W/$name" add -A
	git -C "$NPT_W/$name" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -m fixture
done

# build.sh and the definition file live in another directory, as in the real layout (the
# world put the stand-in bundle.sh there).
dev=$(dirname "$PYP_BUILD")
mkdir -p "$NPT_W/intel/compilers_and_libraries/linux/bin"
: > "$NPT_W/intel/compilers_and_libraries/linux/bin/compilervars.sh"
echo "Bootstrap: docker" > "$dev/pyp.def"
echo "# externals" > "$dev/externals.sh"
echo "# pixi environments" > "$dev/pixi-envs.sh"
builds=$NPT_W/pyp-builds
cat > "$dev/build.sh" <<'BUILD'
#!/bin/bash
# stand-in for apptainer/build.sh: one line per image built, and a new image
[ "$1" = --sif ] && [ $# -eq 2 ] || { echo "unexpected arguments: $*" >&2; exit 2; }
sif=$2
BUILD
cat >> "$dev/build.sh" <<BUILD
echo "image by=\$(id -un) intel=\${INTEL_ROOT:-unset}" >> "$builds"
[ ! -e "$NPT_W/build-fails" ] || { echo "the build failed" >&2; exit 1; }
printf 'NPT-IMAGE build %s\n' "\$(wc -l < "$builds")" > "\$sif"
BUILD
chmod +x "$dev/build.sh"
: > "$builds"
export INTEL_ROOT=$NPT_W/intel
echo nopasswd > "$NPT_MACHINE/sudo/policy.$(id -un)"
: > "$NPT_MACHINE/sudo/setenv"

built() { wc -l < "$builds" | tr -d ' '; }
sha() { sha256sum "$1" | cut -d ' ' -f 1; }
# The published code names the pyp checkout's commit and the published image.
code_is_current() { # what the release was
	npt_eq "$(cat "$REL_ROOT/test/pyp-code.tar.gz")" \
		"NPT-BUNDLE commit=$(git -C "$REL_PYP" rev-parse HEAD) image=$(sha "$REL_ROOT/test/pyp.sif")" \
		"the published code after $1"
}

mkdir -p "$REL_ROOT/test"
npt_release --convert
npt_rc 0 "converting the channel"

# ---- no record of the container there is: it is built ----------------------------------------
npt_release --from pyp --pyp auto
npt_rc 0 "the first release with --pyp auto"
npt_out_has "nothing records what"
npt_eq "$(built)" 1 "builds after the first release"
npt_eq "$(head -n 1 "$builds")" "image by=root intel=$NPT_W/intel" "how the build was run"
npt_exists "$SCRATCH_SIF.inputs"
npt_channel_is_whole
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE build 1" "the published container"
code_is_current "the first release"

# ---- nothing changed: the container is kept and linked, and sudo is not asked for -------------
first=$(npt_channel_build)
: > "$NPT_MACHINE/calls.log"
npt_release --from pyp --pyp auto
npt_rc 0 "a release with nothing changed"
npt_out_has "pyp: nothing it is built from changed"
npt_out_has "linked pyp.sif from $first"
npt_eq "$(built)" 1 "builds after a release with nothing changed"
npt_not_called sudo
npt_channel_is_whole
npt_eq "$(stat -c %i "$REL_ROOT/test/pyp.sif")" "$(stat -c %i "$REL_ROOT/.builds/$first/pyp.sif")" \
	"the image of the new build is the file of the one before"

# ---- a commit to pyp's code: nothing is built, and the new code is published ------------------
git clone --quiet "$NPT_W/pyp-origin.git" "$NPT_W/pyp-work"
echo "# changed" >> "$NPT_W/pyp-work/src/pyp_csp.sh"
git -C "$NPT_W/pyp-work" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to pyp"
git -C "$NPT_W/pyp-work" push --quiet origin HEAD
npt_release --from pyp --pyp auto
npt_rc 0 "a release after a commit to pyp's code"
npt_out_has "pyp: nothing it is built from changed"
npt_eq "$(built)" 1 "builds after a commit to pyp's code"
code_is_current "a commit to pyp's code"
grep -q "# changed" "$REL_ROOT/test/cli/pyp_csp.sh" || npt_fail "the release did not publish the pulled pyp_csp.sh"

# ---- each input of the image, changed in turn, makes the next release build it ----------------
expect_build() { # the input that changed, as the release names it
	local before
	before=$(built)
	npt_release --from pyp --pyp auto
	npt_rc 0 "a release after a change to $1"
	npt_out_has "changed since the last recorded build: $1"
	npt_eq "$(built)" "$(( before + 1 ))" "builds after a change to $1"
	code_is_current "a change to $1"
	before=$(built)
	npt_release --from pyp --pyp auto
	npt_rc 0 "the release after that"
	npt_eq "$(built)" "$before" "builds once the change to $1 was built"
}

# An edit to the definition file that is not committed anywhere.
echo "# an uncommitted edit" >> "$dev/pyp.def"
expect_build build

# An edit to a script the image runs.
echo "# another package" >> "$dev/externals.sh"
expect_build build

# A commit to a file the image copies from pyp's external/ folder.
mkdir -p "$NPT_W/pyp-work/external/tool"
echo "a program" > "$NPT_W/pyp-work/external/tool/run"
git -C "$NPT_W/pyp-work" add external
git -C "$NPT_W/pyp-work" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -m "a program in external"
git -C "$NPT_W/pyp-work" push --quiet origin HEAD
expect_build external

# A new commit in a checkout the definition file clones.
echo "more" >> "$NPT_W/csp2/source"
git -C "$NPT_W/csp2" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to csp2"
expect_build csp2

# ---- an image replaced outside the release is not trusted -------------------------------------
sleep 1
printf 'NPT-IMAGE built by hand\n' > "$SCRATCH_SIF"
before=$(built)
npt_release --from pyp --pyp auto
npt_rc 0 "a release after the container was replaced by hand"
npt_out_has "changed since the last recorded build: image"
npt_eq "$(built)" "$(( before + 1 ))" "builds after the container was replaced by hand"
code_is_current "the container was replaced by hand"

# ---- --pyp reuse accepts the image there is ---------------------------------------------------
sleep 1
printf 'NPT-IMAGE built by hand again\n' > "$SCRATCH_SIF"
echo "# another edit" >> "$dev/pyp.def"
n=$(built)
npt_release --from pyp --pyp reuse
npt_rc 0 "a release with --pyp reuse"
npt_eq "$(built)" "$n" "builds after --pyp reuse"
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE built by hand again" "the container published by --pyp reuse"
code_is_current "--pyp reuse"
npt_release --from pyp --pyp auto
npt_rc 0 "a release after --pyp reuse"
npt_out_has "pyp: nothing it is built from changed"
npt_eq "$(built)" "$n" "builds after --pyp reuse was recorded"

# ---- a build that fails publishes nothing, and the next release builds again ------------------
before=$(npt_channel_build)
echo "# an edit whose build fails" >> "$dev/pyp.def"
: > "$NPT_W/build-fails"
n=$(built)
npt_release --from pyp --pyp auto
npt_rc_not 0 "a release whose pyp build fails"
npt_eq "$(built)" "$(( n + 1 ))" "the build that failed"
npt_eq "$(npt_channel_build)" "$before" "the channel after a failed pyp build"
rm "$NPT_W/build-fails"
n=$(built)
npt_release --from pyp --pyp auto
npt_rc 0 "the release after a failed pyp build"
npt_eq "$(built)" "$(( n + 1 ))" "builds after a failed build was repeated"
npt_channel_is_whole

# ---- without --pyp the image is always built, as before ---------------------------------------
n=$(built)
npt_release --from pyp
npt_rc 0 "a release without --pyp"
npt_eq "$(built)" "$(( n + 1 ))" "builds without --pyp"

npt_release --from pyp --pyp sometimes
npt_rc 1 "a --pyp mode that does not exist"
npt_out_has "unknown --pyp mode"

npt_done
