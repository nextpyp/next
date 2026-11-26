#!/usr/bin/env bash
# npt: tier=2 tags=install,upgrade needs=cli timeout=360
# ./install on a directory that already holds nextPYP. With a version record it has nothing to
# do. Program files with no version record (an install from before the record existed) are
# refused, and --replace replaces them the way an upgrade does: the release is verified, the
# database is snapshotted while the website is down, the old files are kept as a release that
# rollback returns to, and config.toml and the data are not touched. (C1, C2)
# The local directory belongs to the service account, which need not be the install owner the
# command runs as after root splits it: the snapshot, and putting it back, are done by the root
# side as the owner of the local directory.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
command -v visudo > /dev/null 2>&1 || [ -x /usr/sbin/visudo ] || npt_skip "visudo is not installed on this machine"
npt_install_world
npt_installer_release
me=$(/usr/bin/id -un)
root=$NPT_MACHINE/root
as_root() {
	NPT_PERSONA=root PYP_ADMIN=$me PYP_USER=$me PYP_ALLOW_LOGIN_SERVICE=true npt_installer "$@"
}

# ---- an install with a version record: nothing to do --------------------------------------------
as_root --non-interactive
npt_rc 0 "./install on an installed tree"
npt_out_has "nextPYP is already installed. Nothing to do."

# ---- program files and no version record: refused ---------------------------------------------------
# As such an install has it: the folders are named in config.toml.
printf "localDir = '%s'\nsharedDir = '%s'\nsharedExecDir = '%s'\n" \
	"$INSTALL/local" "$INSTALL/shared" "$INSTALL/exec" >> "$INSTALL/config.toml"
mv "$INSTALL/installed.toml" "$NPT_W/installed.toml"
rm -f "${INSTALL:?}/exec/installed.toml"
as_root --non-interactive
npt_rc 8 "./install on program files with no version record"
npt_out_has "This folder already has an older nextPYP installation."
npt_out_has "./install --replace"
npt_eq "$(npt_site_label)" web-1.0.0 "the website after a refused install"

# ---- --replace -----------------------------------------------------------------------------------------
cp "$INSTALL/config.toml" "$NPT_W/config.before"
as_root --replace --yes
npt_rc 0 "./install --replace"
npt_out_has "Replacing the program files of the existing install."
npt_out_has "replaced the program files"
npt_install_on 2.0.0 running
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the replace"
cmp -s "$INSTALL/config.toml" "$NPT_W/config.before" || npt_fail "config.toml was changed by --replace"
grep -q "rows of 1.0.0" "$INSTALL/local/db/rows" || npt_fail "the database was lost"
ls -d "$INSTALL"/local/db.previous-* > /dev/null 2>&1 || npt_fail "no database snapshot was taken"
# Every step in local/ was asked of the root side, which did it as the owner of local/: the
# owner half of the command never works there itself, even where the two accounts are one.
log=$(npt_last "$INSTALL"/logs/install-*.log)
for work in "snap-measure" "snap-take" "snap-commit"; do
	grep -q "root side: as-service $work" "$log" || npt_fail "the snapshot step $work was not done by the root side: $(grep 'root side' "$log" | tr '\n' ';')"
done
grep -qx "state=done" "$INSTALL"/local/.snapshot-state/db.previous-* || npt_fail "the snapshot of a finished replace is not marked done"
# The old files are a release of their own.
old=
for kept in "$INSTALL"/releases/*; do
	case "$kept" in
		*/2.0.0-*) ;;
		*) [ -e "$kept" ] && old=$kept && break ;;
	esac
done
[ -n "$old" ] || npt_fail "the old program files were not kept as a release"
grep -q "NPT-IMAGE web-1.0.0" "$old/nextPYP.sif" || npt_fail "the kept release is not the old website"
# The system now runs the launcher, and the unit is the installer's.
grep -q "^exec '$INSTALL/nextpyp' " "$root/usr/bin/nextpyp" || npt_fail "the launcher was not installed"
grep -qx "ExecStart=$root/usr/bin/nextpyp start" "$root/etc/systemd/system/nextPYP.service" || npt_fail "the unit was not rewritten"
npt_eq "$(npt_installed backend)" systemd "the recorded backend"
# While the releases were switched the unit was held off, and it is free again now.
[ -d "$root/run/nextpyp" ] || npt_fail "the unit was never held off during the switch"
npt_absent "$root/run/nextpyp/inhibit"
npt_not_called sudo

# ---- and back, with the database from before ----------------------------------------------------------------
echo "rows written by 2.0.0" > "$INSTALL/local/db/rows"
NPT_PERSONA=root npt_core rollback --with-db
npt_rc 0 "rollback after a replace"
npt_eq "$(npt_site_label)" web-1.0.0 "the website after the rollback"
grep -q "rows of 1.0.0" "$INSTALL/local/db/rows" || npt_fail "the database snapshot was not put back: $(cat "$INSTALL/local/db/rows")"
grep -q "rows written by 2.0.0" "$INSTALL"/local/db.failed-*/rows || npt_fail "the database of 2.0.0 was not kept aside"
log=$(npt_last "$INSTALL"/logs/rollback-*.log)
grep -q "root side: as-service snap-restore db.previous-" "$log" || npt_fail "the database was not put back by the root side"

npt_kill_world
npt_done
