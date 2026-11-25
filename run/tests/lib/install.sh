# shellcheck shell=bash
# Helpers for tests of upgrade, rollback and recover. Sourced after npt.sh and dist.sh.
#
# npt_install_world builds a whole installed nextPYP on the fake machine, the way a release
# before the releases/current layout left it (program files beside each other), and a signed
# newer release to upgrade to:
#
#   $INSTALL            the install directory, version 1.0.0, website running under the fake
#                       systemd unit nextPYP.service
#   $INSTALL/local/db   a database with one file, "rows"
#   $CONTAINERS         $INSTALL/exec/containers, with pyp-1.0.0.sif behind pyp.sif
#   $DIST               release 2.0.0, signed with the throwaway key (see dist.sh)
#
# The stand-in website is a real process on a real port: it answers with the image it was
# started from, so a test sees which release is running. The "nextpyp" script of each release
# is a small stand-in for the real one: start, stop, upgrade-users. Version 2.0.0's start
# appends a line to the database, as a migration would.

# The stand-in for the release's nextpyp script. $1 is the version it belongs to.
_npt_dispatcher() { # version
	cat << EOF
#!/bin/bash
# stand-in for the nextpyp script of release $1
version=$1
EOF
	cat << 'EOF'
here=${installdir:-${NP_HERE:-$(dirname "$(realpath "$0")")}}
localdir=$(sed -n 's/^localDir = "\(.*\)"/\1/p' "$here/installed.toml" | head -n 1)
echo "nextpyp $version: $* (as $(id -un), here=$here)" >> "$here/dispatcher.log"
case "${1:-}" in
	start)
		if [ "$version" != 1.0.0 ] && [ -d "$localdir/db" ]; then
			echo "migrated by $version" >> "$localdir/db/rows"
		fi
		apptainer instance start "$(readlink -f "$here/nextPYP.sif")" nextPYP
		;;
	stop)
		if apptainer instance list | awk 'NR>1 { print $1 }' | grep -qx nextPYP; then
			apptainer instance stop nextPYP
		fi
		;;
	upgrade-users) echo "refreshed per-user processors" ;;
	fetch-containers | fetch-status)
		# The real script hands these to the program of the release.
		if [ -x "$here/lib/nextpyp-core" ]; then
			exec "$here/lib/nextpyp-core" --color=never "$1" --here "$here" "${@:2}"
		fi
		echo "stand-in nextpyp: $*"
		;;
	*)
		# Everything else is the program's, as in the real script.
		if [ -x "$here/lib/nextpyp-core" ]; then
			NP_HERE=$here exec "$here/lib/nextpyp-core" --color=never "$@"
		fi
		echo "stand-in nextpyp: $*"
		;;
esac
EOF
}

npt_install_world() {
	local me port
	npt_machine
	me=$(/usr/bin/id -un)
	echo nopasswd > "$NPT_MACHINE/sudo/policy.$me"
	INSTALL=$(npt_permanent_dir install)
	CONTAINERS=$INSTALL/exec/containers
	mkdir -p "$INSTALL/lib" "$INSTALL/workflows" "$INSTALL/templates" "$INSTALL/local/db" "$INSTALL/local/sock" \
		"$INSTALL/local/logs" "$INSTALL/shared" "$CONTAINERS"
	port=$(npt_site_port)
	printf 'host = "127.0.0.1"\nport = "%s"\nauth = "none"\n' "$port" > "$INSTALL/config.toml"
	printf 'version = "1.0.0"\ninstalledAt = "2026-01-01T00:00:00Z"\npreviousVersion = ""\nlocalDir = "%s"\nsharedDir = "%s"\nsharedExecDir = "%s"\nowner = "%s"\nmode = "script"\n' \
		"$INSTALL/local" "$INSTALL/shared" "$INSTALL/exec" "$me" > "$INSTALL/installed.toml"
	npt_image "$INSTALL/nextPYP.sif" web-1.0.0
	_npt_dispatcher 1.0.0 > "$INSTALL/nextpyp"
	chmod +x "$INSTALL/nextpyp"
	printf 'host processor 1.0.0\n' > "$INSTALL/host-processor"
	printf 'user processor 1.0.0\n' > "$INSTALL/user-processor"
	printf '# ops 1.0.0\n' > "$INSTALL/lib/nextpyp-ops.sh"
	printf 'steps = 1\n' > "$INSTALL/workflows/tutorial.toml"
	printf 'steps = 1\n' > "$INSTALL/workflows/edited.toml"
	printf 'partition = "default"\n' > "$INSTALL/templates/default.peb"
	printf 'rows of 1.0.0\n' > "$INSTALL/local/db/rows"
	# The hashes of the editable files as shipped, which the installer records.
	(cd "$INSTALL" && sha256sum workflows/tutorial.toml workflows/edited.toml templates/default.peb | sed 's/^\([0-9a-f]*\)  \(.*\)$/sha256 \1 \2/') >> "$INSTALL/installed.toml"
	# The copy the website reads its version from, as the installer publishes it.
	cp "$INSTALL/installed.toml" "$INSTALL/exec/installed.toml"
	npt_image "$CONTAINERS/pyp-1.0.0.sif" compute-1.0.0
	ln -s pyp-1.0.0.sif "$CONTAINERS/pyp.sif"

	# The containers "run" for the upgrade's test run.
	# The website's own command line answers "activejobs" with site/activejobs when a test
	# wrote one, else with no jobs.
	cat > "$NPT_MACHINE/apptainer/exec/java" << 'EOF'
#!/bin/bash
case "${!#}" in
	activejobs)
		if [ -f "$NPT_MACHINE/site/activejobs" ]; then
			cat "$NPT_MACHINE/site/activejobs"
		else
			echo "No nextPYP jobs are running."
		fi
		;;
	*) echo "openjdk version 17 in $NPT_IMAGE" ;;
esac
EOF
	printf '#!/bin/bash\necho "pyp in $NPT_IMAGE"\n' > "$NPT_MACHINE/apptainer/exec/pyp"
	chmod +x "$NPT_MACHINE/apptainer/exec/java" "$NPT_MACHINE/apptainer/exec/pyp"

	npt_unit nextPYP.service << EOF
[Unit]
Description=nextPYP

[Service]
Type=forking
Restart=no
User=$me
ExecStart=$INSTALL/nextpyp start
ExecStop=$INSTALL/nextpyp stop

[Install]
WantedBy=multi-user.target
EOF
	NPT_PERSONA=root npt_run -- systemctl start nextPYP
	npt_rc 0 "starting the installed website"
	npt_site_wait 5

	# Waits short enough for a test, long enough for a loaded machine.
	NP_TIMINGS=$NPT_W/timings
	printf 'health-limit=4000\nhealth-poll=200\nstop-limit=8000\ndownload-retry=200\njob-poll=200\n' > "$NP_TIMINGS"
	chmod 600 "$NP_TIMINGS"
	export NP_TIMINGS
}

# What the website reports as its running jobs, from stdin. "npt_site_jobs < /dev/null" with
# no text means none.
npt_site_jobs() {
	mkdir -p "$NPT_MACHINE/site"
	cat > "$NPT_MACHINE/site/activejobs.new"
	[ -s "$NPT_MACHINE/site/activejobs.new" ] || echo "No nextPYP jobs are running." > "$NPT_MACHINE/site/activejobs.new"
	mv "$NPT_MACHINE/site/activejobs.new" "$NPT_MACHINE/site/activejobs"
}

# Two jobs, one pinned to the 1.0.0 container and one not started yet.
npt_site_two_jobs() {
	npt_site_jobs << EOF
2 nextPYP jobs: 1 started, 1 submitted
Listed from the database, not from SLURM. A job stays here until an end is recorded.

  status    | name   | owner | container                 | events
  started   | align  | alice | $CONTAINERS/pyp-1.0.0.sif | started 2026-11-25 10:00 (5m ago)
  submitted | refine | -     | -                         | submitted 2026-11-25 10:01
EOF
}

# The file name of the compute container of release 2.0.0 in $DIST.
npt_container_two() {
	printf 'pyp-2.0.0-%s.sif\n' "$(sha256sum < "$DIST/pyp.sif" | cut -c 1-12)"
}

# Release 2.0.0 in $DIST, signed. Call after npt_dist_world.
npt_release_two() {
	rm -f "$DIST"/install "$DIST"/nextPYP.sif
	mkdir -p "$DIST/lib" "$DIST/workflows" "$DIST/templates"
	npt_image "$DIST/nextPYP.sif" web-2.0.0
	npt_image "$DIST/pyp.sif" compute-2.0.0
	_npt_dispatcher 2.0.0 > "$DIST/nextpyp"
	printf 'host processor 2.0.0\n' > "$DIST/host-processor"
	printf 'user processor 2.0.0\n' > "$DIST/user-processor"
	cp "$NPT_RUN/uninstall" "$DIST/uninstall"
	# The HTTPS proxy: its container, and stand-ins for the two scripts that run it.
	npt_image "$DIST/reverse-proxy.sif" proxy-2.0.0
	printf '#!/bin/sh\n# stand-in: the proxy is a process that stays\nsleep 600 &\n' > "$DIST/startrprox"
	printf '#!/bin/sh\nexit 0\n' > "$DIST/stoprprox"
	cp "$NPT_RUN/install-rprox" "$DIST/install-rprox"
	cp "$NPT_RUN/uninstall-rprox" "$DIST/uninstall-rprox"
	printf '# ops 2.0.0\n' > "$DIST/lib/nextpyp-ops.sh"
	printf 'steps = 2\n' > "$DIST/workflows/tutorial.toml"
	printf 'steps = 2\n' > "$DIST/workflows/edited.toml"
	printf 'steps = 2\n' > "$DIST/workflows/new.toml"
	printf 'partition = "default"\n' > "$DIST/templates/default.peb"
	# The command-line tools: a stand-in launcher that says what it was called as.
	mkdir -p "$DIST/cli"
	printf '#!/bin/bash\necho "launcher 2.0.0: $(basename "$0") $*"\n' > "$DIST/cli/launcher"
	for script in pyp_clean pyp_csp pyp_export pyp_gain pyp_mask pyp_prl pyp_rlp; do
		printf '#!/bin/bash\necho "%s 2.0.0: $*"\n' "$script" > "$DIST/cli/$script.sh"
	done
	npt_release_sign
}

# Write the manifest of everything in $DIST (folders included) and sign it: what a publish
# does last. Call it again after changing a file to publish another build of the same name.
npt_release_sign() {
	(cd "$DIST" && find . -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$DIST/SHA256SUMS"
	gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback \
		--detach-sign --armor -o "$DIST/SHA256SUMS.asc" "$DIST/SHA256SUMS" \
		|| npt_fail "could not sign the manifest"
}

# Run the nextpyp binary on the install, with the release taken from $DIST.
#   npt_core upgrade 2.0.0
#   npt_core --tty --on REGEX intr -- upgrade 2.0.0      (launcher options, then --)
npt_core() {
	local -a opts=()
	local arg separated=0 command
	for arg in "$@"; do
		[ "$arg" = "--" ] && separated=1
	done
	if [ "$separated" = 1 ]; then
		while [ "$1" != "--" ]; do
			opts+=("$1")
			shift
		done
		shift
	fi
	command=$1
	shift
	PYP_DIST=$DIST npt_run --timeout 120 ${opts[@]+"${opts[@]}"} -- "$NPT_CLI" --color=never "$command" --here "$INSTALL" "$@"
}

# The image the website is running, as it reports it. Empty when it does not answer.
npt_site_image() {
	npt_site_answer | sed -n 's/.*"image": *"\([^"]*\)".*/\1/p'
}

npt_site_label() {
	npt_site_answer | sed -n 's/.*"label": *"\([^"]*\)".*/\1/p'
}

npt_installed() { # key
	sed -n "s/^$1 = \"\\(.*\\)\"/\\1/p" "$INSTALL/installed.toml" | head -n 1
}

# The install is whole and on one release: every name resolves into `current`, the version
# record names that release, the website (when it should run) runs that release's image, and
# no transaction is left open.
npt_install_on() { # version, running|stopped
	local version=$1 want=$2 release target
	release=$(readlink "$INSTALL/current" 2> /dev/null)
	release=${release#releases/}
	case "$release" in
		"$version"-*) ;;
		*) npt_fail "current points at [$release], not at a release of $version" ;;
	esac
	[ -f "$INSTALL/releases/$release/nextPYP.sif" ] || npt_fail "release $release has no website container"
	npt_eq "$(readlink "$INSTALL/nextPYP.sif")" current/nextPYP.sif "the website container link"
	npt_eq "$(readlink "$INSTALL/lib")" current/lib "the library link"
	npt_eq "$(npt_installed version)" "$version" "the recorded version"
	npt_eq "$(sed -n 's/^version = "\(.*\)"/\1/p' "$INSTALL/exec/installed.toml" 2> /dev/null)" "$version" "the version the website reads"
	npt_absent "$INSTALL/.np/txn/active"
	npt_absent "$INSTALL/maintenance"
	npt_absent "$INSTALL/exec/maintenance"
	# pyp-<version>-<start of the hash>.sif; an install from before that naming has
	# pyp-<version>.sif.
	target=$(readlink "$CONTAINERS/pyp.sif")
	case "$target" in
		"pyp-$version.sif" | "pyp-$version"-????????????.sif) ;;
		*) npt_fail "the compute container link points at [$target], not at a container of $version" ;;
	esac
	[ -s "$CONTAINERS/$target" ] || npt_fail "the compute container $target is missing"
	if [ "$want" = running ]; then
		npt_site_wait 5
		# A site that was never restarted reports the name it was started with; what that name
		# resolves to is what counts.
		npt_eq "$(readlink -f "$(npt_site_image)")" "$INSTALL/releases/$release/nextPYP.sif" "the image the website runs"
	else
		npt_eq "$(npt_site_answer)" "" "the website, which should be stopped"
	fi
}
