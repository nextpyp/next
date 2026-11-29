#!/usr/bin/env bash
# npt: tier=2 tags=admin needs=cli timeout=300
# The everyday commands in the binary: the maintenance flag, a manual database copy, and
# prune. Prune removes the previous compute container only when it can see that no job is
# running (unknown is not idle), never the container in use, and never the release a rollback
# returns to. (A5, A6)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

# ---- maintenance ---------------------------------------------------------------------------------
npt_core maintenance
npt_rc 0 "maintenance status"
npt_out_has "Maintenance is off."
npt_core maintenance on moving the storage
npt_rc 0 "maintenance on"
npt_exists "$INSTALL/maintenance"
npt_exists "$INSTALL/exec/maintenance"
npt_core maintenance status
npt_out_has "Maintenance is on. New jobs are refused."
npt_out_has "moving the storage"
npt_core maintenance off
npt_rc 0 "maintenance off"
npt_absent "$INSTALL/maintenance"
npt_absent "$INSTALL/exec/maintenance"
npt_core maintenance sideways
npt_rc 2 "an unknown maintenance action"
# A flag that cannot be removed is said: the website would keep refusing jobs.
npt_core maintenance on
chmod 555 "$INSTALL/exec"
npt_core maintenance off
npt_rc 1 "maintenance off when the website's flag cannot be removed"
npt_out_has "Maintenance is still on."
npt_out_has "could not remove $INSTALL/exec/maintenance"
chmod 755 "$INSTALL/exec"
npt_core maintenance off
npt_rc 0 "maintenance off once it can be removed"
npt_absent "$INSTALL/exec/maintenance"
npt_absent "$INSTALL/maintenance"

# ---- backup-db -----------------------------------------------------------------------------------
npt_core backup-db
npt_rc 0 "backup-db while the website runs"
npt_out_has "The website is running."
copy=$(npt_last "$INSTALL"/local/db.manual-*)
npt_eq "$(cat "$copy/rows")" "rows of 1.0.0" "the database copy"
npt_core backup-db "$copy"
npt_rc 8 "backup-db onto an existing directory"
npt_out_has "already exists"
npt_core backup-db "$NPT_W/elsewhere"
npt_rc 0 "backup-db to a named directory"
npt_eq "$(cat "$NPT_W/elsewhere/rows")" "rows of 1.0.0" "the named database copy"
ls -d "$INSTALL"/local/*.partial "$NPT_W"/*.partial > /dev/null 2>&1 && npt_fail "a partial copy was left behind"

# ---- prune ---------------------------------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade"
npt_install_on 2.0.0 running
npt_exists "$CONTAINERS/pyp-1.0.0.sif"
old_release=$(basename "$(ls -d "$INSTALL"/releases/1.0.0-*)")

npt_core prune
npt_rc 0 "prune, reporting"
npt_out_has "old container kept: pyp-1.0.0.sif"
npt_exists "$CONTAINERS/pyp-1.0.0.sif"

# A job is still running: nothing goes.
# The website asks as its own account. Where that may not write in the install (the owner is
# another account), it says who removes the container instead of failing on the lock.
chmod 555 "$INSTALL"
npt_core prune --when-idle
chmod 755 "$INSTALL"
npt_rc 0 "prune --when-idle by an account that may not write in the install"
npt_out_has "cannot remove files of the install"
npt_out_has "Nothing removes the previous container on its own here"
npt_exists "$CONTAINERS/pyp-1.0.0.sif"

npt_site_two_jobs
npt_core prune --when-idle
npt_rc 0 "prune --when-idle with jobs"
npt_out_has "2 jobs are still active. Nothing was deleted."
npt_exists "$CONTAINERS/pyp-1.0.0.sif"

# Jobs cannot be seen: not idle.
echo "not a report" | npt_site_jobs
echo down > "$NPT_MACHINE/slurm/mode"
npt_core prune --when-idle
npt_rc 0 "prune --when-idle when jobs cannot be seen"
npt_out_has "Jobs cannot be seen, so this install is treated as not idle."
npt_exists "$CONTAINERS/pyp-1.0.0.sif"
echo ok > "$NPT_MACHINE/slurm/mode"

# Idle: every old container goes, with an unfinished download and the code of a release that is
# gone; the container in use and the rollback release stay.
npt_site_jobs < /dev/null
: > "$CONTAINERS/pyp-0.5.0.sif"
: > "$CONTAINERS/pyp-testing.sif"
mkdir -p "$CONTAINERS/.staging/0.9.0"
: > "$CONTAINERS/.staging/0.9.0/pyp.sif.partial"
mkdir -p "$CONTAINERS/pyp-code-0.5.0-000000000000/src"
chmod -R a-w "$CONTAINERS/pyp-code-0.5.0-000000000000"
npt_core prune
npt_out_has "old container kept: pyp-testing.sif"
npt_out_has "unfinished download kept: .staging"
npt_exists "$CONTAINERS/pyp-testing.sif"
npt_core prune --when-idle
npt_rc 0 "prune --when-idle with no jobs"
npt_out_has "deleted pyp-1.0.0.sif"
npt_out_has "deleted pyp-0.5.0.sif"
npt_out_has "deleted pyp-testing.sif"
npt_out_has "deleted .staging, an unfinished download"
npt_absent "$CONTAINERS/pyp-1.0.0.sif"
npt_absent "$CONTAINERS/pyp-1.0.0.sif.sha256"
npt_absent "$CONTAINERS/pyp-0.5.0.sif"
npt_absent "$CONTAINERS/pyp-testing.sif"
npt_absent "$CONTAINERS/.staging"
npt_absent "$CONTAINERS/pyp-code-0.5.0-000000000000"
npt_exists "$CONTAINERS/$(npt_container_two)"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" "$(npt_container_two)" "the compute container link after a prune"
npt_exists "$INSTALL/releases/$old_release/nextPYP.sif"
npt_install_on 2.0.0 running

# A release that is neither in use nor the rollback target goes with --force.
cp -a "$INSTALL/releases/$old_release" "$INSTALL/releases/0.5.0-000000000000"
npt_core prune
npt_out_has "older release kept: 0.5.0-000000000000"
npt_core prune --force
npt_rc 0 "prune --force"
npt_out_has "deleted release 0.5.0-000000000000"
npt_absent "$INSTALL/releases/0.5.0-000000000000"
npt_exists "$INSTALL/releases/$old_release/nextPYP.sif"
npt_core prune --force --when-idle
npt_rc 2 "prune with both modes"

npt_kill_world
npt_done
