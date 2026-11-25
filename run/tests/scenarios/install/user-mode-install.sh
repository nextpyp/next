#!/usr/bin/env bash
# npt: tier=2 tags=install needs=cli timeout=300
# A first install without root, through ./install as a person downloads it: the bootstrap
# finds the program of the release, checks it against the hash stamped into the bootstrap, and
# the program does the rest. Everything stays inside the install directory; nothing asks for
# root; the release is verified and sealed under releases/ with `current` pointing at it.
# Running ./install again changes nothing. (C1, C4, D1, D5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world

# ---- looking changes nothing --------------------------------------------------------------
npt_installer --check
npt_rc 0 "./install --check"
npt_out_has "Preflight passed. Nothing was changed."
npt_installer --dry-run
npt_rc 0 "./install --dry-run"
npt_out_has "Nothing was changed."
[ -z "$(ls -A "$INSTALL")" ] || npt_fail "--check or --dry-run wrote into the install directory: $(ls -A "$INSTALL")"

# ---- the install ------------------------------------------------------------------------------
# --check asks sudo whether it would work; the install itself must not.
: > "$NPT_MACHINE/calls.log"
npt_installer --non-interactive
npt_rc 0 "./install"
npt_out_has "User-mode install"
npt_out_has "files verified."
npt_out_has "Finished installing nextPYP 2.0.0."
npt_out_has "nextPYP is not started for you."
release=$(readlink "$INSTALL/current")
case "$release" in
	releases/2.0.0-*) ;;
	*) npt_fail "current points at [$release]" ;;
esac
npt_exists "$INSTALL/$release/.sealed"
npt_eq "$(readlink "$INSTALL/nextPYP.sif")" current/nextPYP.sif "the website container link"
npt_eq "$(npt_installed version)" 2.0.0 "the recorded version"
npt_eq "$(npt_installed backend)" direct "the recorded backend"
npt_eq "$(npt_installed owner)" "$(/usr/bin/id -un)" "the recorded owner"
npt_eq "$(readlink "$INSTALL/config.toml")" "$INSTALL/sharedExec/config.toml" "the configuration link"
grep -q "^localDir = '$INSTALL/local'" "$INSTALL/sharedExec/config.toml" || npt_fail "config.toml does not name the local folder"
grep -q "^scratch = '$INSTALL/scratch'" "$INSTALL/sharedExec/config.toml" || npt_fail "config.toml does not name the scratch folder"
grep -q '^auth = "none"' "$INSTALL/sharedExec/config.toml" || npt_fail "config.toml has an unexpected auth"
for dir in local/db local/sock local/logs shared/batch shared/user-processors sharedExec/containers scratch workflows templates; do
	[ -d "$INSTALL/$dir" ] || npt_fail "$dir was not created"
done
npt_eq "$(stat -c %a "$INSTALL/local/sock")" 1777 "the mode of the socket folder"
npt_eq "$(stat -c %a "$INSTALL/local/logs")" 750 "the mode of the log folder"
grep -q "^PYP_LOCAL=$INSTALL/local$" "$INSTALL/install.env" || npt_fail "install.env does not name the local folder"
npt_eq "$(cat "$INSTALL/workflows/tutorial.toml")" "steps = 2" "a workflow of the release"
# The compute container: a command-line install waits for it.
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$(npt_container_two)" "the compute container link"
cmp -s "$CONTAINERS/pyp.sif" "$DIST/pyp.sif" || npt_fail "the compute container is not the release's"
# Nothing half-done is left, and what was made outside the release is on record.
npt_absent "$INSTALL/.np/intent"
npt_exists "$INSTALL/.np/created.list"
npt_absent "$INSTALL/releases/.incoming"
# Root was never asked for anything.
npt_not_called sudo
npt_not_called systemctl
[ -z "$(ls -A "$NPT_MACHINE/root/etc/systemd/system")" ] || npt_fail "a user-mode install wrote a system unit"
npt_absent "$NPT_MACHINE/root/usr/bin/nextpyp"
npt_absent "$NPT_MACHINE/root/opt/nextpyp"
# A transcript, with no escape codes in it.
transcript=$(npt_last "$INSTALL"/logs/install-*.log)
grep -q "Finished installing nextPYP 2.0.0" "$transcript" || npt_fail "the transcript does not hold the result"
if grep -q $'\x1b\|\r' "$transcript"; then
	npt_fail "the transcript holds escape codes"
fi

# ---- it runs -----------------------------------------------------------------------------------
npt_installer_port
npt_run -- "$INSTALL/nextpyp" start
npt_rc 0 "nextpyp start"
npt_site_wait 5
npt_eq "$(npt_site_label)" web-2.0.0 "the website that was installed"
npt_run -- "$INSTALL/nextpyp" stop
npt_rc 0 "nextpyp stop"

# ---- again: nothing to do ------------------------------------------------------------------------
before=$(npt_tree_digest "$INSTALL/releases")
npt_installer --non-interactive
npt_rc 0 "./install on a finished install"
npt_out_has "nextPYP is already installed. Nothing to do."
npt_eq "$(npt_tree_digest "$INSTALL/releases")" "$before" "the releases after a second ./install"

# ---- a container the administrator already has ------------------------------------------------------
other=$(npt_permanent_dir install-given)
echo "not the release's container" > "$NPT_W/wrong.sif"
PYP_INSTALL_DIR=$other PYP_CONTAINER_SOURCE=$NPT_W/wrong.sif npt_installer --non-interactive
npt_rc 5 "an install given a container that is not the release's"
npt_out_has "is not the compute container of this release"
npt_absent "$other/sharedExec/containers/pyp.sif"
cp "$DIST/pyp.sif" "$NPT_W/given.sif"
PYP_INSTALL_DIR=$other PYP_CONTAINER_SOURCE=$NPT_W/given.sif npt_installer --non-interactive
npt_rc 0 "the same install given the release's container"
npt_out_has "Taking the compute container from $NPT_W/given.sif"
npt_eq "$(readlink "$other/sharedExec/containers/pyp.sif")" "$(npt_container_two)" "the container link of an install given its container"

npt_kill_world
npt_done
