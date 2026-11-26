#!/usr/bin/env bash
# npt: tier=3 tags=real,admin,upgrade needs=root,cli timeout=1200
# The everyday commands of a system install whose owner is not the website's account, run by
# each of the accounts that use it: root (sudo), the owner without sudo, the website's account
# (as the website itself runs them), and a member of the admin group. Each either does the work
# as the account that owns it, or refuses and says to use sudo; none says it did what it did
# not do. An upgrade under the strict umask of a hardened sudo still leaves a website that its
# account can run.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
. "$NPT_ROOT/lib/real.sh"
npt_test
npt_real_world
echo 8080 > "$NPT_MACHINE/site/port"
SITE_PORT=8080
PYP_ADMIN_GROUP=npadmins npt_real_install
npt_rc 0 "sudo ./install with an admin group"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the install"
npt_real_release_three

# ---- the hourly prune, on by default, as the owner ---------------------------------------------
grep -qx "User=$OWNER" /etc/systemd/system/nextPYP-prune.service || npt_fail "the prune unit does not run as $OWNER"
systemctl is-enabled --quiet nextPYP-prune.timer || npt_fail "the prune timer is not enabled"
# The website asks for a prune as its own account, which may not touch the owner's files.
npt_as "$SVC" prune --when-idle
npt_rc 0 "prune --when-idle as the website's account"
npt_out_has "cannot remove files of the install, which belongs to $OWNER"
npt_out_has "The hourly nextPYP-prune timer removes it as $OWNER."

# ---- the owner without sudo -------------------------------------------------------------------------
PYP_DIST=$DIST3 npt_as "$OWNER" upgrade 3.0.0 --yes
npt_rc_not 0 "an upgrade by the owner without sudo"
npt_out_has "Run the same command with sudo."
npt_out_lacks "cannot be snapshotted"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after a refused upgrade"
# A log the owner may not read is said, not reported missing.
runuser -u "$SVC" -- sh -c "echo 'started' > '$STORAGE/local/logs/micromon'"
npt_as "$OWNER" logs
npt_out_lacks "No log at"
if ! runuser -u "$OWNER" -- test -r "$STORAGE/local/logs/micromon"; then
	npt_out_has "sudo nextpyp logs"
fi
# doctor as the owner: what it cannot look at (the sudo rule in root's /etc/sudoers.d) is "not
# checked", never "missing".
npt_as "$OWNER" doctor
npt_out_lacks "/etc/sudoers.d/nextpyp is missing"
npt_out_has "Not checked as $OWNER"
npt_out_lacks "doctor: ok"
npt_as root doctor
npt_out_lacks "is missing"
npt_out_lacks "Not checked"

# ---- a member of the admin group --------------------------------------------------------------------
npt_as "$ADMIN" maintenance on testing
if [ "$NPT_RC" = 0 ]; then
	npt_exists "$STORAGE/sharedExec/maintenance"
	npt_as "$ADMIN" maintenance off
	npt_rc 0 "maintenance off by an admin-group member"
	npt_absent "$STORAGE/sharedExec/maintenance"
else
	# Refused is fine; "on" with the website's flag missing is not.
	npt_absent "$INSTALL/maintenance"
fi
npt_absent "$STORAGE/sharedExec/maintenance"

# ---- a setting saved on the Setup tab, applied with sudo --------------------------------------------
runuser -u "$SVC" -- sh -c "mkdir -p '$STORAGE/local/pending' && printf '# user = %s\n# time = now\nweb.port = 8080\n' '$SVC' > '$STORAGE/local/pending/config.toml'"
PYP_YES=1 npt_as root config apply
npt_rc 0 "sudo nextpyp config apply"
npt_absent "$STORAGE/local/pending/config.toml"
npt_owned_by "$STORAGE/sharedExec/config.toml" "$OWNER" "config.toml after sudo config apply"
npt_none_root_under "$STORAGE/sharedExec" "sharedExec after sudo config apply"

# ---- an upgrade under umask 077 ----------------------------------------------------------------------
umask 077
PYP_DIST=$DIST3 npt_as root upgrade 3.0.0 --yes
umask 022
npt_rc 0 "sudo nextpyp upgrade under umask 077"
npt_eq "$(npt_site_label)" web-3.0.0 "the website after an upgrade under umask 077"
for release in "$INSTALL"/releases/3.0.0-*; do
	runuser -u "$SVC" -- test -r "$release/nextPYP.sif" || npt_fail "$SVC cannot read $release/nextPYP.sif ($(npt_stat "$release"))"
done

npt_done
