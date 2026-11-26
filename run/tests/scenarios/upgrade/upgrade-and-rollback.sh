#!/usr/bin/env bash
# npt: tier=2 tags=upgrade needs=cli timeout=240
# The whole road, with a real stand-in website on the fake machine: an install from before the
# releases layout is upgraded by the nextpyp binary, and rolled back.
#
# After the upgrade the website runs the new release's image, every top-level name resolves
# into `current`, the database was snapshotted while the site was down, edited workflow files
# were kept, and the old files are still there as a release of their own. The rollback puts
# the old release and (when asked) the old database back.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two

npt_eq "$(npt_site_label)" web-1.0.0 "the website before the upgrade"
echo "steps = 1 # my change" > "$INSTALL/workflows/edited.toml"
echo "mine = true" > "$INSTALL/workflows/own.toml"

# ---- looking changes nothing ----------------------------------------------------------------
before=$(npt_tree_digest "$INSTALL")
npt_core upgrade 2.0.0 --dry-run
npt_rc 0 "upgrade --dry-run"
npt_out_has "Nothing was changed."
npt_core upgrade 2.0.0 --check
npt_rc 0 "upgrade --check"
npt_out_has "installed: 1.0.0"
npt_eq "$(npt_tree_digest "$INSTALL")" "$before" "the install after --dry-run and --check"

# ---- prefetch touches nothing that runs ------------------------------------------------------
# Under the strict umask sudo keeps from a hardened account: what the website's account runs
# must still be readable by it.
umask 077
npt_core upgrade 2.0.0 --prefetch
umask 022
npt_rc 0 "upgrade --prefetch"
for fetched in "$INSTALL"/releases/2.0.0-*; do
	mode=$(stat -c %a "$fetched")
	npt_eq "${mode: -3}" 755 "the permission bits of a release fetched under umask 077"
done
npt_out_has "The website was not touched."
npt_eq "$(npt_site_label)" web-1.0.0 "the website after a prefetch"
npt_eq "$(npt_installed version)" 1.0.0 "the recorded version after a prefetch"
npt_eq "$(readlink "$CONTAINERS/pyp.sif")" pyp-1.0.0.sif "the compute container link after a prefetch"
ls -d "$INSTALL"/releases/2.0.0-* > /dev/null 2>&1 || npt_fail "the release was not fetched into releases/"
npt_exists "$CONTAINERS/$(npt_container_two)"
grep -q "stopped" "$NPT_MACHINE/site/events" && npt_fail "the website was stopped by a prefetch"

# ---- the upgrade ------------------------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade"
npt_out_has "[1/9]"
npt_out_has "[9/9] Wait for the website to answer"
npt_out_has "nextPYP 2.0.0 is installed (previous: 1.0.0)."
npt_out_has "Kept your edits in workflows/edited.toml."
npt_install_on 2.0.0 running
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the upgrade"
npt_eq "$(npt_installed previousVersion)" 1.0.0 "the recorded previous version"
# The database: snapshotted while the site was down, then migrated by the new version.
npt_eq "$(cat "$INSTALL/local/db.previous-1.0.0/rows")" "rows of 1.0.0" "the database snapshot"
grep -q "migrated by 2.0.0" "$INSTALL/local/db/rows" || npt_fail "the new version did not start on the live database"
# Workflows: an unedited file follows the release, an edited one is kept, an own one is left.
npt_eq "$(cat "$INSTALL/workflows/tutorial.toml")" "steps = 2" "an unedited workflow"
npt_eq "$(cat "$INSTALL/workflows/edited.toml")" "steps = 1 # my change" "an edited workflow"
npt_eq "$(cat "$INSTALL/workflows/edited.toml.new")" "steps = 2" "the release's copy of an edited workflow"
npt_eq "$(cat "$INSTALL/workflows/new.toml")" "steps = 2" "a workflow new in the release"
npt_eq "$(cat "$INSTALL/workflows/own.toml")" "mine = true" "a workflow the site added"
# The old files are a release of their own, and the launcher finds the new script.
ls -d "$INSTALL"/releases/1.0.0-* > /dev/null 2>&1 || npt_fail "the old files were not kept as a release"
npt_run -- "$INSTALL/nextpyp" hello
npt_out_has "stand-in nextpyp: hello"
grep -q "nextpyp 2.0.0: hello" "$INSTALL/dispatcher.log" || npt_fail "the launcher did not run the new release's script: $(tail -n 2 "$INSTALL/dispatcher.log")"
grep -q "here=$INSTALL)" "$INSTALL/dispatcher.log" || npt_fail "the launcher did not tell the script where the install is"
# A transcript, with no escape codes in it.
transcript=$(npt_last "$INSTALL"/logs/upgrade-*.log)
grep -q "nextPYP 2.0.0 is installed" "$transcript" || npt_fail "the transcript does not hold the result"
if grep -q $'\x1b\|\r' "$transcript"; then
	npt_fail "the transcript holds escape codes"
fi

# ---- the same again: nothing to do -------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade to the installed release"
npt_out_has "already installed and verified; nothing to do"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after an upgrade that had nothing to do"

# ---- rollback, with the database -----------------------------------------------------------------
npt_core rollback --with-db
npt_rc 0 "rollback --with-db"
npt_out_has "Rolled back to nextPYP 1.0.0"
npt_install_on 1.0.0 running
npt_eq "$(npt_site_label)" web-1.0.0 "the website after the rollback"
npt_eq "$(cat "$INSTALL/local/db/rows")" "rows of 1.0.0" "the database after rollback --with-db"
grep -q "migrated by 2.0.0" "$INSTALL"/local/db.failed-2.0.0-*/rows || npt_fail "the database the newer version wrote was not kept aside"
npt_eq "$(npt_installed previousVersion)" "" "the previous version after a rollback"
npt_core rollback
npt_rc 8 "a second rollback"
npt_out_has "No previous version is recorded"

# ---- and forward again -----------------------------------------------------------------------------
npt_core upgrade 2.0.0
npt_rc 0 "upgrade again after the rollback"
npt_install_on 2.0.0 running

npt_kill_world
npt_done
