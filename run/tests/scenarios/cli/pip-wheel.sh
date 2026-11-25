#!/usr/bin/env bash
# npt: tier=2 tags=cli,wheel needs=cli timeout=300
# The wheel of the command-line tools (nextpyp-cli), built from a release: real executables that pip puts on
# PATH, each one the file the release's manifest lists, and pyp-setup, which fetches the
# compute container checked against the signed manifest and against the hash the wheel was
# built with. A rolling build gets no wheel.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
wheels=$NPT_W/wheels

# ---- building ------------------------------------------------------------------------------------
npt_run -- sh "$NPT_REPO/scripts/build-wheel.sh" "$DIST" test "$wheels"
npt_rc 2 "a wheel for a rolling build"
npt_out_has "not a numbered version"
npt_run -- sh "$NPT_REPO/scripts/build-wheel.sh" "$DIST" 2.0.0 "$wheels"
npt_rc 0 "build-wheel"
wheel=$wheels/nextpyp_cli-2.0.0-py3-none-manylinux2014_x86_64.whl
npt_exists "$wheel"
# The archive is what it says: every file matches RECORD, and the commands are executable.
"$NPT_PYTHON" -I - "$wheel" << 'PYEOF' || npt_fail "the wheel is not well-formed"
import base64, hashlib, sys, zipfile
z = zipfile.ZipFile(sys.argv[1])
names = set(z.namelist())
record = [l.split(",") for l in z.read("nextpyp_cli-2.0.0.dist-info/RECORD").decode().splitlines()]
assert {r[0] for r in record} == names, names ^ {r[0] for r in record}
for path, digest, size in record:
    if not digest:
        continue
    blob = z.read(path)
    want = "sha256=" + base64.urlsafe_b64encode(hashlib.sha256(blob).digest()).rstrip(b"=").decode()
    assert digest == want and int(size) == len(blob), path
for command in ("pyp", "psp", "csp", "rlp", "nextpyp", "pyp-setup"):
    info = z.getinfo("nextpyp_cli-2.0.0.data/scripts/" + command)
    assert (info.external_attr >> 16) & 0o111, command + " is not executable"
assert b"Tag: py3-none-manylinux2014_x86_64" in z.read("nextpyp_cli-2.0.0.dist-info/WHEEL")
assert b"\nName: nextpyp-cli\n" in z.read("nextpyp_cli-2.0.0.dist-info/METADATA")
PYEOF

# A release whose file was changed after signing gives no wheel.
cp "$DIST/cli/launcher" "$NPT_W/launcher.good"
echo "# changed" >> "$DIST/cli/launcher"
npt_run -- sh "$NPT_REPO/scripts/build-wheel.sh" "$DIST" 2.0.0 "$NPT_W/other"
[ "$NPT_RC" != 0 ] || npt_fail "a wheel was built from a release with a changed file"
npt_out_has "does not match the release's SHA256SUMS"
cp "$NPT_W/launcher.good" "$DIST/cli/launcher"

# ---- installing with pip -----------------------------------------------------------------------------
venv=$NPT_W/venv
if ! "$NPT_PYTHON" -I -m venv "$venv" > "$NPT_W/venv.log" 2>&1 || [ ! -x "$venv/bin/pip" ]; then
	npt_skip "this machine cannot make a Python virtual environment with pip"
fi
npt_run --timeout 120 -- "$venv/bin/pip" install --quiet --no-index --no-deps --disable-pip-version-check "$wheel"
npt_rc 0 "pip install of the wheel"
npt_run -- "$venv/bin/psp" hello
npt_rc 0 "a command that pip installed"
npt_out_has "launcher 2.0.0: psp hello"
npt_run -- "$venv/bin/csp" one two
npt_out_has "pyp_csp 2.0.0: one two"
cmp -s "$venv/bin/nextpyp" "$DIST/lib/nextpyp-core" || npt_fail "the nextpyp program pip installed is not the release's"

# ---- the container ---------------------------------------------------------------------------------------
CLI=$(npt_permanent_dir pip-cli)
HOME=$NPT_W/home PYP_INSTALL_DIR=$CLI npt_run --timeout 120 -- "$venv/bin/pyp-setup"
npt_rc 0 "pyp-setup"
npt_out_has "PYP 2.0.0 is ready."
npt_out_has "export PYP_CONFIG=$CLI/config.toml"
cmp -s "$CLI/pyp.sif" "$DIST/pyp.sif" || npt_fail "the compute container is not the release's"
npt_eq "$(readlink "$CLI/containers/pyp.sif")" "$(npt_container_two)" "the container, under its verified name"
grep -qx "container = '$CLI/pyp.sif'" "$CLI/config.toml" || npt_fail "config.toml does not name the container"
npt_absent "$CLI/releases"

# The release is republished with another container: this wheel's version of it is gone, and
# pyp-setup says so; it does not install the other one.
npt_image "$DIST/pyp.sif" compute-2.0.0b
npt_release_sign
other=$(npt_permanent_dir pip-cli-other)
HOME=$NPT_W/home PYP_INSTALL_DIR=$other npt_run --timeout 120 -- "$venv/bin/pyp-setup"
npt_rc 4 "pyp-setup when the release no longer has this wheel's container"
npt_out_has "was republished"
npt_absent "$other/pyp.sif"

npt_kill_world
npt_done
