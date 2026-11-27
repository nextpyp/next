#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=480
# The pyp container takes hours to build. With --pyp auto a release builds it only when
# something it is built from changed since the last build, and says which. A container that
# nothing vouches for is never published as current: one with no record, or one that was
# replaced outside the release, is built again. --pyp reuse accepts the container there is.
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

# build.sh and the definition file live in another directory, as in the real layout.
dev=$NPT_W/pypdev/apptainer
mkdir -p "$dev" "$NPT_W/intel/compilers_and_libraries/linux/bin"
: > "$NPT_W/intel/compilers_and_libraries/linux/bin/compilervars.sh"
echo "Bootstrap: docker" > "$dev/pyp.def"
builds=$NPT_W/pyp-builds
cat > "$dev/build.sh" <<BUILD
#!/bin/bash
# stand-in for apptainer/build.sh: one line per build, and a new image
echo "by=\$(id -un) intel=\${INTEL_ROOT:-unset}" >> "$builds"
[ ! -e "$NPT_W/build-fails" ] || { echo "the build failed" >&2; exit 1; }
printf 'NPT-IMAGE compute build %s\n' "\$(wc -l < "$builds")" > "$SCRATCH_SIF"
BUILD
chmod +x "$dev/build.sh"
: > "$builds"
export PYP_BUILD=$dev/build.sh INTEL_ROOT=$NPT_W/intel
echo nopasswd > "$NPT_MACHINE/sudo/policy.$(id -un)"
: > "$NPT_MACHINE/sudo/setenv"

built() { wc -l < "$builds" | tr -d ' '; }

mkdir -p "$REL_ROOT/test"
npt_release --convert
npt_rc 0 "converting the channel"

# ---- no record of the container there is: it is built ----------------------------------------
npt_release --from pyp --pyp auto
npt_rc 0 "the first release with --pyp auto"
npt_out_has "nothing records what"
npt_eq "$(built)" 1 "builds after the first release"
npt_eq "$(cat "$builds")" "by=root intel=$NPT_W/intel" "how the build was run"
npt_exists "$SCRATCH_SIF.inputs"
npt_channel_is_whole
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE compute build 1" "the published container"

# ---- nothing changed: the container is kept, and sudo is not asked for ------------------------
: > "$NPT_MACHINE/calls.log"
npt_release --from pyp --pyp auto
npt_rc 0 "a release with nothing changed"
npt_out_has "nothing it is built from changed"
npt_eq "$(built)" 1 "builds after a release with nothing changed"
npt_not_called sudo
npt_channel_is_whole

# ---- each input, changed in turn, makes the next release build --------------------------------
n=1
expect_build() { # the input that changed, as the release names it
	npt_release --from pyp --pyp auto
	npt_rc 0 "a release after a change to $1"
	n=$((n + 1))
	npt_out_has "changed since the last recorded build: $1"
	npt_eq "$(built)" "$n" "builds after a change to $1"
	npt_release --from pyp --pyp auto
	npt_rc 0 "the release after that"
	npt_eq "$(built)" "$n" "builds once the change to $1 was built"
}

# A commit pushed to the pyp repository: the release pulls it.
git clone --quiet "$NPT_W/pyp-origin.git" "$NPT_W/pyp-work"
echo "# changed" >> "$NPT_W/pyp-work/src/pyp_csp.sh"
git -C "$NPT_W/pyp-work" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to pyp"
git -C "$NPT_W/pyp-work" push --quiet origin HEAD
expect_build pyp
grep -q "# changed" "$REL_ROOT/test/cli/pyp_csp.sh" || npt_fail "the release did not publish the pulled pyp_csp.sh"

# An edit to the definition file that is not committed anywhere.
echo "# an uncommitted edit" >> "$dev/pyp.def"
expect_build build

# A new commit in a checkout the definition file clones.
echo "more" >> "$NPT_W/csp2/source"
git -C "$NPT_W/csp2" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to csp2"
expect_build csp2

# ---- a container replaced outside the release is not trusted ----------------------------------
sleep 1
printf 'NPT-IMAGE compute built by hand\n' > "$SCRATCH_SIF"
npt_release --from pyp --pyp auto
npt_rc 0 "a release after the container was replaced by hand"
n=$((n + 1))
npt_out_has "changed since the last recorded build: image"
npt_eq "$(built)" "$n" "builds after the container was replaced by hand"

# ---- --pyp reuse accepts the container there is ------------------------------------------------
sleep 1
printf 'NPT-IMAGE compute built by hand again\n' > "$SCRATCH_SIF"
echo "# another edit" >> "$dev/pyp.def"
npt_release --from pyp --pyp reuse
npt_rc 0 "a release with --pyp reuse"
npt_eq "$(built)" "$n" "builds after --pyp reuse"
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE compute built by hand again" "the container published by --pyp reuse"
npt_release --from pyp --pyp auto
npt_rc 0 "a release after --pyp reuse"
npt_out_has "nothing it is built from changed"
npt_eq "$(built)" "$n" "builds after --pyp reuse was recorded"

# ---- a build that fails publishes nothing, and the next release builds again ------------------
before=$(npt_channel_build)
echo "# an edit whose build fails" >> "$dev/pyp.def"
: > "$NPT_W/build-fails"
npt_release --from pyp --pyp auto
npt_rc_not 0 "a release whose pyp build fails"
n=$((n + 1))
npt_eq "$(npt_channel_build)" "$before" "the channel after a failed pyp build"
rm "$NPT_W/build-fails"
npt_release --from pyp --pyp auto
npt_rc 0 "the release after a failed pyp build"
n=$((n + 1))
npt_eq "$(built)" "$n" "builds after a failed build was repeated"
npt_channel_is_whole

# ---- without --pyp the container is always built, as before -----------------------------------
npt_release --from pyp
npt_rc 0 "a release without --pyp"
n=$((n + 1))
npt_eq "$(built)" "$n" "builds without --pyp"

npt_release --from pyp --pyp sometimes
npt_rc 1 "a --pyp mode that does not exist"
npt_out_has "unknown --pyp mode"

npt_done
