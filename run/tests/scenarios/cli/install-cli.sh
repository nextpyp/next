#!/usr/bin/env bash
# npt: tier=2 tags=cli,install needs=cli timeout=300
# The installer of the command-line tools. It is the same bootstrap and the same program as
# the web installer: the release is verified against the signed manifest and sealed under
# releases/, the commands are links through `current`, the container is downloaded with
# verification or shared with a web install by reference, a web install directory is refused,
# and an SSH key is made only when asked for. A second run for a newer build switches in one
# step, and --rollback goes back. (G1, G2, G3, G4, G5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
CLI=$(npt_permanent_dir cli)
home=$NPT_W/home
mkdir -p "$home"
cli_install() { # directory, [arguments]
	local dir=$1
	shift
	HOME=$home PYP_INSTALL_DIR=$dir npt_run --timeout 120 -- "$DOWNLOAD/install-cli" "$@"
}

# ---- a web install directory is refused ----------------------------------------------------------
web=$(npt_permanent_dir web)
npt_image "$web/nextPYP.sif" web
mkdir -p "$web/cli"
echo "the web install's own" > "$web/cli/launcher"
before=$(npt_tree_digest "$web")
cli_install "$web"
npt_rc 8 "install-cli in a web install"
npt_out_has "This directory holds a nextPYP web install."
npt_eq "$(npt_tree_digest "$web")" "$before" "the web install after a refused install-cli"

# ---- a first install, with a container of its own ---------------------------------------------------
cli_install "$CLI"
npt_rc 0 "install-cli"
npt_out_has "files verified."
npt_out_has "this install gets a container of its own"
npt_out_has "Finished installing PYP 2.0.0."
npt_out_has "No SSH key was made."
npt_out_has "export PYP_CONFIG=$CLI/config.toml"
case "$(readlink "$CLI/current")" in
	releases/2.0.0-*) ;;
	*) npt_fail "current points at [$(readlink "$CLI/current")]" ;;
esac
npt_eq "$(readlink "$CLI/cli")" current/cli "the cli link"
npt_eq "$(readlink "$CLI/pyp")" cli/launcher "the pyp command"
npt_eq "$(readlink "$CLI/csp")" cli/pyp_csp.sh "the csp command"
npt_run -- "$CLI/psp" hello
npt_out_has "launcher 2.0.0: psp hello"
cmp -s "$CLI/pyp.sif" "$DIST/pyp.sif" || npt_fail "the compute container is not the release's"
npt_eq "$(readlink "$CLI/pyp.sif")" containers/pyp.sif "the container link"
grep -qx "container = '$CLI/pyp.sif'" "$CLI/config.toml" || npt_fail "config.toml does not name the container: $(cat "$CLI/config.toml")"
grep -qx 'profile = "cli"' "$CLI/installed.toml" || npt_fail "the install is not recorded as a CLI install"
grep -qx 'container = "owned"' "$CLI/installed.toml" || npt_fail "the container is not recorded as this install's own"
# The folders the launcher binds into the container exist, .ssh private, and no key was made.
for folder in .config .cache .ssh; do
	[ -d "$home/$folder" ] || npt_fail "the home folder $folder, which the launcher binds, was not made"
done
npt_eq "$(stat -c %a "$home/.ssh")" 700 "the mode of a new ~/.ssh"
npt_eq "$(npt_count "$home"/.ssh/*)" 0 "the number of files in ~/.ssh when no key was asked for"
npt_absent "$CLI/rollback"
npt_not_called sudo

# ---- a newer build: one switch, and a way back -----------------------------------------------------------
echo "pyp_container_scratch = true" >> "$CLI/config.toml"
sed -i 's/launcher 2.0.0/launcher 2.0.0b/' "$DIST/cli/launcher"
(cd "$DIST" && find . -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$DIST/SHA256SUMS"
gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback \
	--detach-sign --armor -o "$DIST/SHA256SUMS.asc" "$DIST/SHA256SUMS" || npt_fail "could not sign the manifest"
cli_install "$CLI"
npt_rc 0 "install-cli of a newer build"
npt_out_has "Using the existing configuration file"
npt_out_has "./install-cli --rollback"
npt_run -- "$CLI/pyp" again
npt_out_has "launcher 2.0.0b: pyp again"
grep -q "pyp_container_scratch = true" "$CLI/config.toml" || npt_fail "config.toml was replaced"
npt_eq "$(npt_count "$CLI"/releases/2.0.0-*)" 2 "the number of releases kept"
cli_install "$CLI" --rollback
npt_rc 0 "install-cli --rollback"
npt_run -- "$CLI/pyp" back
npt_out_has "launcher 2.0.0: pyp back"
cli_install "$CLI" --rollback
npt_rc 8 "a second rollback"

# ---- beside a web install: its container is used by reference ---------------------------------------------
site=$NPT_MACHINE/root/opt/nextpyp
mkdir -p "$site/sharedExec/containers"
printf 'version = "2.0.0"\nsharedExecDir = "%s"\nmode = "script"\n' "$site/sharedExec" > "$site/installed.toml"
npt_image "$site/sharedExec/containers/pyp-2.0.0.sif" compute-of-the-website
ln -s pyp-2.0.0.sif "$site/sharedExec/containers/pyp.sif"
second=$(npt_permanent_dir cli-shared)
cli_install "$second"
npt_rc 0 "install-cli beside a web install"
npt_out_has "Sharing the container of the web install"
npt_eq "$(readlink "$second/pyp.sif")" "$site/sharedExec/containers/pyp.sif" "the shared container link"
npt_absent "$second/containers"
grep -q '^container = "shared:' "$second/installed.toml" || npt_fail "the container is not recorded as shared"

# ---- an SSH key only when asked for ---------------------------------------------------------------------------
if command -v ssh-keygen > /dev/null 2>&1; then
	third=$(npt_permanent_dir cli-key)
	PYP_SSH_KEY=true cli_install "$third"
	npt_rc 0 "install-cli with PYP_SSH_KEY=true"
	npt_out_has "Created the SSH key"
	npt_exists "$home/.ssh/id_ed25519"
	grep -qF "$(cat "$home/.ssh/id_ed25519.pub")" "$home/.ssh/authorized_keys" || npt_fail "the key was not allowed to log in"
fi

npt_kill_world
npt_done
