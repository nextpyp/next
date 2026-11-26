#!/usr/bin/env bash
# npt: tier=3 tags=real,install,upgrade,nfs needs=root,cli timeout=1200
# The storage of the install (local/, shared/, sharedExec/) on an NFS export with root_squash,
# where root is "nobody": it can neither write in the accounts' folders nor read those closed
# to others. Everything the installer, an upgrade, a rollback and the everyday commands do
# there must be done as the account that owns the folder, or it fails.
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
. "$NPT_ROOT/lib/real.sh"
npt_test
npt_real_world
echo 8080 > "$NPT_MACHINE/site/port"
SITE_PORT=8080
mountpoint -q /mnt/npt-nfs || mount -t nfs -o vers=4.2,sync 127.0.0.1:/srv/npt-export /mnt/npt-nfs \
	|| npt_fail "could not mount the root-squashed export"
STORAGE=/mnt/npt-nfs/npt-$NPT_WORLD
# Root really is nobody there.
if touch /mnt/npt-nfs/.root-probe 2> /dev/null && [ "$(stat -c %U /mnt/npt-nfs/.root-probe)" = root ]; then
	npt_fail "the export does not squash root"
fi
rm -f /mnt/npt-nfs/.root-probe

npt_real_install
npt_rc 0 "sudo ./install with the storage on a root-squashed export"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the install"
npt_owned_by "$STORAGE/local/db" "$SVC" "the database"
npt_owned_by "$STORAGE/sharedExec/config.toml" "$OWNER" "config.toml"
runuser -u "$SVC" -- sh -c "echo 'rows of 2.0.0' > '$STORAGE/local/db/rows'"

npt_real_release_three
PYP_DIST=$DIST3 npt_as root upgrade 3.0.0 --yes
npt_rc 0 "sudo nextpyp upgrade 3.0.0 on a root-squashed export"
npt_eq "$(npt_site_label)" web-3.0.0 "the website after the upgrade"
npt_owned_by "$STORAGE/local/db.previous-2.0.0" "$SVC" "the database snapshot"

npt_as root rollback --with-db
npt_rc 0 "sudo nextpyp rollback --with-db on a root-squashed export"
npt_eq "$(npt_site_label)" web-2.0.0 "the website after the rollback"
grep -q "rows of 2.0.0" "$STORAGE/local/db/rows" || npt_fail "the database was not put back"

# Everyday commands under sudo, on files root may not write.
npt_as root config set web.port 8080
npt_rc 0 "sudo nextpyp config set on a root-squashed export"
npt_owned_by "$STORAGE/sharedExec/config.toml" "$OWNER" "config.toml after sudo config set"
npt_as root maintenance on testing
npt_rc 0 "sudo nextpyp maintenance on"
npt_owned_by "$STORAGE/sharedExec/maintenance" "$OWNER" "the website's maintenance flag"
npt_as root maintenance off
npt_rc 0 "sudo nextpyp maintenance off"
npt_absent "$STORAGE/sharedExec/maintenance"
npt_as root backup-db
npt_rc 0 "sudo nextpyp backup-db on a root-squashed export"
for copy in "$STORAGE"/local/db.manual-*; do
	npt_owned_by "$copy" "$SVC" "the database copy"
done

npt_done
