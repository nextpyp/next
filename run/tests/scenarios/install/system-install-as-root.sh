#!/usr/bin/env bash
# npt: tier=2 tags=install,root needs=cli timeout=360
# The system install (sudo ./install) on the fake machine, with this process acting as root.
# Root work is a fixed list: --print-root-steps prints it, the installer applies it, and a
# second run applies none of it again. The sudo rule is checked by visudo before it is
# installed; /opt/nextpyp is linked last; the unit is in /etc/systemd/system and runs the
# launcher. The first start fails the health check here (the website answers on another port
# than config.toml says), and ./install continues from there once that is put right.
# File ownership is not modelled on the fake machine; that is the real-system tier's job.
# (A7, C1, C4, C9, E6, B10)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
command -v visudo > /dev/null 2>&1 || [ -x /usr/sbin/visudo ] || npt_skip "visudo is not installed on this machine"
npt_installer_world
# From a web server, as a real install: the units this install writes start from a clean
# environment and must find the release by what install.env recorded.
npt_httpd "$DIST"
unset PYP_DIST
export PYP_MIRROR=$NPT_HTTPD_URL
me=$(/usr/bin/id -un)
root=$NPT_MACHINE/root
echo "10.1.2.3 nextpyp.lab.example" > "$NPT_MACHINE/hosts"
# The systemd of EL8, which refuses unit files that newer ones accept.
echo 239 > "$NPT_MACHINE/systemd/version"
STORAGE=$(npt_permanent_dir storage)
CONTAINERS=$STORAGE/sharedExec/containers

as_root() {
	NPT_PERSONA=root PYP_ADMIN=$me PYP_USER=$me PYP_ALLOW_LOGIN_SERVICE=true PYP_STORAGE=$STORAGE \
		PYP_STORAGE_OK=true PYP_CREATE=true PYP_AUTH=login PYP_FETCH=background PYP_REMOTE=true \
		PYP_DOMAIN=nextpyp.lab.example \
		npt_installer --non-interactive "$@"
}

# ---- the plan ----------------------------------------------------------------------------------
as_root --print-root-steps
npt_rc 0 "./install --print-root-steps"
npt_out_has "useradd --system"
npt_out_has "visudo -cf $root/etc/sudoers.d/nextpyp.np-new"
npt_out_has "$root/etc/systemd/system/nextPYP.service"
npt_out_has "systemctl enable nextPYP"
tail -n 3 "$NPT_OUT" | grep -q "ln -sfn $INSTALL $root/opt/nextpyp" || npt_fail "the install link is not the last root step: $(tail -n 3 "$NPT_OUT" | tr '\n' ';')"
[ -z "$(ls -A "$INSTALL")" ] || npt_fail "--print-root-steps wrote into the install directory"
[ -z "$(ls -A "$root/etc/systemd/system")" ] || npt_fail "--print-root-steps wrote a unit"

# ---- the first run: everything is installed, the website does not answer where expected ------
as_root
npt_rc 7 "./install whose website does not answer"
npt_out_has "System install: program files belong to $me, the website runs as $me"
npt_out_has "but the website does not answer yet"
npt_out_has "run ./install again: it continues from here"
# The integration with the system.
unit=$root/etc/systemd/system/nextPYP.service
grep -qx "User=$me" "$unit" || npt_fail "the unit does not run as the service account"
grep -qx "ExecStart=$root/usr/bin/nextpyp start" "$unit" || npt_fail "the unit does not start the launcher: $(grep ExecStart "$unit")"
grep -qx "ConditionPathExists=!/run/nextpyp/inhibit" "$unit" || npt_fail "the unit has no inhibit condition"
npt_exists "$root/etc/systemd/system/nextPYP-fetch.service"
# A public domain name: the HTTPS proxy of the release in use, and a word about a name that
# cannot get a certificate.
npt_out_has "nextpyp.lab.example resolves to 10.1.2.3, a private address."
grep -qx "ExecStart=$INSTALL/current/startrprox nextpyp.lab.example" "$root/etc/systemd/system/nextPYP-rprox.service" \
	|| npt_fail "the proxy unit does not run the release's proxy: $(grep Exec "$root/etc/systemd/system/nextPYP-rprox.service")"
npt_calls systemctl | grep -q "^root.*enable --now nextPYP-rprox" || npt_fail "the proxy was not enabled and started"
# The hourly prune is on by default: where the website runs as another account than the
# install owner, it is the only thing that removes the previous container.
grep -qx "User=$me" "$root/etc/systemd/system/nextPYP-prune.service" || npt_fail "the prune unit does not run as the install owner"
grep -qx "OnCalendar=hourly" "$root/etc/systemd/system/nextPYP-prune.timer" || npt_fail "the prune timer is not hourly"
npt_calls systemctl | grep -q "^root.*enable --now nextPYP-prune.timer" || npt_fail "the prune timer was not enabled"
npt_absent "$root/lib/systemd/system/nextPYP.service"
grep -q "^exec '$INSTALL/nextpyp' " "$root/usr/bin/nextpyp" || npt_fail "the launcher does not name the install: $(cat "$root/usr/bin/nextpyp")"
npt_eq "$(readlink "$root/usr/bin/nextpyp-host-processor")" "$INSTALL/host-processor" "the host processor link"
npt_eq "$(stat -c %a "$root/etc/sudoers.d/nextpyp")" 440 "the mode of the sudo rule"
grep -qx "$me ALL=(%nextpyp-users) NOPASSWD: $root/usr/libexec/nextpyp/user-processor" "$root/etc/sudoers.d/nextpyp" \
	|| npt_fail "the sudo rule is not the expected one: $(cat "$root/etc/sudoers.d/nextpyp")"
npt_absent "$root/etc/sudoers.d/nextpyp.np-new"
cmp -s "$root/usr/libexec/nextpyp/user-processor" "$INSTALL/current/user-processor" || npt_fail "the helper is not the release's"
grep -q '^nextpyp-users:' "$NPT_MACHINE/groups" || npt_fail "the users group was not created"
npt_eq "$(readlink "$root/opt/nextpyp")" "$INSTALL" "the install link"
npt_eq "$(stat -c %a "$STORAGE/local/sock")" 3777 "the mode of the socket folder (sticky and setgid)"
# The record, and the proof that this tree is an unfinished install of ours.
npt_eq "$(npt_installed version)" 2.0.0 "the recorded version"
npt_eq "$(npt_installed backend)" systemd "the recorded backend"
npt_eq "$(npt_installed owner)" "$me" "the recorded owner"
npt_exists "$INSTALL/.np/intent"
grep -q "^host = '0.0.0.0'" "$STORAGE/sharedExec/config.toml" || npt_fail "config.toml does not listen on the network"
grep -q '^auth = "login"' "$STORAGE/sharedExec/config.toml" || npt_fail "config.toml has no login"
# Root did the root work; the install owner never used sudo.
npt_not_called sudo
npt_calls systemctl | grep -q "^root.*daemon-reload" || npt_fail "systemd was not reloaded by root: $(npt_calls systemctl | tr '\t\n' ' ;')"
npt_calls systemctl | grep -q "^root.*enable nextPYP" || npt_fail "the unit was not enabled"
npt_calls systemctl | grep -q "^root.*start nextPYP" || npt_fail "the unit was not started"
npt_eq "$(npt_calls groupadd | wc -l)" 1 "the number of groups created"
npt_not_called useradd
grep -qx "PYP_MIRROR=$NPT_HTTPD_URL" "$INSTALL/install.env" || npt_fail "install.env does not record the mirror"
# The compute container arrives through the fetch unit, as the install owner.
tries=100
while [ ! -e "$CONTAINERS/pyp.sif" ] && [ "$tries" -gt 0 ]; do
	sleep 0.1
	tries=$((tries - 1))
done
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$(npt_container_two)" "the compute container link, made by the fetch unit"

# ---- the administrator puts the port right; ./install continues ---------------------------------
sed -i "s/^\[web\]\$/[web]\nport = $SITE_PORT/" "$STORAGE/sharedExec/config.toml"
: > "$NPT_MACHINE/calls.log"
as_root
npt_rc 0 "./install again after the first start failed"
npt_out_has "An earlier ./install in this directory did not finish. Continuing it."
npt_out_has "Website is answering."
npt_out_has "Finished installing nextPYP 2.0.0."
npt_out_has "uninstall: sudo"
npt_absent "$INSTALL/.np/intent"
npt_eq "$(npt_site_label)" web-2.0.0 "the website that was installed"
# Nothing that was done is done again.
npt_not_called groupadd
npt_not_called useradd
if npt_calls systemctl | grep -q "enable nextPYP"; then
	npt_fail "the unit was enabled a second time"
fi
grep -q "port = $SITE_PORT" "$STORAGE/sharedExec/config.toml" || npt_fail "the second run rewrote config.toml"

# ---- and a third time: nothing to do ----------------------------------------------------------------
as_root
npt_rc 0 "./install on a finished install"
npt_out_has "nextPYP is already installed. Nothing to do."

npt_kill_world
npt_done
