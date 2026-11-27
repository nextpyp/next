#!/usr/bin/env bash
# npt: tier=1 tags=harness needs=tty timeout=120
# The fake machine: accounts, sudo, runuser, setpriv, systemd, Apptainer instances with a real
# stand-in website, and squeue. Scenarios rest on these answers being what the real tools give;
# contract.sh compares the ones that can be asked of the real tools without root.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
npt_test
npt_machine
me=$(/usr/bin/id -un)
root=$NPT_MACHINE/root

# ---- the real tools are out of reach ------------------------------------------------------
npt_eq "$(command -v systemctl)" "$NPT_W/bin/systemctl" "systemctl on PATH"
npt_eq "$(command -v sudo)" "$NPT_W/bin/sudo" "sudo on PATH"
npt_run -- sbatch job.sh
npt_rc 97 "a guarded program with no fake"
npt_out_has "no fake for it"
[ -s "$NPT_MACHINE/unmodelled.log" ] || npt_fail "the stub left no trace in unmodelled.log"
npt_forget_unmodelled
npt_not_installed squeue
npt_run -- sh -c 'command -v squeue || echo not-installed'
npt_out_has not-installed
ln -sf "$NPT_FAKES/squeue" "$NPT_W/bin/squeue"

# ---- accounts -------------------------------------------------------------------------------
npt_account svc 4001 svcgroup
npt_run -- id -un
npt_out_has "$me"
NPT_PERSONA=root npt_run -- id -u
npt_eq "$(cat "$NPT_OUT")" 0 "id -u as root"
npt_run -- id -u svc
npt_eq "$(cat "$NPT_OUT")" 4001 "id -u of an account"
npt_run -- id -gn svc
npt_eq "$(cat "$NPT_OUT")" svcgroup "id -gn of an account"
npt_run -- id nobody-here
npt_rc 1 "id of an account the machine does not have"
npt_run -- getent passwd svc
npt_rc 0 "getent of an account"
npt_out_has "svc:x:4001:4001::$root/home/svc:"
npt_run -- getent passwd nobody-here
npt_rc 2 "getent of an account the machine does not have"

# ---- sudo -------------------------------------------------------------------------------------
npt_run -- sudo -n true
npt_rc 1 "sudo -n without a policy"
npt_out_has "sudo: a password is required"

echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"
PYP_SETTING=lost NP_HERE=/somewhere npt_run -- sudo -n sh -c 'echo "who=$(id -un) by=$SUDO_USER setting=${PYP_SETTING:-gone} here=${NP_HERE:-gone} home=$HOME"'
npt_rc 0 "sudo -n with NOPASSWD"
npt_out_has "who=root by=$me setting=gone here=gone home=$root/root"
npt_run -- sudo -n -u svc id -un
npt_out_has svc
npt_run -- sudo -n -u nobody-here true
npt_rc 1 "sudo to an account the machine does not have"
npt_run -- sudo -n PYP_X=1 true
npt_rc 1 "sudo with an assignment, which the policy does not allow"
npt_out_has "not allowed to set the following environment variables: PYP_X"
npt_run -- sudo -n -l /bin/true
npt_rc 0 "asking sudo whether a command is allowed"
npt_out_has "/bin/true"
PYP_KEPT=kept npt_run -- sudo -n --preserve-env=PYP_KEPT sh -c 'echo "kept=${PYP_KEPT:-gone}"'
npt_rc 1 "sudo keeping a variable, which the policy does not allow"
npt_out_has "not allowed to preserve the environment"
: > "$NPT_MACHINE/sudo/setenv"
PYP_KEPT=kept PYP_OTHER=other npt_run -- sudo -n --preserve-env=PYP_KEPT sh -c 'echo "kept=${PYP_KEPT:-gone} other=${PYP_OTHER:-gone}"'
npt_rc 0 "sudo keeping one named variable"
npt_out_has "kept=kept other=gone"
rm "$NPT_MACHINE/sudo/setenv"
npt_run -- sudo -n --preserve-env true
npt_rc 97 "a sudo option the fake does not model"
npt_forget_unmodelled

# A password: asked on the terminal, remembered, refused without one.
echo "password hunter2" > "$NPT_MACHINE/sudo/policy.$me"
npt_run -- sudo true
npt_rc 1 "sudo that needs a password, with no terminal"
npt_out_has "a terminal is required to read the password"
npt_run --tty --on 'password for' 'send:wrong\n' --on 'try again' 'send:hunter2\n' -- sudo sh -c 'echo "as $(id -un)"'
npt_rc 0 "sudo with the password typed on the terminal"
npt_out_has "Sorry, try again."
npt_out_has "as root"
npt_run -- sudo -n true
npt_rc 0 "sudo -n with a cached authentication"
rm "$NPT_MACHINE/sudo/ticket.$me"
npt_run -- sudo -n true
npt_rc 1 "sudo -n after the authentication expired"
echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"

# A drop-in that does not parse stops sudo for everyone, root included.
echo "this is not a rule" > "$root/etc/sudoers.d/nextpyp"
NPT_PERSONA=root npt_run -- sudo -n true
npt_rc 1 "sudo with a broken drop-in"
npt_out_has "parse error in /etc/sudoers.d/nextpyp"
rm "$root/etc/sudoers.d/nextpyp"

# ---- runuser and setpriv ------------------------------------------------------------------
npt_run -- runuser -u svc -- id -un
npt_rc 1 "runuser as an ordinary account"
npt_out_has "may not be used by non-root users"
NPT_PERSONA=root PYP_KEPT=yes npt_run -- runuser -u svc -- sh -c 'echo "$(id -un) kept=${PYP_KEPT:-no}"'
npt_out_has "svc kept=yes"
npt_run -- setpriv --regid svc true
npt_rc 1 "setpriv --regid without a groups choice"
npt_out_has "requires --keep-groups, --clear-groups, --init-groups, or --groups"
npt_run -- setpriv --reuid svc --regid svc --init-groups true
npt_rc 127 "setpriv to another account without root"
NPT_PERSONA=root PYP_KEPT=yes npt_run -- setpriv --reuid svc --regid svc --init-groups --reset-env sh -c 'echo "$(id -un) kept=${PYP_KEPT:-no}"'
npt_out_has "svc kept=no"
echo 2.32 > "$NPT_MACHINE/setpriv/version"
NPT_PERSONA=root npt_run -- setpriv --reuid svc --regid svc --init-groups --reset-env true
npt_rc 1 "setpriv --reset-env on the util-linux of EL8"
npt_out_has "unrecognized option '--reset-env'"

# ---- systemd: a unit nobody wrote -------------------------------------------------------
npt_run -- systemctl is-active nope
npt_rc 3 "is-active of an unknown unit"
npt_out_has inactive
npt_run -- systemctl show -p LoadState --value nope.service
npt_out_has not-found
npt_run -- systemctl start nope
npt_rc 1 "start as an ordinary account"
npt_out_has "Interactive authentication required"
NPT_PERSONA=root npt_run -- systemctl start nope
npt_rc 5 "start of an unknown unit as root"
npt_out_has "Unit nope.service not found."

# ---- systemd: a forking unit that starts an Apptainer instance --------------------------
install_dir=$NPT_W/site
mkdir -p "$install_dir"
npt_image "$install_dir/one.sif" one
npt_image "$install_dir/two.sif" two
ln -s one.sif "$install_dir/current.sif"
cat > "$install_dir/ctl" << 'EOF'
#!/bin/bash
here=$(dirname "$0")
echo "ctl $1 as $(id -un) proxy=${HTTPS_PROXY:-none} setting=${PYP_SETTING:-none}" >> "$here/ctl.log"
case "$1" in
	start) apptainer instance start "$(readlink -f "$here/current.sif")" nextPYP ;;
	stop) apptainer instance stop nextPYP ;;
esac
EOF
chmod +x "$install_dir/ctl"
echo "HTTPS_PROXY=http://proxy.example:3128" > "$install_dir/install.env"
npt_unit nextPYP.service << EOF
[Unit]
Description=nextPYP
ConditionPathExists=!/run/nextpyp/inhibit

[Service]
Type=forking
Restart=always
RestartSec=1
User=svc
EnvironmentFile=-$install_dir/install.env
ExecStart=$install_dir/ctl start
ExecStop=$install_dir/ctl stop

[Install]
WantedBy=multi-user.target
EOF
port=$(npt_site_port)

npt_run -- systemctl is-enabled nextPYP
npt_rc 1 "is-enabled before enable"
npt_out_has disabled
PYP_SETTING=leaks NPT_PERSONA=root npt_run -- systemctl enable --now nextPYP
npt_rc 0 "enable --now"
npt_exists "$root/etc/systemd/system/multi-user.target.wants/nextPYP.service"
npt_run -- systemctl is-enabled nextPYP
npt_rc 0 "is-enabled after enable"
npt_site_wait 5
case "$(npt_site_answer)" in
	*"$install_dir/one.sif"*) ;;
	*) npt_fail "the website does not report image one: $(npt_site_answer)" ;;
esac
grep -qxF "ctl start as svc proxy=http://proxy.example:3128 setting=none" "$install_dir/ctl.log" \
	|| npt_fail "ExecStart did not get the unit's environment: $(cat "$install_dir/ctl.log")"
npt_run -- systemctl is-active nextPYP
npt_rc 0 "is-active of a running unit"
npt_run -- systemctl show -p ActiveState,SubState,LoadState,Type nextPYP
npt_eq "$(tr '\n' ' ' < "$NPT_OUT")" "Type=forking LoadState=loaded ActiveState=active SubState=running " "show of a running unit"

# The instance belongs to the account that started it.
npt_run -- apptainer instance list
npt_out_lacks nextPYP
npt_run -- apptainer instance list -u svc
npt_rc 255 "listing another account's instances without root"
NPT_PERSONA=root npt_run -- apptainer instance list -u svc
npt_out_matches "^nextPYP +[0-9]+ +$install_dir/one.sif"

# The unit file changed on disk: systemd keeps the old one until daemon-reload.
sed -i 's/^Description=.*/Description=changed/' "$root/etc/systemd/system/nextPYP.service"
npt_run -- systemctl show -p NeedDaemonReload --value nextPYP
npt_out_has yes
NPT_PERSONA=root npt_run -- systemctl daemon-reload
npt_rc 0 "daemon-reload"
npt_run -- systemctl show -p NeedDaemonReload --value nextPYP
npt_out_has no

# The site is stopped behind systemd's back: Restart=always brings it back.
ln -sfn two.sif "$install_dir/current.sif"
NPT_PERSONA=svc npt_run -- apptainer instance stop nextPYP
npt_rc 0 "instance stop outside systemd"
npt_run -- systemctl is-active nextPYP
npt_rc 0 "is-active after the site was stopped behind systemd's back"
npt_site_wait 5
case "$(npt_site_answer)" in
	*"$install_dir/two.sif"*) ;;
	*) npt_fail "the restarted website does not report image two: $(npt_site_answer)" ;;
esac
npt_run -- systemctl show -p NRestarts --value nextPYP
npt_eq "$(cat "$NPT_OUT")" 1 "restarts counted"

# A real stop: ExecStop runs, nothing of the unit is left, and it stays stopped.
NPT_PERSONA=root npt_run -- systemctl stop nextPYP
npt_rc 0 "stop"
npt_run -- systemctl is-active nextPYP
npt_rc 3 "is-active after stop"
npt_eq "$(npt_site_answer)" "" "the website after stop"
grep -q "^ctl stop as svc" "$install_dir/ctl.log" || npt_fail "ExecStop did not run"

# A condition that fails is not an error: start returns 0 and nothing runs.
mkdir -p "$root/run/nextpyp"
: > "$root/run/nextpyp/inhibit"
NPT_PERSONA=root npt_run -- systemctl start nextPYP
npt_rc 0 "start with a failed condition"
npt_run -- systemctl is-active nextPYP
npt_rc 3 "is-active after a start the condition skipped"
npt_run -- systemctl show -p ConditionResult --value nextPYP
npt_out_has no
rm "$root/run/nextpyp/inhibit"

# A start that fails: the unit is failed and systemctl says so.
: > "$NPT_MACHINE/apptainer/start-fails"
NPT_PERSONA=root npt_run -- systemctl start nextPYP
npt_rc 1 "start when the instance cannot start"
npt_out_has "Job for nextPYP.service failed because the control process exited with error code."
npt_run -- systemctl is-failed nextPYP
npt_rc 0 "is-failed after a failed start"
rm "$NPT_MACHINE/apptainer/start-fails"

# A site that ignores SIGTERM is killed after the grace period.
echo 1 > "$NPT_MACHINE/systemd/stop-grace"
: > "$NPT_MACHINE/site/ignore-term"
sed -i '/^ExecStop=/d' "$root/etc/systemd/system/nextPYP.service"
NPT_PERSONA=root npt_run -- systemctl daemon-reload
NPT_PERSONA=root npt_run -- systemctl start nextPYP
npt_rc 0 "start again"
npt_site_wait 5
NPT_PERSONA=root npt_run -- systemctl stop nextPYP
npt_rc 0 "stop of a site that ignores SIGTERM"
npt_eq "$(npt_site_answer)" "" "the website after a forced stop"
grep -q "ignored SIGTERM" "$NPT_MACHINE/site/events" || npt_fail "the site was not asked before it was killed"
rm "$NPT_MACHINE/site/ignore-term"
NPT_PERSONA=root npt_run -- systemctl disable nextPYP
npt_absent "$root/etc/systemd/system/multi-user.target.wants/nextPYP.service"

# ---- systemd: what old versions refuse ----------------------------------------------------
npt_unit fetch.service << EOF
[Service]
Type=oneshot
Restart=on-failure
ExecStart=/usr/bin/true
EOF
NPT_PERSONA=root npt_run -- systemctl start fetch
npt_rc 0 "a oneshot unit with Restart=on-failure on systemd 252"
echo 239 > "$NPT_MACHINE/systemd/version"
NPT_PERSONA=root npt_run -- systemctl daemon-reload
npt_run -- systemctl show -p LoadState --value fetch
npt_out_has bad-setting
NPT_PERSONA=root npt_run -- systemctl start fetch
npt_rc 1 "a oneshot unit with Restart=on-failure on systemd 239"
npt_out_has "has a bad unit file setting"

npt_unit odd.service << EOF
[Service]
ExecStart=/usr/bin/true
ProtectSystem=strict
EOF
NPT_PERSONA=root npt_run -- systemctl start odd
npt_rc 97 "a unit with a directive the model does not know"
npt_forget_unmodelled

# ---- a damaged container is refused -------------------------------------------------------
printf 'half a download' > "$install_dir/broken.sif"
npt_run -- apptainer instance start "$install_dir/broken.sif" x
npt_rc 255 "instance start of a damaged image"
npt_out_has "image format not recognized"
npt_run -- apptainer exec --bind /nowhere/at/all:/mnt "$install_dir/one.sif" true
npt_rc 255 "exec with a bind whose source is missing"
npt_out_has "mount source /nowhere/at/all doesn't exist"
npt_run -- apptainer exec "$install_dir/one.sif" java -version
npt_rc 97 "exec of a command the test did not provide"
npt_forget_unmodelled
printf '#!/bin/bash\necho "java in $NPT_IMAGE: $*"\n' > "$NPT_MACHINE/apptainer/exec/java"
chmod +x "$NPT_MACHINE/apptainer/exec/java"
npt_run -- apptainer exec --no-home "$install_dir/one.sif" java -version
npt_rc 0 "exec of a command the test provided"
npt_out_has "java in $install_dir/one.sif: -version"

# ---- squeue ---------------------------------------------------------------------------------
printf '101|alice|R|align|gpu\n102|bob|PD|refine|cpu\n103|alice|CG|done|cpu\n' > "$NPT_MACHINE/slurm/jobs"
npt_run -- squeue -h -t R,PD
npt_rc 0 "squeue"
npt_eq "$(wc -l < "$NPT_OUT")" 2 "running and pending jobs"
npt_run -- squeue -h -u alice -o '%i %T'
npt_eq "$(tr '\n' ';' < "$NPT_OUT")" "101 RUNNING;103 COMPLETING;" "squeue with a format"
echo down > "$NPT_MACHINE/slurm/mode"
npt_run -- squeue -h -t R,PD
npt_rc 1 "squeue when the controller is down"
echo denied > "$NPT_MACHINE/slurm/mode"
npt_run -- squeue -h -u ghost
npt_rc 0 "squeue for an account it does not know"
npt_out_has "Invalid user"

# ---- every call was recorded ------------------------------------------------------------
npt_called root systemctl "stop nextPYP"
npt_called svc apptainer "instance stop nextPYP"

npt_kill_world
npt_done
