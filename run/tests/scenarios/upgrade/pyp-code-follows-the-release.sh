#!/usr/bin/env bash
# npt: tier=2 tags=upgrade timeout=240
# pyp's code ships beside the compute container, as pyp-code.tar.gz in the release. An upgrade
# unpacks it read-only into the containers directory and points the pyp-code link at it, which
# is what jobs bind over the container's code. A rollback to a release without code removes the
# link, so jobs run the code built into that release's container. Code made for another
# container is refused, and the code jobs bind is left as it was.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

# The code of release 2.0.0, made as pyp's apptainer/bundle.sh makes it.
make_code() { # commit, image sha256
	local work=$NPT_W/bundle
	rm -rf "$work"
	mkdir -p "$work/pyp-code/src/pyp" "$work/pyp-code/bin" "$work/pyp-code/config"
	printf 'print("pyp %s")\n' "$1" > "$work/pyp-code/src/pyp/__init__.py"
	printf '#!/bin/sh\necho pyp\n' > "$work/pyp-code/bin/pyp"
	chmod +x "$work/pyp-code/bin/pyp"
	ln -s ../src/pyp "$work/pyp-code/bin/run"
	printf 'parameters\n' > "$work/pyp-code/config/pyp_config.toml"
	printf 'version = "2.0.0"\n' > "$work/pyp-code/nextpyp.toml"
	printf 'format = 1\nversion = 2.0.0\ncommit = %s\nimage_sha256 = %s\n' "$1" "$2" > "$work/pyp-code/BUNDLE"
	tar -C "$work" -czf "$DIST/pyp-code.tar.gz" pyp-code
}
image=$(sha256sum < "$DIST/pyp.sif" | cut -d ' ' -f 1)
make_code first "$image"
npt_release_sign

# ---- the upgrade unpacks the code and points the link at it ----------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade to a release with code"
relid=$(basename "$(readlink "$INSTALL/current")")
npt_eq "$(readlink "$CONTAINERS/pyp-code")" "pyp-code-$relid" "the code link after the upgrade"
code=$CONTAINERS/pyp-code-$relid
for part in src bin config nextpyp.toml BUNDLE; do
	npt_exists "$code/$part"
done
grep -q "commit = first" "$code/BUNDLE" || npt_fail "the unpacked code is not the release's"
npt_eq "$(readlink "$code/bin/run")" ../src/pyp "a link inside the code"
npt_eq "$(stat -c %a "$code/src/pyp")" 555 "a folder of the unpacked code"
npt_eq "$(stat -c %a "$code/src/pyp/__init__.py")" 444 "a file of the unpacked code"
npt_eq "$(stat -c %a "$code/bin/pyp")" 555 "a program of the unpacked code"
ls -d "$CONTAINERS"/.pyp-code-* > /dev/null 2>&1 && npt_fail "an unpack left its folder behind"

# ---- a switch made by a program from before code shipped is repaired ---------------------------
# That program moved current and pyp.sif but made no code link. Running the upgrade again, with
# nothing left to switch, puts the code in place.
chmod -R u+w "$code"
rm -rf "$code" "$CONTAINERS/pyp-code"
npt_core upgrade 2.0.0
npt_rc 0 "upgrade to the release already installed"
npt_out_has "nothing to do"
npt_eq "$(readlink "$CONTAINERS/pyp-code")" "pyp-code-$relid" "the code link after the repeated upgrade"
npt_exists "$code/BUNDLE"

# ---- a rollback to a release without code removes the link -----------------------------------
npt_core rollback
npt_rc 0 "rollback to a release without code"
[ -L "$CONTAINERS/pyp-code" ] && npt_fail "the code link is still there after a rollback to a release without code"
npt_exists "$code/BUNDLE"

# ---- upgrading again puts it back, without unpacking again -----------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade again after the rollback"
npt_eq "$(readlink "$CONTAINERS/pyp-code")" "pyp-code-$relid" "the code link after upgrading again"

# ---- code made for another container is refused -------------------------------------------------
make_code second "$(printf 'another image' | sha256sum | cut -d ' ' -f 1)"
npt_release_sign
npt_core upgrade 2.0.0
npt_rc_not 0 "an upgrade whose code was made for another container"
npt_out_has "was made for container"
npt_eq "$(readlink "$CONTAINERS/pyp-code")" "pyp-code-$relid" "the code link after the refused upgrade"
ls -d "$CONTAINERS"/.pyp-code-* > /dev/null 2>&1 && npt_fail "the refused unpack left its folder behind"

npt_done
