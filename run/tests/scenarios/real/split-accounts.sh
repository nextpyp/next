#!/usr/bin/env bash
# npt: tier=3 tags=real,install,upgrade needs=root,cli timeout=1200
# A system install whose program files belong to one account (npowner) and whose website runs
# as another (npsvc), on a real machine: the shape of bartesaghilab-10, where ./install
# --replace once failed because the snapshot of the database was attempted as the wrong account.
#
# Every step is run as root, the way an administrator runs it, and after every step each file
# belongs to the account of its side: the install directory, releases and sharedExec to the
# owner, local/ and shared/ to the website's account, and nothing in either to root.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
. "$NPT_ROOT/lib/real.sh"
npt_test
npt_real_world
# The stand-in website listens where a fresh config.toml says.
echo 8080 > "$NPT_MACHINE/site/port"
SITE_PORT=8080

# Each side belongs to its account, and root left nothing of its own.
sides_are_right() { # when
	npt_owned_by "$INSTALL/releases" "$OWNER" "the releases ($1)"
	npt_owned_by "$INSTALL/installed.toml" "$OWNER" "the version record ($1)"
	npt_owned_by "$STORAGE/sharedExec" "$OWNER" "sharedExec ($1)"
	npt_owned_by "$STORAGE/sharedExec/config.toml" "$OWNER" "config.toml ($1)"
	npt_owned_by "$STORAGE/local" "$SVC" "local ($1)"
	npt_owned_by "$STORAGE/local/db" "$SVC" "the database ($1)"
	npt_owned_by "$STORAGE/shared" "$SVC" "shared ($1)"
	npt_none_root_under "$INSTALL/releases" "the releases ($1)"
	npt_none_root_under "$INSTALL/logs" "the transcripts ($1)"
	npt_none_root_under "$INSTALL/.np" "the install's state ($1)"
	npt_none_root_under "$STORAGE/local" "local ($1)"
	npt_none_root_under "$STORAGE/sharedExec" "sharedExec ($1)"
}

# ---- the install ------------------------------------------------------------------------------
npt_real_install
npt_rc 0 "sudo ./install"
npt_out_has "System install: program files belong to $OWNER, the website runs as $SVC"
npt_out_has "Finished installing nextPYP 2.0.0."
grep -qx "User=$SVC" /etc/systemd/system/nextPYP.service || npt_fail "the unit does not run as $SVC"
systemctl is-active --quiet nextPYP || npt_fail "the website unit is not active: $(systemctl status nextPYP --no-pager | tail -n 5 | tr '\n' ';')"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the install"
[ -d "$NPT_MACHINE/apptainer/instances/$SVC/nextPYP" ] || npt_fail "the website's instance does not belong to $SVC: $(ls "$NPT_MACHINE/apptainer/instances")"
sides_are_right "after the install"
# Something for the snapshot to keep.
runuser -u "$SVC" -- sh -c "echo 'rows of 2.0.0' > '$STORAGE/local/db/rows'"

# ---- an upgrade, as root ------------------------------------------------------------------------
npt_real_release_three
PYP_DIST=$DIST3 npt_as root upgrade 3.0.0 --yes
npt_rc 0 "sudo nextpyp upgrade 3.0.0"
npt_eq "$(npt_site_label)" web-3.0.0 "the website after the upgrade"
snapshot=$STORAGE/local/db.previous-2.0.0
npt_owned_by "$snapshot" "$SVC" "the database snapshot"
grep -q "rows of 2.0.0" "$snapshot/rows" || npt_fail "the snapshot does not hold the database from before"
grep -q "migrated by 3.0.0" "$STORAGE/local/db/rows" || npt_fail "release 3.0.0 did not start on the database"
sides_are_right "after the upgrade"

# ---- back, with the database from before ----------------------------------------------------------
npt_as root rollback --with-db
npt_rc 0 "sudo nextpyp rollback --with-db"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the rollback"
if grep -q "migrated by 3.0.0" "$STORAGE/local/db/rows"; then
	npt_fail "the database was not put back: $(cat "$STORAGE/local/db/rows")"
fi
for aside in "$STORAGE"/local/db.failed-*; do
	npt_owned_by "$aside" "$SVC" "the database of 3.0.0, kept aside"
done
sides_are_right "after the rollback"

# ---- the command that failed on bartesaghilab-10 ----------------------------------------------------
npt_real_install --replace --yes
npt_rc 0 "sudo ./install --replace"
npt_out_lacks "so the database cannot be snapshotted"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after --replace"
sides_are_right "after --replace"

npt_done
