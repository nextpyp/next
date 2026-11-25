#!/usr/bin/env bash
# npt: tier=2 tags=upgrade,notes needs=cli timeout=240
# The release notes for the versions being crossed are printed before anything stops. A
# breaking change must be accepted: --yes, or a person at the terminal. The notes are text
# from a server, so escape codes in them never reach the screen.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

printf '%s\n' \
	'[[release]]' 'version = "0.9.0"' 'summary = "Long before"' '' \
	'[[release]]' 'version = "1.5.0"' 'summary = "Sessions moved"' 'breaking = true' \
	'before_upgrade = "Export open sessions first"' '' \
	'[[release]]' 'version = "2.0.0"' "summary = \"The target $(printf '\033[31m')in red\"" '' \
	'[[release]]' 'version = "3.0.0"' 'summary = "Not yet"' > "$DIST/releases.toml"

# ---- no terminal and no --yes: refused, nothing touched ------------------------------------------
npt_core upgrade 2.0.0
npt_rc 8 "an upgrade across a breaking change with nobody to confirm it"
npt_out_has "Release 1.5.0: Sessions moved"
npt_out_has "Breaking change."
npt_out_has "Before upgrading: Export open sessions first"
npt_out_has "Release 2.0.0: The target [31min red"
npt_out_lacks "Long before"
npt_out_lacks "Not yet"
npt_out_has "This upgrade includes a breaking change."
if grep -q $'\x1b' "$NPT_OUT"; then
	npt_fail "an escape code from the notes reached the output"
fi
npt_eq "$(npt_site_label)" web-1.0.0 "the website after a refused upgrade"
npt_absent "$INSTALL/.np/txn/active"

# ---- a person says no ------------------------------------------------------------------------------
npt_core --tty --on 'Continue\? \[y/N\]' 'send:n\n' -- upgrade 2.0.0
npt_rc 8 "a breaking change that was declined"
npt_out_has "The upgrade was cancelled."
npt_eq "$(npt_site_label)" web-1.0.0 "the website after a declined upgrade"

# ---- --yes -------------------------------------------------------------------------------------------
npt_core upgrade 2.0.0 --yes
npt_rc 0 "upgrade --yes across a breaking change"
npt_out_has "Continuing past a breaking change because --yes was given."
npt_install_on 2.0.0 running

npt_kill_world
npt_done
