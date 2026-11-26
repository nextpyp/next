# shellcheck shell=bash
# Tier 3: the real machine. Sourced after npt.sh, dist.sh, install.sh and installer.sh, by tests
# with "tier=3 needs=root,cli tags=real" in their header.
#
# These tests run as root on a disposable guest prepared by run/tests/vm/prep-guest.sh, and
# change it: accounts, /etc/systemd/system, /etc/sudoers.d, /opt. They refuse to run anywhere
# else (/etc/npt-tier3 marks the guest). run/tests/vm/tier3.sh starts each run from a snapshot.
#
# Everything is real but the website and the compute container: root, the accounts and the
# ownership of every file, systemd, sudo, runuser, umask, NFS. apptainer is the stand-in of
# run/tests/fakes (prep-guest.sh puts it in /usr/bin), so "instance start" runs the stand-in
# website as the account that asked, and an image that account cannot read is refused. There
# is no SLURM.
#
# npt_real_world sets:
#   OWNER, SVC, ADMIN   npowner (install owner), npsvc (the website's account), npadmin
#   INSTALL             /opt/npt-<world>, the install directory
#   STORAGE             /mnt/data/npt-<world>, its storage (local/, shared/, sharedExec/)
#   DIST, DOWNLOAD      release 2.0.0 and its ./install (lib/installer.sh), served over HTTP
#   SITE_PORT           where the stand-in website listens

NPT_REAL_MACHINE=/var/lib/npt-machine

npt_real_world() {
	[ "$(id -u)" = 0 ] || npt_skip "tier 3 runs as root"
	[ -f /etc/npt-tier3 ] || npt_skip "not a tier-3 guest (run/tests/vm/prep-guest.sh): these tests change the machine"
	OWNER=npowner
	SVC=npsvc
	# shellcheck disable=SC2034 # read by the scenarios
	ADMIN=npadmin
	# The install owner reads the release and the scripts of this world: the split child of a
	# root command runs as that account.
	chmod 755 "$NPT_W"
	# TMPDIR of the test: the owner half of a split command writes its downloads there.
	chmod 1777 "$NPT_W/tmp"
	# The stand-in apptainer's machine: shared by every account, as the real tool's state is
	# per account (instances live under apptainer/instances/<account>).
	NPT_MACHINE=$NPT_REAL_MACHINE
	rm -rf "$NPT_MACHINE"
	mkdir -p "$NPT_MACHINE/apptainer/exec" "$NPT_MACHINE/apptainer/instances" "$NPT_MACHINE/site" "$NPT_MACHINE/slurm"
	chmod 1777 "$NPT_MACHINE/apptainer/instances" "$NPT_MACHINE/site"
	: > "$NPT_MACHINE/calls.log"
	: > "$NPT_MACHINE/unmodelled.log"
	chmod 666 "$NPT_MACHINE/calls.log" "$NPT_MACHINE/unmodelled.log"
	getent passwd | awk -F: '{ print $1 ":" $3 ":" $4 ":" $1 ":" $6 }' > "$NPT_MACHINE/accounts"
	export NPT_MACHINE NPT_REAL_PREFIXES=/
	# The containers "run": the website's command line (activejobs) and pyp.
	cat > "$NPT_MACHINE/apptainer/exec/java" << 'EOF'
#!/bin/bash
case "${!#}" in
	activejobs) echo "No nextPYP jobs are running." ;;
	*) echo "openjdk version 17 in $NPT_IMAGE" ;;
esac
EOF
	printf '#!/bin/bash\necho "pyp in $NPT_IMAGE"\n' > "$NPT_MACHINE/apptainer/exec/pyp"
	chmod 755 "$NPT_MACHINE/apptainer/exec/java" "$NPT_MACHINE/apptainer/exec/pyp"
	SITE_PORT=$(npt_site_port)
	chmod 644 "$NPT_MACHINE/site/port"

	npt_installer_release
	chmod -R a+rX "$NPT_W/dist" "$NPT_W/download"
	# The test key stays root's: both halves of a split command read it (hooks.rs). It is public.
	chmod 644 "$NP_RELEASE_KEY"
	# Units start from a clean environment: the release is found by what install.env records.
	# shellcheck disable=SC2153 # DIST is set by lib/dist.sh
	npt_httpd "$DIST"
	unset PYP_DIST
	export PYP_MIRROR=$NPT_HTTPD_URL

	# The units the installer writes start from a clean environment: a drop-in gives them the
	# test's release key, which the real release key would refuse.
	local unit
	for unit in nextPYP nextPYP-fetch nextPYP-prune; do
		mkdir -p "/etc/systemd/system/$unit.service.d"
		printf '[Service]\nEnvironment=NP_RELEASE_KEY=%s\n' "$NP_RELEASE_KEY" > "/etc/systemd/system/$unit.service.d/npt.conf"
	done
	systemctl daemon-reload

	INSTALL=/opt/npt-$NPT_WORLD
	STORAGE=/mnt/data/npt-$NPT_WORLD
	npt_at_exit _npt_real_cleanup
}

# Leave the guest as the next test expects it. (A run starts from the snapshot anyway.)
_npt_real_cleanup() {
	local unit
	for unit in nextPYP nextPYP-fetch nextPYP-rprox nextPYP-prune.timer nextPYP-prune; do
		systemctl disable --now "$unit" > /dev/null 2>&1 || true
	done
	pkill -u "$SVC" -f npt-site > /dev/null 2>&1 || true
	pkill -u "$OWNER" -f npt-site > /dev/null 2>&1 || true
	rm -rf /etc/systemd/system/nextPYP*
	rm -f /usr/bin/nextpyp /usr/bin/nextpyp-host-processor /etc/sudoers.d/nextpyp
	systemctl daemon-reload > /dev/null 2>&1 || true
	[ -L /opt/nextpyp ] && rm -f /opt/nextpyp
	umount -l /mnt/npt-nfs > /dev/null 2>&1 || true
	rm -rf "${INSTALL:?}" "${STORAGE:?}"
}

# ./install as root, the way an administrator runs it: a system install whose program files
# belong to $OWNER and whose website runs as $SVC.
npt_real_install() { # [installer arguments]
	# As if $OWNER ran sudo: the installer takes the owner of the program files from SUDO_USER.
	SUDO_USER=$OWNER SUDO_UID=$(id -u "$OWNER") SUDO_GID=$(id -g "$OWNER") PYP_ADMIN=$OWNER PYP_USER=$SVC PYP_ALLOW_LOGIN_SERVICE=true PYP_STORAGE=$STORAGE \
		PYP_STORAGE_OK=true PYP_CREATE=true PYP_AUTH=none PYP_FETCH=background \
		npt_installer --non-interactive "$@"
}

# The website listens where the harness picked.
npt_real_port() {
	local config=$STORAGE/sharedExec/config.toml
	grep -q '^port' "$config" || sed -i "s/^\[web\]\$/[web]\nport = $SITE_PORT/" "$config"
}

# The nextpyp command, as an account: root, or another one through runuser (as a login would).
#   npt_as root upgrade 3.0.0      npt_as npowner logs
npt_as() { # account, nextpyp arguments...
	local who=$1
	shift
	if [ "$who" = root ]; then
		SUDO_USER=$OWNER npt_run --timeout 300 -- /usr/bin/nextpyp --color=never "$@"
	else
		npt_run --timeout 300 -- runuser -u "$who" -- env PYP_MIRROR="$PYP_MIRROR" \
			NPT_MACHINE="$NPT_MACHINE" NPT_REAL_PREFIXES=/ /usr/bin/nextpyp --color=never "$@"
	fi
}

# The owner and mode of a path, as "owner:group mode".
npt_stat() { # path
	stat -c '%U:%G %a' "$1"
}

# A path belongs to an account.
npt_owned_by() { # path, account, what it is
	local got
	got=$(stat -c %U "$1" 2> /dev/null) || npt_fail "missing: $1 (${3:-})"
	[ "$got" = "$2" ] || npt_fail "${3:-$1} belongs to $got, expected $2: $1 ($(npt_stat "$1"))"
}

# No file under a directory belongs to root: what root did there, it did as the owner.
npt_none_root_under() { # directory, what it is
	local found
	found=$(find "$1" -user root -print -quit 2> /dev/null)
	[ -z "$found" ] || npt_fail "${2:-$1} has root's files: $found ($(npt_stat "$found")). All: $(find "$1" -user root | head -n 8 | tr '\n' ' ')"
}

# A release 3.0.0 to upgrade to, next to $DIST: the same files, new labels, signed again.
npt_real_release_three() {
	DIST3=$NPT_W/dist3
	rm -rf "$DIST3"
	cp -a "$DIST" "$DIST3"
	npt_image "$DIST3/nextPYP.sif" web-3.0.0
	npt_image "$DIST3/pyp.sif" compute-3.0.0
	_npt_dispatcher 3.0.0 > "$DIST3/nextpyp"
	chmod +x "$DIST3/nextpyp"
	(cd "$DIST3" && find . -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$DIST3/SHA256SUMS"
	gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback \
		--detach-sign --armor -o "$DIST3/SHA256SUMS.asc" "$DIST3/SHA256SUMS" \
		|| npt_fail "could not sign release 3.0.0"
	chmod -R a+rX "$DIST3"
}
