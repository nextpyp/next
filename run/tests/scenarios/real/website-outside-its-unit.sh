#!/usr/bin/env bash
# npt: tier=3 tags=real,upgrade needs=root,cli timeout=1200
# The website running outside its systemd unit, as found on bartesaghilab-10: the unit had
# failed, and the website's instance had been started from a login session, with its host
# processor beside it. Stopping the unit then stops neither, and an upgrade used to wait 3
# minutes and give up with advice that could not work. Now both are named at once and stopped
# as the website's account, and the upgrade goes on.
#
# And nextpyp start, run by a person from a process that has INVOCATION_ID (anything started by
# a systemd service, a user's terminal or editor included), still asks the unit: only the
# unit's own processes start the website themselves.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
. "$NPT_ROOT/lib/real.sh"
npt_test
npt_real_world
echo 8080 > "$NPT_MACHINE/site/port"
SITE_PORT=8080
npt_real_install
npt_rc 0 "sudo ./install"
npt_real_release_three

# ---- the website started by hand, beside its stopped unit ------------------------------------------
systemctl stop nextPYP
runuser -u "$SVC" -- apptainer instance start "$(readlink -f "$INSTALL/current/nextPYP.sif")" nextPYP > /dev/null 2>&1 \
	|| npt_fail "could not start the website by hand"
npt_site_wait 5
npt_eq "$(npt_site_label)" web-2.0.0 "the website started by hand"
# Its host processor, started with it: a process named host-processor, and its socket.
mkdir -p "$NPT_W/stray"
cp /usr/bin/sleep "$NPT_W/stray/host-processor"
chmod 755 "$NPT_W/stray" "$NPT_W/stray/host-processor"
stray=$(runuser -u "$SVC" -- sh -c "'$NPT_W/stray/host-processor' 600 < /dev/null > /dev/null 2>&1 & echo \$!")
sleep 0.5
runuser -u "$SVC" -- touch "$STORAGE/local/sock/host-processor-$stray"
grep -qx host-processor "/proc/$stray/comm" || npt_fail "the stray host processor did not start"
systemctl is-active --quiet nextPYP && npt_fail "the unit is active; this test needs it stopped"

PYP_DIST=$DIST3 npt_as root upgrade 3.0.0 --yes
npt_rc 0 "sudo nextpyp upgrade with the website outside its unit"
npt_out_has "The website runs outside nextPYP.service"
npt_out_has "Stopping the instance as $SVC."
npt_out_has "Processors of the website run outside nextPYP.service (pid $stray). Stopping them as $SVC."
[ -e "/proc/$stray" ] && grep -qx host-processor "/proc/$stray/comm" && npt_fail "the stray host processor is still running"
npt_absent "$STORAGE/local/sock/host-processor-$stray"
npt_out_lacks "did not stop"
npt_eq "$(npt_site_label)" web-3.0.0 "the website after the upgrade"
systemctl is-active --quiet nextPYP || npt_fail "the upgrade did not leave the website to its unit"

# ---- nextpyp start from a process of another service ---------------------------------------------------
npt_as root stop
npt_rc 0 "sudo nextpyp stop"
INVOCATION_ID=0123456789abcdef0123456789abcdef npt_as root start
npt_rc 0 "nextpyp start with an INVOCATION_ID that is not the unit's"
npt_out_has "This website is managed by systemd: asking it to start."
systemctl is-active --quiet nextPYP || npt_fail "the website was started beside its unit"
pid=$(awk 'NR > 1 && $1 == "nextPYP" { print $2 }' < <(apptainer instance list -u "$SVC"))
[ -n "$pid" ] || npt_fail "no instance of $SVC after the start"
grep -q "/nextPYP.service" "/proc/$pid/cgroup" || npt_fail "the website's instance is not in its unit: $(cat "/proc/$pid/cgroup")"

npt_done
