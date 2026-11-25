#!/usr/bin/env bash
# npt: tier=2 tags=upgrade,jobs needs=cli timeout=300
# What an upgrade does about running jobs is decided before anything stops, and "cannot tell"
# is never read as "none". Without a terminal the choice must be on the command line:
# --drain (refuse new jobs and wait), --wait-for-jobs, or --no-wait; a wait needs --timeout.
# A drain turns maintenance on and off again itself, and leaves an operator's own maintenance
# flag alone. (A6, F5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

untouched() { # what
	npt_eq "$(npt_site_label)" web-1.0.0 "the website after $1"
	npt_eq "$(npt_installed version)" 1.0.0 "the recorded version after $1"
	npt_absent "$INSTALL/.np/txn/active"
	if grep -q "stopped" "$NPT_MACHINE/site/events"; then
		npt_fail "the website was stopped by $1"
	fi
}

npt_site_two_jobs

# ---- no choice, no terminal: refused -------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 8 "an upgrade over running jobs with no choice"
npt_out_has "2 nextPYP jobs are still running or queued."
npt_out_has "Refusing to stop the website while jobs may be running."
npt_out_has "--drain --timeout 2h"
untouched "a refused upgrade"
npt_absent "$INSTALL/maintenance"

# ---- a wait must have an end -----------------------------------------------------------------------
npt_core upgrade 2.0.0 --wait-for-jobs
npt_rc 8 "--wait-for-jobs with no timeout and no terminal"
npt_out_has "Refusing to wait for jobs with no timeout."
untouched "a wait with no timeout"

npt_core upgrade 2.0.0 --drain --no-wait
npt_rc 2 "two job choices at once"

# ---- the drain runs out of time: nothing stopped, maintenance off again ------------------------------
npt_core upgrade 2.0.0 --drain --timeout 1s
npt_rc 8 "a drain that ran out of time"
npt_out_has "Maintenance is on: new jobs are refused until the upgrade ends."
npt_out_has "2 jobs were still running after"
untouched "a drain that ran out of time"
npt_absent "$INSTALL/maintenance"
npt_absent "$INSTALL/exec/maintenance"

# An operator's own maintenance flag is not this command's to clear.
npt_core maintenance on disk work
npt_rc 0 "maintenance on"
npt_core upgrade 2.0.0 --drain --timeout 1s
npt_rc 8 "a drain that ran out of time, under the operator's maintenance"
npt_exists "$INSTALL/maintenance"
grep -q "disk work" "$INSTALL/maintenance" || npt_fail "the operator's maintenance reason was replaced"
npt_core maintenance off
npt_rc 0 "maintenance off"

# ---- the jobs end during the drain: the upgrade goes on ----------------------------------------------
(
	for _ in $(seq 100); do
		if [ -e "$INSTALL/exec/maintenance" ]; then
			: > "$NPT_W/saw-maintenance"
			break
		fi
		sleep 0.1
	done
	sleep 1
	npt_site_jobs < /dev/null
) &
watcher=$!
npt_core upgrade 2.0.0 --drain --timeout 60s
npt_rc 0 "an upgrade whose drain completed"
wait "$watcher"
npt_out_has "No running or queued jobs remain."
npt_out_has "nextPYP 2.0.0 is installed (previous: 1.0.0)."
npt_exists "$NPT_W/saw-maintenance"
npt_install_on 2.0.0 running

# ---- jobs that cannot be seen are not "no jobs" --------------------------------------------------------
npt_core rollback
npt_rc 0 "rollback"
npt_install_on 1.0.0 running
: > "$NPT_MACHINE/site/events"
echo "the website's report in a form this program does not know" | npt_site_jobs
echo down > "$NPT_MACHINE/slurm/mode"
npt_core upgrade 2.0.0
npt_rc 8 "an upgrade when jobs cannot be seen"
npt_out_has "Cannot see whether nextPYP jobs are running"
npt_out_has "Refusing to stop the website while jobs may be running."
untouched "an upgrade that could not see jobs"

# squeue answers: its count is used, and it is not zero.
echo ok > "$NPT_MACHINE/slurm/mode"
printf '101|alice|R|align|gpu\n102|bob|PD|refine|gpu\n103|bob|CG|done|gpu\n' > "$NPT_MACHINE/slurm/jobs"
npt_core upgrade 2.0.0
npt_rc 8 "an upgrade with jobs only squeue can see"
npt_out_has "2 running or queued SLURM jobs on this machine."
untouched "an upgrade with jobs in squeue"

# ---- --no-wait is the operator's decision ----------------------------------------------------------------
npt_core upgrade 2.0.0 --no-wait
npt_rc 0 "upgrade --no-wait"
npt_out_has "Continuing without waiting (--no-wait)."
npt_install_on 2.0.0 running

npt_kill_world
npt_done
