#!/usr/bin/env bash
# npt: tier=2 tags=admin,doctor needs=cli timeout=360
# The everyday commands of an installed nextPYP, in the binary: doctor (which only looks, and
# never repairs or completes anything), config (comments kept, values checked, a backup made,
# secrets never printed), check, logs, the support bundle (redacted), and linked users.
# (B1, doctor no longer repairs)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world
DATA=$(npt_permanent_dir data)
mkdir -p "$DATA/microscope"
me=$(/usr/bin/id -un)
npt_installer --non-interactive
npt_rc 0 "./install"
config=$INSTALL/sharedExec/config.toml
np() { npt_run --timeout 120 -- "$INSTALL/lib/nextpyp-core" --color=never "$1" --here "$INSTALL" "${@:2}"; }

# ---- doctor: a healthy install ---------------------------------------------------------------------
np doctor -v
npt_rc 0 "doctor on a fresh install"
npt_out_has "doctor: ok"
npt_out_has "version: 2.0.0"
npt_out_has "release: 2.0.0-"
npt_out_has "compute container: $(npt_container_two)"
npt_out_has "website: not running"

# ---- doctor names what is wrong, and changes nothing ---------------------------------------------------
chmod 755 "$INSTALL/local/logs"
mv "$CONTAINERS/pyp.sif" "$NPT_W/pyp.sif.link"
mkdir -p "$INSTALL/.np/txn"
relid=$(basename "$(readlink "$INSTALL/current")")
printf 'format=1\nid=t1\nkind=upgrade\nengine=%s\nowner_pid=4000000\nowner_host=%s\nowner_boot=x\nowner_start=x\nfrom=%s\nto=later\nfrom_version=2.0.0\nto_version=3.0.0\nctr_from=\nctr_to=\nphase=SWITCHING\nbackend=direct\nservice_was_running=false\nmaint_by_txn=false\nsnapshot=\n' \
	"$relid" "$(cat /proc/sys/kernel/hostname)" "$relid" > "$INSTALL/.np/txn/active"
before=$(npt_tree_digest "$INSTALL")
np doctor
npt_rc 3 "doctor on an install with three problems"
npt_out_has "doctor: problems found"
npt_out_has "PROBLEM: $INSTALL/local/logs is readable by everyone"
npt_out_has "PROBLEM: The compute container is not installed"
npt_out_has "did not finish (it stopped at SWITCHING). Run: nextpyp recover"
npt_out_lacks "version: 2.0.0"
npt_eq "$(npt_tree_digest "$INSTALL")" "$before" "the install after doctor looked at an unfinished upgrade"
rm -f "${INSTALL:?}/.np/txn/active"
mv "$NPT_W/pyp.sif.link" "$CONTAINERS/pyp.sif"
chmod 750 "$INSTALL/local/logs"

# ---- a data folder -------------------------------------------------------------------------------------
np doctor --path "$DATA/microscope"
npt_rc 3 "doctor --path for a folder that is not open to the containers"
npt_out_has "is not in pyp.binds"
np config add pyp.binds "$DATA/microscope"
npt_rc 0 "config add pyp.binds"
npt_out_has "restart required: nextpyp restart"
np doctor --path "$DATA/microscope" -v
npt_rc 0 "doctor --path once the folder is in pyp.binds"
npt_out_has "is open to the containers through $DATA/microscope"

# ---- config --------------------------------------------------------------------------------------------
np config get web.auth
npt_rc 0 "config get"
npt_out_has '"none"'
np config set web.auth login
npt_rc 0 "config set"
grep -qx 'auth = "login"' "$config" || npt_fail "the value was not written: $(grep auth "$config")"
grep -q "^# fast storage for temporary files" "$config" || npt_fail "a comment was lost"
grep -q "^binds = \[ '$DATA/microscope' \]" "$config" || npt_fail "the list was not kept: $(grep binds "$config")"
ls "$INSTALL"/sharedExec/config.toml.bak-* > /dev/null 2>&1 || npt_fail "no backup of config.toml was made"
sum=$(sha256sum < "$config")
np config set web.port eighty
npt_rc 2 "config set with a value of the wrong kind"
np config set web.auht login
npt_rc 2 "config set with a misspelt key"
npt_out_has "Did you mean: web.auth"
np config add pyp.binds /etc
npt_rc 8 "config add of a system directory"
np config set web.auth
npt_rc 2 "config set with no value"
npt_eq "$(sha256sum < "$config")" "$sum" "config.toml after four refused changes"
np config validate
npt_rc 0 "config validate"
npt_out_has "configuration is valid"
np config show
npt_rc 0 "config show"
npt_out_has "web.auth"
npt_out_has "(default)"
# A secret is never printed, and a file that holds one should not be world-readable.
np config set web.sendmail "/usr/sbin/sendmail -t hunter2"
npt_rc 0 "config set of a secret"
npt_out_has "contains a secret and is readable by everyone"
np config get web.sendmail
npt_out_has "(secret)"
npt_out_lacks "hunter2"
np config show
npt_out_lacks "hunter2"
np doctor
npt_rc 3 "doctor with a world-readable secret"
npt_out_has "contains a secret and is readable by everyone"
chmod 640 "$config" "$INSTALL"/sharedExec/config.toml.bak-*
np doctor
npt_rc 0 "doctor once the secret is private"
np check
npt_rc 0 "check"
npt_out_has "nextPYP seems to be fine"
np status
npt_rc 0 "status"
npt_out_has "compute container: $(npt_container_two)"
npt_out_has "website: stopped"
npt_out_has "free space:"
# A configuration that cannot work is found before a running website would be stopped.
cp -p "$config" "$NPT_W/config.good"
sed -i "s/^\[web\]\$/[web]\nport = 'eighty'/" "$config"
np restart
npt_rc 7 "restart with a configuration that is not valid"
npt_out_has "web.port must be an integer"
npt_out_has "The running website was not restarted."
np doctor
npt_rc 3 "doctor with a configuration that is not valid"
npt_out_has "PROBLEM: config.toml: web.port must be an integer"
cp -p "$NPT_W/config.good" "$config"
# A version record that cannot be read is reported, not a reason to say nothing.
cp "$INSTALL/installed.toml" "$NPT_W/installed.good"
echo "this is not a setting" >> "$INSTALL/installed.toml"
np doctor
npt_rc 3 "doctor with a version record that cannot be read"
npt_out_has "PROBLEM: installed.toml could not be read or parsed."
cp "$NPT_W/installed.good" "$INSTALL/installed.toml"

# ---- logs and the support bundle ---------------------------------------------------------------------------
np logs
npt_rc 0 "logs before the website ever started"
npt_out_has "No log at"
printf 'started\nsmtpPassword = hunter2\nproxy http://me:hunter2@proxy:3128/ used\n' > "$INSTALL/local/logs/micromon"
np logs
npt_rc 0 "logs"
npt_out_has "started"
npt_out_lacks "hunter2"
np logs nonsense
npt_rc 2 "logs with an unknown name"
np support-bundle
npt_rc 0 "support-bundle"
bundle=$(npt_last "$INSTALL"/support-*.tar.gz)
npt_eq "$(stat -c %a "$bundle")" 600 "the mode of the support bundle"
mkdir -p "$NPT_W/unpacked"
tar -C "$NPT_W/unpacked" -xzf "$bundle"
for file in doctor.txt config.toml installed.toml host.txt logs/website-micromon; do
	[ -f "$NPT_W/unpacked/bundle/$file" ] || npt_fail "the bundle has no $file: $(tar -tzf "$bundle" | tr '\n' ' ')"
done
if grep -rq "hunter2" "$NPT_W/unpacked"; then
	npt_fail "a secret is in the support bundle: $(grep -rl hunter2 "$NPT_W/unpacked" | tr '\n' ' ')"
fi
grep -q 'sendmail = "(redacted)"' "$NPT_W/unpacked/bundle/config.toml" || npt_fail "the secret was not redacted in the bundle"
npt_absent "$INSTALL/.support.$$"
if ls -d "$INSTALL"/.support.* > /dev/null 2>&1; then
	npt_fail "the support bundle left its work directory behind"
fi

# ---- the website's folders closed to this account -------------------------------------------------------------
# Where the install owner is not the website's account, local/ is not all theirs to read. Not
# being allowed to look is said: never "there is nothing", never a silent pass.
logs_mode=$(stat -c %a "$INSTALL/local/logs")
chmod 000 "$INSTALL/local/logs"
np logs
npt_rc 1 "logs that may not be read"
npt_out_has "Could not read $INSTALL/local/logs/micromon"
npt_out_has "sudo nextpyp logs"
np support-bundle
npt_rc 0 "support-bundle without the website logs"
npt_out_has "could not be read as $me"
chmod "$logs_mode" "$INSTALL/local/logs"
db_mode=$(stat -c %a "$INSTALL/local/db")
chmod 000 "$INSTALL/local/db"
np doctor
npt_rc 0 "doctor with a database it may not measure"
npt_out_has "doctor: no problems found, but not everything could be checked"
npt_out_has "the database size: du could not read all of $INSTALL/local/db"
npt_out_lacks "doctor: ok"
chmod "$db_mode" "$INSTALL/local/db"
# A setting saved on the Setup tab: applied only when the pending file can be removed after.
mkdir -p "$INSTALL/local/pending"
cp -p "$config" "$NPT_W/config.before-apply"
printf '# user = %s\n# time = now\nweb.port = 8099\n' "$me" > "$INSTALL/local/pending/config.toml"
chmod 555 "$INSTALL/local/pending"
PYP_YES=1 np config apply
npt_rc 8 "config apply when the pending file cannot be removed"
npt_out_has "Nothing applied: the pending file could not be removed afterwards."
cmp -s "$config" "$NPT_W/config.before-apply" || npt_fail "config.toml was changed by a refused apply"
chmod 755 "$INSTALL/local/pending"
PYP_YES=1 np config apply
npt_rc 0 "config apply"
npt_absent "$INSTALL/local/pending/config.toml"
grep -q "8099" "$config" || npt_fail "the pending setting was not applied"
cp -p "$NPT_W/config.before-apply" "$config"

# ---- linked users ----------------------------------------------------------------------------------------------
npt_account alice 5001
echo "nextpyp-users:970" >> "$NPT_MACHINE/groups"
echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"
mkdir -p "$NPT_MACHINE/root/usr/libexec/nextpyp"
cat > "$NPT_MACHINE/root/usr/libexec/nextpyp/user-processor" << 'EOF2'
#!/bin/bash
# stand-in helper: succeeds when it runs as the uid it was told to expect
[ "$1" = --expect-uid ] && [ "$(id -u)" = "$2" ]
EOF2
chmod +x "$NPT_MACHINE/root/usr/libexec/nextpyp/user-processor"
np user-add alice
npt_rc 8 "user-add without root"
npt_out_has "must be run as root"
NPT_PERSONA=root np user-add nobody-here
npt_rc 2 "user-add of an account that does not exist"
NPT_PERSONA=root np user-add root
npt_rc 8 "user-add root"
NPT_PERSONA=root np user-add alice
npt_rc 0 "user-add"
npt_out_has "Added user: alice"
grep -qx "nextpyp-users:alice" "$NPT_MACHINE/group-members" || npt_fail "alice was not added to the users group"
NPT_PERSONA=root np user-remove alice
npt_rc 0 "user-remove"
if grep -qx "nextpyp-users:alice" "$NPT_MACHINE/group-members"; then
	npt_fail "alice is still in the users group"
fi
NPT_PERSONA=root np upgrade-users
npt_rc 0 "upgrade-users in sudo mode"
npt_out_has "does nothing when web.userSwitch is sudo"

npt_kill_world
npt_done
