# shellcheck shell=bash
# Helpers for tests of the installer. Sourced after npt.sh, dist.sh and install.sh.
#
# npt_installer_world builds what a person has before a first install: a fake machine, a signed
# release 2.0.0 in $DIST (with the nextpyp program of this build in it, as lib/nextpyp-core),
# and a download directory $DOWNLOAD that holds only ./install, stamped for that release the
# way a publish stamps it.

# The release and the download directory, on a machine that exists already.
npt_installer_release() {
	local core_hash
	npt_dist_world
	rm -f "${DIST:?}/install"
	mkdir -p "$DIST/lib"
	cp "$NPT_CLI" "$DIST/lib/nextpyp-core"
	npt_release_two
	core_hash=$(sha256sum "$DIST/lib/nextpyp-core" | cut -d' ' -f1)
	DOWNLOAD=$NPT_W/download
	mkdir -p "$DOWNLOAD"
	sed -e "s/__TARGET_VERSION__/2.0.0/" -e "s/__CORE_SHA256__/$core_hash/" \
		"$NPT_RUN/install" > "$DOWNLOAD/install"
	chmod +x "$DOWNLOAD/install"
	# install-cli is the same script under another name.
	cp "$DOWNLOAD/install" "$DOWNLOAD/install-cli"
	export PYP_DIST=$DIST
}

npt_installer_world() {
	local port
	npt_machine
	npt_installer_release
	# The containers "run".
	printf '#!/bin/bash\necho "openjdk version 17 in $NPT_IMAGE"\n' > "$NPT_MACHINE/apptainer/exec/java"
	printf '#!/bin/bash\necho "pyp in $NPT_IMAGE"\n' > "$NPT_MACHINE/apptainer/exec/pyp"
	chmod +x "$NPT_MACHINE/apptainer/exec/java" "$NPT_MACHINE/apptainer/exec/pyp"
	# A workstation: no SLURM here.
	npt_not_installed sbatch squeue scancel sacct srun
	port=$(npt_site_port)
	SITE_PORT=$port
	NP_TIMINGS=$NPT_W/timings
	printf 'health-limit=4000\nhealth-poll=200\nstop-limit=8000\ndownload-retry=200\njob-poll=200\n' > "$NP_TIMINGS"
	chmod 600 "$NP_TIMINGS"
	export NP_TIMINGS
	INSTALL=$(npt_permanent_dir install)
	# shellcheck disable=SC2034 # read by the scenarios
	CONTAINERS=$INSTALL/sharedExec/containers
}

# Run ./install from the download directory, for the install directory $INSTALL.
#   npt_installer [launcher options --] [installer arguments]
# Settings go in the environment of the call: PYP_AUTH=login npt_installer --yes
npt_installer() {
	local -a opts=()
	local arg separated=0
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
	PYP_INSTALL_DIR=${PYP_INSTALL_DIR-$INSTALL} npt_run --timeout 180 ${opts[@]+"${opts[@]}"} -- \
		"$DOWNLOAD/install" "$@"
}

# The stand-in website listens where config.toml says; a fresh config says 8080, so tests
# write the port the harness picked once the installer has made the file.
npt_installer_port() {
	local config=$INSTALL/sharedExec/config.toml
	grep -q '^port' "$config" 2> /dev/null || sed -i "s/^\[web\]\$/[web]\nport = $SITE_PORT/" "$config"
}
