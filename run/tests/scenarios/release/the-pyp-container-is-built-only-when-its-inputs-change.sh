#!/usr/bin/env bash
# npt: tier=2 tags=release timeout=480
# The pyp container takes hours to build. It is built in two images: a base, the slow part, and
# pyp's code on top of it. With --pyp auto a release builds each only when something it is built
# from changed since its last build, and says which. A change to pyp's code builds only the pyp
# image; a change to the base builds both. An image that nothing vouches for is never published
# as current: one with no record, or one that was replaced outside the release, is built again.
# --pyp reuse accepts the images there are.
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
echo "Bootstrap: localimage" > "$dev/pyp.def"
echo "Bootstrap: docker" > "$dev/pyp-base.def"
echo "# externals" > "$dev/externals.sh"
echo "# pixi environments" > "$dev/pixi-envs.sh"
builds=$NPT_W/pyp-builds
cat > "$dev/build.sh" <<'BUILD'
#!/bin/bash
# stand-in for apptainer/build.sh: one line per image built, and a new image
while [ $# -gt 1 ]; do
	case "$1" in
		--base-sif) base_sif=$2; shift 2 ;;
		--sif) sif=$2; shift 2 ;;
		*) echo "unexpected argument: $1" >&2; exit 2 ;;
	esac
done
stage=$1
BUILD
cat >> "$dev/build.sh" <<BUILD
echo "\$stage by=\$(id -un) intel=\${INTEL_ROOT:-unset}" >> "$builds"
[ ! -e "$NPT_W/build-fails" ] || { echo "the build failed" >&2; exit 1; }
case "\$stage" in
	base) out=\$base_sif ;;
	pyp) [ -s "\$base_sif" ] || { echo "no base image" >&2; exit 1; }; out=\$sif ;;
	*) echo "unexpected stage: \$stage" >&2; exit 2 ;;
esac
printf 'NPT-IMAGE %s build %s\n' "\$stage" "\$(wc -l < "$builds")" > "\$out"
BUILD
chmod +x "$dev/build.sh"
BASE_SIF=$(dirname "$SCRATCH_SIF")/pyp-base.sif
: > "$builds"
export PYP_BUILD=$dev/build.sh INTEL_ROOT=$NPT_W/intel
echo nopasswd > "$NPT_MACHINE/sudo/policy.$(id -un)"
: > "$NPT_MACHINE/sudo/setenv"

built() { wc -l < "$builds" | tr -d ' '; }
# The stages the builds since line $1 ran, in order, on one line.
stages_since() { tail -n +"$(( $1 + 1 ))" "$builds" | cut -d ' ' -f 1 | paste -sd ' ' -; }

mkdir -p "$REL_ROOT/test"
npt_release --convert
npt_rc 0 "converting the channel"

# ---- no record of the container there is: it is built ----------------------------------------
npt_release --from pyp --pyp auto
npt_rc 0 "the first release with --pyp auto"
npt_out_has "nothing records what"
npt_eq "$(stages_since 0)" "base pyp" "builds after the first release"
npt_eq "$(head -n 1 "$builds")" "base by=root intel=$NPT_W/intel" "how the build was run"
npt_exists "$SCRATCH_SIF.inputs"
npt_exists "$BASE_SIF.inputs"
npt_channel_is_whole
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE pyp build 2" "the published container"

# ---- nothing changed: the container is kept, and sudo is not asked for ------------------------
: > "$NPT_MACHINE/calls.log"
npt_release --from pyp --pyp auto
npt_rc 0 "a release with nothing changed"
npt_out_has "pyp base: nothing it is built from changed"
npt_out_has "pyp: nothing it is built from changed"
npt_eq "$(built)" 2 "builds after a release with nothing changed"
npt_not_called sudo
npt_channel_is_whole

# ---- each input, changed in turn, makes the next release build what it is part of -------------
expect_build() { # the input that changed, as the release names it; the stages it builds
	local before
	before=$(built)
	npt_release --from pyp --pyp auto
	npt_rc 0 "a release after a change to $1"
	npt_out_has "changed since the last recorded build: $1"
	npt_eq "$(stages_since "$before")" "$2" "builds after a change to $1"
	before=$(built)
	npt_release --from pyp --pyp auto
	npt_rc 0 "the release after that"
	npt_eq "$(built)" "$before" "builds once the change to $1 was built"
}

# A commit pushed to the pyp repository: the release pulls it.
git clone --quiet "$NPT_W/pyp-origin.git" "$NPT_W/pyp-work"
echo "# changed" >> "$NPT_W/pyp-work/src/pyp_csp.sh"
git -C "$NPT_W/pyp-work" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to pyp"
git -C "$NPT_W/pyp-work" push --quiet origin HEAD
expect_build pyp "pyp"
grep -q "# changed" "$REL_ROOT/test/cli/pyp_csp.sh" || npt_fail "the release did not publish the pulled pyp_csp.sh"

# An edit to the definition file of the pyp image that is not committed anywhere.
echo "# an uncommitted edit" >> "$dev/pyp.def"
expect_build build "pyp"

# An edit to a script of the base: the base is built, and the pyp image on the new base.
echo "# another package" >> "$dev/externals.sh"
expect_build base "base pyp"

# A commit to a file the base copies from pyp's external/ folder.
mkdir -p "$NPT_W/pyp-work/external/tool"
echo "a program" > "$NPT_W/pyp-work/external/tool/run"
git -C "$NPT_W/pyp-work" add external
git -C "$NPT_W/pyp-work" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -m "a program in external"
git -C "$NPT_W/pyp-work" push --quiet origin HEAD
expect_build external "base pyp"

# A new commit in a checkout the definition file clones.
echo "more" >> "$NPT_W/csp2/source"
git -C "$NPT_W/csp2" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -am "a change to csp2"
expect_build csp2 "pyp"

# ---- an image replaced outside the release is not trusted -------------------------------------
sleep 1
printf 'NPT-IMAGE pyp built by hand\n' > "$SCRATCH_SIF"
before=$(built)
npt_release --from pyp --pyp auto
npt_rc 0 "a release after the container was replaced by hand"
npt_out_has "changed since the last recorded build: image"
npt_eq "$(stages_since "$before")" "pyp" "builds after the container was replaced by hand"

sleep 1
printf 'NPT-IMAGE base built by hand\n' > "$BASE_SIF"
before=$(built)
npt_release --from pyp --pyp auto
npt_rc 0 "a release after the base was replaced by hand"
npt_out_has "pyp base: building the base image: changed since the last recorded build: image"
npt_eq "$(stages_since "$before")" "base pyp" "builds after the base was replaced by hand"

# ---- --pyp reuse accepts the images there are -------------------------------------------------
sleep 1
printf 'NPT-IMAGE pyp built by hand again\n' > "$SCRATCH_SIF"
printf 'NPT-IMAGE base built by hand again\n' > "$BASE_SIF"
echo "# another edit" >> "$dev/pyp.def"
echo "# another edit" >> "$dev/pixi-envs.sh"
n=$(built)
npt_release --from pyp --pyp reuse
npt_rc 0 "a release with --pyp reuse"
npt_eq "$(built)" "$n" "builds after --pyp reuse"
npt_eq "$(cat "$REL_ROOT/test/pyp.sif")" "NPT-IMAGE pyp built by hand again" "the container published by --pyp reuse"
npt_release --from pyp --pyp auto
npt_rc 0 "a release after --pyp reuse"
npt_out_has "pyp base: nothing it is built from changed"
npt_out_has "pyp: nothing it is built from changed"
npt_eq "$(built)" "$n" "builds after --pyp reuse was recorded"

# ---- a build that fails publishes nothing, and the next release builds again ------------------
before=$(npt_channel_build)
echo "# an edit whose build fails" >> "$dev/pyp.def"
: > "$NPT_W/build-fails"
n=$(built)
npt_release --from pyp --pyp auto
npt_rc_not 0 "a release whose pyp build fails"
npt_eq "$(stages_since "$n")" "pyp" "the build that failed"
npt_eq "$(npt_channel_build)" "$before" "the channel after a failed pyp build"
rm "$NPT_W/build-fails"
n=$(built)
npt_release --from pyp --pyp auto
npt_rc 0 "the release after a failed pyp build"
npt_eq "$(stages_since "$n")" "pyp" "builds after a failed build was repeated"
npt_channel_is_whole

# ---- without --pyp both images are always built, as before ------------------------------------
n=$(built)
npt_release --from pyp
npt_rc 0 "a release without --pyp"
npt_eq "$(stages_since "$n")" "base pyp" "builds without --pyp"

npt_release --from pyp --pyp sometimes
npt_rc 1 "a --pyp mode that does not exist"
npt_out_has "unknown --pyp mode"

npt_done
