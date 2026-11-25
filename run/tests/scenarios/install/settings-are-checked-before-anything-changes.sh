#!/usr/bin/env bash
# npt: tier=2 tags=install needs=cli timeout=240
# A command-line install checks every setting before it touches the machine, and reports all
# the problems in one run. With --yes or without a terminal a bad value fails once and names
# the setting; it never loops. A saved answer never overrides a setting given now. (C3, C12, C13)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
DATA=$(npt_permanent_dir data)
printf 'x\n' > "$DATA/a-file"

untouched() { # what
	[ -z "$(ls -A "$INSTALL")" ] || npt_fail "$1 wrote into the install directory: $(ls -A "$INSTALL")"
	npt_not_called sudo
	npt_not_called systemctl
}

# ---- four bad settings, one run ------------------------------------------------------------------
PYP_STORAGE=relative/store PYP_BINDS="$DATA:/etc" PYP_AUTH=maybe PYP_WEBHOST="not a url" \
	npt_installer --non-interactive
npt_rc 2 "an install with four bad settings"
npt_out_has "PYP_STORAGE:"
npt_out_has "is not an absolute path"
npt_out_has "PYP_BINDS:"
npt_out_has "PYP_AUTH:"
npt_out_has "PYP_WEBHOST:"
npt_out_has "4 settings have to be corrected before anything is installed."
npt_out_has "Nothing was changed on this machine."
untouched "an install with bad settings"

# A file where the storage folder should be, and a folder that would have to be created
# without permission to create it.
PYP_STORAGE=$DATA/a-file npt_installer --non-interactive
npt_rc 2 "storage that is a file"
npt_out_has "$DATA/a-file exists and is not a directory"
untouched "an install whose storage is a file"
PYP_STORAGE=$DATA/new-store npt_installer --non-interactive
npt_rc 2 "storage that does not exist, without PYP_CREATE"
npt_out_has "set PYP_CREATE=true to have it created"
npt_absent "$DATA/new-store"

# Remote access with no login is refused before anything is written.
PYP_REMOTE=true npt_installer --non-interactive
npt_rc 2 "remote access without a login"
npt_out_has "Remote access without a login is refused."
untouched "a refused remote install"

# ---- --yes with a bad value fails once -------------------------------------------------------------
PYP_STORAGE=relative/store npt_installer --timeout 30 -- --yes
npt_rc 2 "--yes with a relative storage path"
npt_out_has 'PYP_STORAGE was "relative/store", and this run cannot ask for another value.'
npt_eq "$(grep -c "is not an absolute path" "$NPT_OUT")" 1 "the number of times the problem was reported"
untouched "--yes with a bad setting"

# ---- a saved answer does not override a setting given now ---------------------------------------------
mkdir -p "$INSTALL/.np"
printf 'PYP_WIZARD_DONE=1\nPYP_STORAGE=%s\nPYP_AUTH=login\nPYP_CREATE=true\nPYP_STORAGE_OK=true\nPYP_BINDS=$(touch %s/ran)\n' \
	"$DATA/saved-store" "$DATA" > "$INSTALL/.np/answers"
# A saved value is data: it is checked like any other, and never run.
PYP_STORAGE=$DATA/given-store npt_installer
npt_rc 2 "an install whose saved answers hold shell syntax"
npt_out_has "PYP_BINDS:"
npt_absent "$DATA/ran"
npt_absent "$DATA/given-store"
sed -i '/^PYP_BINDS=/d' "$INSTALL/.np/answers"
PYP_STORAGE=$DATA/given-store npt_installer
npt_rc 0 "an install with a saved answer and a setting"
npt_out_has "Using the answers saved by an earlier run."
npt_exists "$DATA/given-store/local"
npt_absent "$DATA/saved-store"
# The saved answer that was not overridden still applies; a value is never run as code.
grep -q '^auth = "login"' "$DATA/given-store/sharedExec/config.toml" || npt_fail "the saved PYP_AUTH was not used"
npt_absent "$DATA/ran"

npt_kill_world
npt_done
