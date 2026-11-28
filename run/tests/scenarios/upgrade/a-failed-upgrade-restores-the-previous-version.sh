#!/usr/bin/env bash
# npt: tier=2 tags=upgrade needs=cli timeout=300
# An upgrade that cannot finish leaves the site as it was, by itself:
#   - the new containers do not run: stopped before the website is touched;
#   - the website cannot be stopped: nothing was changed;
#   - the new version starts and never answers: the previous release AND the database from
#     before the upgrade are put back, and what the new version wrote is kept aside;
#   - the same with no snapshot: nothing automatic touches the database; a person chooses.
# (A2, B3, B4, B5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
npt_test
npt_install_world
npt_dist_world
npt_release_two
me=$(/usr/bin/id -un)

stops() { grep -c " stopped" "$NPT_MACHINE/site/events" || true; }

# ---- the new website container does not run -------------------------------------------------
printf '#!/bin/bash\necho "java: cannot execute binary file" >&2\nexit 126\n' > "$NPT_MACHINE/apptainer/exec/java"
npt_core upgrade 2.0.0
npt_rc 6 "upgrade when the new website container does not run"
npt_out_has "The new website container did not run."
npt_out_has "Nothing was changed"
npt_eq "$(stops)" 0 "times the website was stopped"
npt_install_on 1.0.0 running
npt_eq "$(npt_site_label)" web-1.0.0 "the website after a refused upgrade"
printf '#!/bin/bash\necho "openjdk version 17"\n' > "$NPT_MACHINE/apptainer/exec/java"

# ---- the new version cannot read this install's config.toml -----------------------------------
# (A release that needs a setting the file lacks: it used to show only after the switch.)
cat > "$NPT_MACHINE/apptainer/exec/java" << 'EOF'
#!/bin/bash
case "${!#}" in
	start-settings) echo "TomlParseException: missing key: slurm.templatesDir" >&2; exit 1 ;;
	*) echo "openjdk version 17" ;;
esac
EOF
npt_core upgrade 2.0.0
npt_rc 6 "upgrade when the new version cannot read config.toml"
npt_out_has "Version 2.0.0 cannot read this install's config.toml."
npt_out_has "missing key: slurm.templatesDir"
npt_out_has "Nothing was changed"
npt_eq "$(stops)" 0 "times the website was stopped"
npt_install_on 1.0.0 running
npt_eq "$(npt_site_label)" web-1.0.0 "the website after an upgrade refused for its configuration"
printf '#!/bin/bash\necho "openjdk version 17"\n' > "$NPT_MACHINE/apptainer/exec/java"

# ---- the website cannot be stopped ------------------------------------------------------------
rm "$NPT_MACHINE/sudo/policy.$me"
npt_core upgrade 2.0.0
npt_rc 3 "upgrade when the website cannot be stopped"
npt_out_has "Could not stop nextPYP."
npt_out_has "Nothing was replaced."
npt_eq "$(stops)" 0 "times the website was stopped"
npt_install_on 1.0.0 running
echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"

# ---- the new version starts and never answers -------------------------------------------------
: > "$NPT_MACHINE/site/never-listen.web-2.0.0"
npt_core upgrade 2.0.0
npt_rc 7 "upgrade when the new version never answers"
npt_out_has "started, but the website did not answer"
npt_out_has "its database are back as they were before the upgrade"
npt_install_on 1.0.0 running
npt_eq "$(npt_site_label)" web-1.0.0 "the website after the automatic rollback"
npt_eq "$(cat "$INSTALL/local/db/rows")" "rows of 1.0.0" "the database after the automatic rollback"
grep -q "migrated by 2.0.0" "$INSTALL"/local/db.failed-2.0.0-*/rows || npt_fail "what the new version wrote to the database was not kept aside"
npt_eq "$(cat "$INSTALL/workflows/tutorial.toml")" "steps = 1" "an unedited workflow after the automatic rollback"
grep -q "outcome=rolled-back" "$INSTALL"/.np/txn/history/* || npt_fail "the history does not record the rollback"
rm -rf "$INSTALL"/local/db.failed-*

# ---- the same, with no snapshot: a person decides ------------------------------------------
PYP_BACKUP_DB=false npt_core upgrade 2.0.0
npt_rc 7 "upgrade with no snapshot when the new version never answers"
npt_out_has "cannot be finished or undone automatically"
npt_out_has "nextpyp recover --forward"
npt_out_has "nextpyp recover --back --accept-migrated-db"
npt_exists "$INSTALL/.np/txn/active"
grep -q "migrated by 2.0.0" "$INSTALL/local/db/rows" || npt_fail "the test expected the new version to have changed the database"
# Nothing else may change the install until that is resolved.
npt_core upgrade 2.0.0
npt_rc 8 "another upgrade while one is unresolved"
npt_out_has "Run: nextpyp recover"
npt_core recover
npt_rc 8 "recover with no choice"
npt_out_has "Choose one of the commands below"
npt_exists "$INSTALL/.np/txn/active"
npt_core recover --back --accept-migrated-db
npt_rc 0 "recover --back --accept-migrated-db"
npt_install_on 1.0.0 running
grep -q "migrated by 2.0.0" "$INSTALL/local/db/rows" || npt_fail "the database was not kept as the person chose"

# ---- the choice to keep the new version -------------------------------------------------------
printf 'rows of 1.0.0\n' > "$INSTALL/local/db/rows"
PYP_BACKUP_DB=false npt_core upgrade 2.0.0
npt_rc 7 "upgrade with no snapshot, again"
rm "$NPT_MACHINE/site/never-listen.web-2.0.0"
NPT_PERSONA=root npt_run -- systemctl restart nextPYP
npt_core recover --forward
npt_rc 0 "recover --forward"
npt_install_on 2.0.0 running
npt_eq "$(npt_site_label)" web-2.0.0 "the website after recover --forward"

# ---- a recover with nothing to recover --------------------------------------------------------
npt_core recover
npt_rc 0 "recover with nothing to do"
npt_out_has "Nothing to recover"

npt_kill_world
npt_done
