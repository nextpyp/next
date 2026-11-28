#!/usr/bin/env bash
# npt: tier=2 tags=install,uninstall needs=cli timeout=360
# The round trip of a system install: install, uninstall, install again, uninstall --purge.
# Uninstall removes what the installer put on the system (unit, command, helper, sudo rule,
# the /opt link) and the program files, and leaves the data; the next ./install in the same
# directory adopts that data with no --replace. --purge asks first, and then nothing is left.
# (C2)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
command -v visudo > /dev/null 2>&1 || [ -x /usr/sbin/visudo ] || npt_skip "visudo is not installed on this machine"
npt_installer_world
me=$(/usr/bin/id -un)
root=$NPT_MACHINE/root
STORAGE=$(npt_permanent_dir storage)
as_root() {
	NPT_PERSONA=root PYP_ADMIN=$me PYP_USER=$me PYP_ALLOW_LOGIN_SERVICE=true PYP_STORAGE=$STORAGE \
		PYP_STORAGE_OK=true PYP_CREATE=true PYP_AUTH=login PYP_USER_SERVICE=false \
		npt_installer --non-interactive
}
system_is_clean() { # what
	for path in etc/systemd/system/nextPYP.service etc/systemd/system/nextPYP-fetch.service \
		etc/systemd/system/nextPYP-rprox.service usr/bin/nextpyp \
		usr/bin/nextpyp-host-processor etc/sudoers.d/nextpyp usr/libexec/nextpyp/user-processor opt/nextpyp; do
		if [ -e "$root/$path" ] || [ -L "$root/$path" ]; then
			npt_fail "$1 left /$path behind"
		fi
	done
}

# ---- install: the unit is installed, not started (PYP_USER_SERVICE=false) -------------------------
as_root
npt_rc 0 "./install"
npt_out_has "It was not enabled or started (PYP_USER_SERVICE=false)."
npt_exists "$root/etc/systemd/system/nextPYP.service"
npt_exists "$root/opt/nextpyp"
if npt_calls systemctl | grep -q "enable nextPYP\|start nextPYP$"; then
	npt_fail "the unit was enabled or started although PYP_USER_SERVICE=false"
fi
echo "a project" > "$STORAGE/shared/users/project"
echo "rows" > "$STORAGE/local/db/rows"
echo "mine = true" > "$INSTALL/workflows/own.toml"
sed -i "s/^\[web\]\$/[web]\nport = $SITE_PORT/" "$STORAGE/sharedExec/config.toml"

# ---- the HTTPS proxy, added after the install ----------------------------------------------------
npt_run -- "$INSTALL/install-rprox"
npt_rc 2 "install-rprox with no domain"
PYP_DOMAIN=nextpyp.lab.example npt_run -- "$INSTALL/install-rprox"
npt_rc 8 "install-rprox without root"
NPT_PERSONA=root PYP_DOMAIN="not a name" npt_run -- "$INSTALL/install-rprox"
npt_rc 2 "install-rprox with something that is not a domain name"
npt_absent "$root/etc/systemd/system/nextPYP-rprox.service"
NPT_PERSONA=root PYP_DOMAIN=nextpyp.lab.example npt_run -- "$INSTALL/install-rprox"
npt_rc 0 "install-rprox"
npt_out_has "does not resolve"
npt_out_has "The HTTPS reverse proxy is set up for https://nextpyp.lab.example/"
grep -qx "ExecStart=$INSTALL/current/startrprox nextpyp.lab.example" "$root/etc/systemd/system/nextPYP-rprox.service" \
	|| npt_fail "the proxy unit does not run the release's proxy"
NPT_PERSONA=root npt_run -- systemctl is-active nextPYP-rprox
npt_rc 0 "the proxy unit after install-rprox"
NPT_PERSONA=root npt_run -- "$INSTALL/current/uninstall-rprox"
npt_rc 0 "uninstall-rprox"
npt_absent "$root/etc/systemd/system/nextPYP-rprox.service"
NPT_PERSONA=root PYP_DOMAIN=nextpyp.lab.example npt_run -- "$INSTALL/install-rprox"
npt_rc 0 "install-rprox again, to be removed by uninstall"

# ---- uninstall as the owner: refused, root is needed ------------------------------------------------
npt_run -- "$INSTALL/uninstall"
npt_rc 8 "uninstall of a system install without root"
npt_out_has "sudo"
npt_exists "$INSTALL/current"

# ---- uninstall while the website runs: refused -------------------------------------------------------
NPT_PERSONA=root npt_run -- systemctl start nextPYP
npt_rc 0 "starting the website"
npt_site_wait 5
# The unit is stopped by the uninstall itself; a website started by hand is not.
NPT_PERSONA=root npt_run -- systemctl stop nextPYP
npt_run -- apptainer instance start "$INSTALL/nextPYP.sif" nextPYP
npt_site_wait 5
NPT_PERSONA=root npt_run -- "$INSTALL/uninstall"
npt_rc 8 "uninstall under a running website"
npt_out_has "nextPYP is still running"
npt_exists "$INSTALL/current"
npt_run -- apptainer instance stop nextPYP

# ---- uninstall -------------------------------------------------------------------------------------------
NPT_PERSONA=root npt_run -- "$INSTALL/uninstall"
npt_rc 0 "uninstall"
npt_out_has "Finished uninstalling nextPYP."
npt_out_has "Left in place:"
system_is_clean "uninstall"
for gone in current releases lib nextpyp uninstall nextPYP.sif host-processor user-processor installed.toml install.env .np; do
	if [ -e "$INSTALL/$gone" ] || [ -L "$INSTALL/$gone" ]; then
		npt_fail "uninstall left $gone in the install directory"
	fi
done
npt_absent "$STORAGE/sharedExec/containers"
npt_eq "$(cat "$STORAGE/shared/users/project")" "a project" "the shared data after uninstall"
grep -qx "rows" "$STORAGE/local/db/rows" || npt_fail "the database was lost by uninstall"
npt_eq "$(cat "$INSTALL/workflows/own.toml")" "mine = true" "a workflow the site added"
npt_exists "$STORAGE/sharedExec/config.toml"
grep -q '^nextpyp-users:' "$NPT_MACHINE/groups" || npt_fail "uninstall removed a group"

# ---- install again: the data is adopted, with no --replace ------------------------------------------------
# The kept config.toml lacks a folder the website cannot start without, as a file written by
# hand or by a version from before sharedExecDir does: the installer adds it and nothing else.
sed -i '/^sharedExecDir = /d' "$STORAGE/sharedExec/config.toml"
as_root
npt_rc 0 "./install after an uninstall"
npt_out_has "Added to the configuration, which did not have it: web.sharedExecDir = $STORAGE/sharedExec"
grep -qx "sharedExecDir = '$STORAGE/sharedExec'" "$STORAGE/sharedExec/config.toml" || npt_fail "the missing folder was not added to config.toml"
npt_eq "$(grep -c '^localDir = ' "$STORAGE/sharedExec/config.toml")" 1 "localDir lines in the kept config.toml"
npt_out_has "Adopting the existing local and shared folders."
npt_out_has "Using the existing configuration file"
npt_out_has "Finished installing nextPYP 2.0.0."
grep -q "port = $SITE_PORT" "$STORAGE/sharedExec/config.toml" || npt_fail "the kept config.toml was replaced"
grep -qx "rows" "$STORAGE/local/db/rows" || npt_fail "the database was lost by the second install"
npt_eq "$(cat "$INSTALL/workflows/own.toml")" "mine = true" "the site's workflow after the second install"
npt_exists "$root/etc/systemd/system/nextPYP.service"
npt_eq "$(readlink "$root/opt/nextpyp")" "$INSTALL" "the install link after the second install"

# ---- --purge: needs a person, then leaves nothing ---------------------------------------------------------
NPT_PERSONA=root npt_run -- "$INSTALL/uninstall" --purge
npt_rc 8 "uninstall --purge with no terminal"
npt_out_has "needs a terminal"
npt_exists "$STORAGE/local/db/rows"
NPT_PERSONA=root npt_run --tty --on 'Type purge to delete them' 'send:no\n' -- "$INSTALL/uninstall" --purge
npt_rc 8 "uninstall --purge that was not confirmed"
npt_exists "$STORAGE/local/db/rows"
npt_exists "$INSTALL/current"
NPT_PERSONA=root npt_run --tty --on 'Type purge to delete them' 'send:purge\n' -- "$INSTALL/uninstall" --purge
npt_rc 0 "uninstall --purge"
system_is_clean "uninstall --purge"
npt_absent "$STORAGE/local"
npt_absent "$STORAGE/shared"
npt_absent "$STORAGE/sharedExec/config.toml"
[ -z "$(ls -A "$INSTALL")" ] || npt_fail "uninstall --purge left files in the install directory: $(ls -A "$INSTALL")"

npt_kill_world
npt_done
