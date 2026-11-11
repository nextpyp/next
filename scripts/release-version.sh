#!/bin/bash
# Build the nightly nextPYP, reverse proxy, and pyp containers, publish the installer bundle,
# sign it, and check the published tree.
#
# Usage: release-version.sh [--from <stage>] [--version <name>] [--help]
#
# Run this on the build host, inside tmux. Signing SSHes to the signing host,
# where the release key lives (~/.gnupg-nextpyp-release).
#
#   INTEL_ROOT       default /nfs/bartesaghilab/ab690/intel-2020
#   RELEASE_VERSION  same as --version; default nightly
#   SIGN_USER        SSH user on the signing host; default the current user
#   RELEASE_LOG      log file; default $HOME/release-nightly-<utc>.log
set -euo pipefail

BUILD_HOST=${BUILD_HOST:-research-bartesaghilab-02}
SIGN_HOST=${SIGN_HOST:-hpc-bartesaghi-xfer-01}
SIGN_USER=${SIGN_USER:-$(id -un)}
NEXT_DIR=${NEXT_DIR:-/nfs/bartesaghilab/ab690/nextpyp/apptainer/next}
PYP_DIR=${PYP_DIR:-/nfs/bartesaghilab/ab690/nextpyp/apptainer/pyp}
PYP_BUILD=${PYP_BUILD:-/nfs/bartesaghilab/ab690/nextpyp/pyp/apptainer/build.sh}
SCRATCH_SIF=${SCRATCH_SIF:-/scratch/pyp.sif}
NIGHTLY=${NIGHTLY:-/nfs/bartesaghilab/www/files/pyp/nightly}
INTEL_ROOT=${INTEL_ROOT:-/nfs/bartesaghilab/ab690/intel-2020}
VMID=${VMID:-nextPYP}

VERSION=${RELEASE_VERSION:-nightly}
FROM=next
HELP=0

usage() {
	cat <<'EOF'
Usage: release-version.sh [--from <stage>] [--version <name>] [--help]

Build the nightly nextPYP, reverse proxy, and pyp containers, publish
the installer bundle, sign it, and check the published tree.

Stages, in order: next, pyp, publish, sign, check.
A bare run starts at next and runs every stage.
--from <stage> starts at that stage and runs the rest.

  next      pull the next checkout, start the VM, run vmBuildNextPyp and vmBuildReverseProxy
  pyp       pull the pyp checkout and run apptainer/build.sh
  publish   run the installer tests, then copy containers and scripts
  sign      write SHA256SUMS and sign it on the signing host
  check     checksums, version stamp, manifest, apptainer inspect, bash -n

--version <name>  text written into install, install-cli, and install-rprox
--help            show this text

Run on the build host, inside tmux. A dropped session stops a build.
The pyp build asks for a sudo password when it starts. SSH to the signing
host must succeed without a password.

Environment:
  INTEL_ROOT       Intel classic compiler prefix
  RELEASE_VERSION  same as --version
  BUILD_HOST       machine that builds and publishes
  SIGN_HOST        machine that holds the release key
  SIGN_USER        SSH user on the signing host
  NEXT_DIR         next checkout
  PYP_DIR          pyp checkout; build.sh uses this as its working directory
  PYP_BUILD        pyp build.sh (definition file lives next to this script)
  SCRATCH_SIF      pyp.sif written by build.sh
  NIGHTLY          published directory
  RELEASE_LOG      log file path
EOF
	printf '\n'
	printf 'BUILD_HOST=%s\n' "$BUILD_HOST"
	printf 'SIGN_HOST=%s\n' "$SIGN_HOST"
	printf 'SIGN_USER=%s\n' "$SIGN_USER"
	printf 'NEXT_DIR=%s\n' "$NEXT_DIR"
	printf 'PYP_DIR=%s\n' "$PYP_DIR"
	printf 'PYP_BUILD=%s\n' "$PYP_BUILD"
	printf 'SCRATCH_SIF=%s\n' "$SCRATCH_SIF"
	printf 'NIGHTLY=%s\n' "$NIGHTLY"
	printf 'INTEL_ROOT=%s\n' "$INTEL_ROOT"
	printf 'RELEASE_VERSION=%s\n' "$VERSION"
}

die() {
	printf 'release-nightly: %s\n' "$*" >&2
	exit 1
}

stage_rank() {
	case $1 in
		next) echo 1 ;;
		pyp) echo 2 ;;
		publish) echo 3 ;;
		sign) echo 4 ;;
		check) echo 5 ;;
		*) return 1 ;;
	esac
}

# True when this run executes the named stage.
reaches() {
	[ "$(stage_rank "$FROM")" -le "$(stage_rank "$1")" ]
}

require_clean() {
	local dir=$1 dirty
	git -C "$dir" rev-parse --is-inside-work-tree >/dev/null 2>&1 \
		|| die "$dir is not a git checkout"
	# The Kotlin/JS plugin rewrites this lock on every website build.
	# .gitignore excludes it; a copy left in the index is not a source change.
	dirty=$(git -C "$dir" status --porcelain | grep -v 'kotlin-js-store/yarn.lock' || true)
	if [ -n "$dirty" ]; then
		printf '%s\n' "$dirty" >&2
		die "$dir has uncommitted changes"
	fi
}

log_rev() {
	local label=$1 dir=$2
	printf '%s %s\n' "$label" "$(git -C "$dir" rev-parse HEAD)"
}

jdk_in() { # directory containing .jdk/
	local root=$1 d found=""
	shopt -s nullglob
	for d in "$root"/.jdk/jdk-*; do
		if [ -x "$d/bin/java" ] && [ -x "$d/bin/javac" ]; then
			case $d in
				*jdk-17*)
					printf '%s\n' "$d"
					shopt -u nullglob
					return 0
					;;
			esac
			found=$d
		fi
	done
	shopt -u nullglob
	if [ -n "$found" ]; then
		printf '%s\n' "$found"
		return 0
	fi
	return 1
}

choose_java_home() {
	local root
	if jdk_in "$NEXT_DIR"; then
		return 0
	fi
	root=$(CDPATH= cd -- "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)
	if [ "$root" != "$NEXT_DIR" ] && jdk_in "$root"; then
		return 0
	fi
	return 1
}

ensure_sudo() {
	if sudo -n true 2>/dev/null; then
		return 0
	fi
	if [ ! -t 0 ]; then
		die "sudo needs a password, and this session has no terminal. Run sudo -v here, then re-run with --from pyp."
	fi
	printf 'Enter the sudo password for the pyp build.\n'
	sudo -v
}

vm_is_running() {
	local state
	state=$(VBoxManage showvminfo "$VMID" --machinereadable \
		| sed -n 's/^VMState="\([^"]*\)".*/\1/p')
	[ "$state" = "running" ]
}

build_next() {
	local java_home
	require_clean "$NEXT_DIR"
	[ -x "$NEXT_DIR/gradlew" ] || die "gradlew is missing in $NEXT_DIR"
	command -v VBoxManage >/dev/null 2>&1 || die "VBoxManage is not on PATH"
	if java_home=$(choose_java_home); then
		export JAVA_HOME=$java_home
	elif [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/javac" ]; then
		printf 'release-nightly: %s has no .jdk; using JAVA_HOME=%s\n' "$NEXT_DIR" "$JAVA_HOME"
	else
		die "$NEXT_DIR has no .jdk and JAVA_HOME is not a JDK. Set JAVA_HOME to JDK 17."
	fi
	export PATH="$JAVA_HOME/bin:$PATH"
	printf 'JAVA_HOME=%s\n' "$JAVA_HOME"
	java -version
	git -C "$NEXT_DIR" pull --ff-only
	log_rev "next" "$NEXT_DIR"
	require_next_inputs
	(
		cd "$NEXT_DIR"
		./gradlew --stop --console=plain
		if vm_is_running; then
			printf 'VM %s is already running\n' "$VMID"
		else
			./gradlew vmStart --console=plain
		fi
		./gradlew vmBuildNextPyp --console=plain
		./gradlew vmBuildReverseProxy --console=plain
	)
	[ -s "$NEXT_DIR/run/nextPYP.sif" ] || die "next build did not write $NEXT_DIR/run/nextPYP.sif"
	[ -s "$NEXT_DIR/run/reverse-proxy.sif" ] || die "reverse proxy build did not write $NEXT_DIR/run/reverse-proxy.sif"
}

build_pyp() {
	local vars=$INTEL_ROOT/compilers_and_libraries/linux/bin/compilervars.sh
	require_clean "$PYP_DIR"
	[ -f "$PYP_BUILD" ] || die "pyp build script not found: $PYP_BUILD"
	[ -f "$vars" ] || die "Intel compiler script not found: $vars"
	export INTEL_ROOT
	git -C "$PYP_DIR" pull --ff-only
	log_rev "pyp" "$PYP_DIR"
	require_pyp_inputs
	printf 'pyp build INTEL_ROOT=%s\n' "$INTEL_ROOT"
	ensure_sudo
	(
		cd "$PYP_DIR"
		time sudo --preserve-env=INTEL_ROOT "$PYP_BUILD"
	)
	[ -s "$SCRATCH_SIF" ] || die "pyp build did not write $SCRATCH_SIF"
}

require_containers() {
	[ -s "$NEXT_DIR/run/nextPYP.sif" ] || die "missing $NEXT_DIR/run/nextPYP.sif"
	[ -s "$NEXT_DIR/run/reverse-proxy.sif" ] || die "missing $NEXT_DIR/run/reverse-proxy.sif"
	[ -s "$SCRATCH_SIF" ] || die "missing $SCRATCH_SIF"
}

require_next_inputs() {
	local rel
	for rel in \
		run/test-upgrade-swap.sh \
		run/install \
		run/install-cli \
		run/host-processor \
		run/user-processor \
		run/nextpyp \
		run/uninstall \
		run/install-rprox \
		run/startrprox \
		run/stoprprox \
		run/uninstall-rprox \
		run/lib/nextpyp-ops.sh \
		run/lib/nextpyp-phase2.sh \
		run/nextpyp-config \
		run/workflows/spr_tutorial.toml \
		run/workflows/tomo_tutorial.toml \
		run/workflows/class_tutorial.toml \
		run/cluster-templates/default.peb
	do
		[ -f "$NEXT_DIR/$rel" ] || die "missing $NEXT_DIR/$rel"
	done
	for rel in run/install run/install-cli run/install-rprox; do
		grep -q '__TARGET_VERSION__' "$NEXT_DIR/$rel" \
			|| die "$NEXT_DIR/$rel has no __TARGET_VERSION__ placeholder to replace"
	done
}

require_pyp_inputs() {
	local name
	for name in pyp_clean.sh pyp_csp.sh pyp_export.sh pyp_gain.sh pyp_mask.sh pyp_prl.sh pyp_rlp.sh; do
		[ -f "$PYP_DIR/src/$name" ] || die "missing $PYP_DIR/src/$name"
	done
}

run_installer_tests() {
	local test=$NEXT_DIR/run/test-upgrade-swap.sh
	[ -f "$test" ] || die "installer test not found: $test"
	printf 'running %s\n' "$test"
	# The suite's non-interactive cases decide that from stdin, not from the
	# session that launched the release. A tmux terminal would answer the prompts.
	# NP_RELEASE_SCRIPTS is this repo's scripts directory. The build checkout
	# does not carry those files.
	NP_RELEASE_SCRIPTS=$(CDPATH= cd -- "$(dirname "$0")" && pwd) \
		bash "$test" </dev/null
}

human_bytes() { # integer byte count
	local n=$1 unit=0
	local -a units=(B KiB MiB GiB TiB)
	while [ "$n" -ge 1024 ] && [ "$unit" -lt 4 ]; do
		n=$(( (n + 512) / 1024 ))
		unit=$((unit + 1))
	done
	printf '%s %s' "$n" "${units[$unit]}"
}

# How much of the file the copy has read. The destination's size stays 0 until
# the writer closes it, and rsync's storage counters stay 0 when the read is
# served from cache. rchar counts the read() calls. The copy runs in a child,
# so the largest rchar in the process tree is the one that is reading the file.
copied_bytes() { # pid
	local pid=$1 io n child best sub
	n=0
	io=/proc/$pid/io
	if [ -r "$io" ]; then
		n=$(awk '/^rchar:/ { print $2 }' "$io" 2>/dev/null || echo 0)
		[ -n "$n" ] || n=0
	fi
	best=$n
	for child in $(ps -o pid= --ppid "$pid" 2>/dev/null); do
		sub=$(copied_bytes "$child")
		if [ "${sub:-0}" -gt "$best" ]; then
			best=$sub
		fi
	done
	printf '%s' "$best"
}

# One line, rewritten in place. A newline would add a log row every few seconds
# for as long as a container is copying.
progress_line() { # text
	awk -v msg="$1" 'BEGIN { printf "\r%-78s", msg; fflush() }'
}

progress_done() { # text
	awk -v msg="$1" 'BEGIN { printf "\r%-78s\n", msg; fflush() }'
}

# Copy one file into the staging tree. A failed copy leaves the live file alone.
# A container is large enough that a silent cp looks like the script has stopped.
stage_file() {
	local src=$1 rel=$2 dest bytes pid copied
	[ -f "$src" ] || die "missing $src"
	mkdir -p "$incoming/$(dirname "$rel")"
	dest=$incoming/$rel
	bytes=$(stat -c '%s' "$src")
	if [ "$bytes" -lt 104857600 ]; then
		cp -p "$src" "$dest"
		printf 'copied %s (%s)\n' "$rel" "$(human_bytes "$bytes")"
		return 0
	fi
	if command -v rsync >/dev/null 2>&1; then
		rsync -a --partial "$src" "$dest" &
	else
		cp -p "$src" "$dest" &
	fi
	pid=$!
	while kill -0 "$pid" 2>/dev/null; do
		sleep 5
		kill -0 "$pid" 2>/dev/null || break
		copied=$(copied_bytes "$pid")
		[ "$copied" -gt "$bytes" ] && copied=$bytes
		progress_line "copying $rel: $(human_bytes "$copied") of $(human_bytes "$bytes")"
	done
	wait "$pid"
	progress_done "copied $rel ($(human_bytes "$bytes"))"
}

stage_versioned() {
	local src=$1 rel=$2
	[ -f "$src" ] || die "missing $src"
	mkdir -p "$incoming/$(dirname "$rel")"
	sed "s/__TARGET_VERSION__/${VERSION}/g" "$src" > "$incoming/$rel"
	if grep -q '__TARGET_VERSION__' "$incoming/$rel"; then
		die "$rel still contains __TARGET_VERSION__"
	fi
	if ! grep -q "version=\"${VERSION}\"" "$incoming/$rel"; then
		die "$rel does not set version=\"${VERSION}\""
	fi
	chmod a+r "$incoming/$rel"
}

publish_tree() {
	local rel count=0
	incoming=$NIGHTLY/.staging/incoming
	rm -rf "$incoming"
	mkdir -p "$incoming"
	log_rev "next" "$NEXT_DIR"
	log_rev "pyp" "$PYP_DIR"

	stage_versioned "$NEXT_DIR/run/install" install
	stage_versioned "$NEXT_DIR/run/install-cli" install-cli
	stage_file "$NEXT_DIR/run/host-processor" host-processor
	stage_file "$NEXT_DIR/run/user-processor" user-processor
	stage_file "$NEXT_DIR/run/nextpyp" nextpyp
	stage_file "$NEXT_DIR/run/uninstall" uninstall
	stage_versioned "$NEXT_DIR/run/install-rprox" install-rprox
	stage_file "$NEXT_DIR/run/reverse-proxy.sif" reverse-proxy.sif
	stage_file "$NEXT_DIR/run/startrprox" startrprox
	stage_file "$NEXT_DIR/run/stoprprox" stoprprox
	stage_file "$NEXT_DIR/run/uninstall-rprox" uninstall-rprox
	stage_file "$NEXT_DIR/run/lib/nextpyp-ops.sh" lib/nextpyp-ops.sh
	stage_file "$NEXT_DIR/run/lib/nextpyp-phase2.sh" lib/nextpyp-phase2.sh
	stage_file "$NEXT_DIR/run/nextpyp-config" nextpyp-config
	stage_file "$NEXT_DIR/run/workflows/spr_tutorial.toml" workflows/spr_tutorial.toml
	stage_file "$NEXT_DIR/run/workflows/tomo_tutorial.toml" workflows/tomo_tutorial.toml
	stage_file "$NEXT_DIR/run/workflows/class_tutorial.toml" workflows/class_tutorial.toml
	stage_file "$NEXT_DIR/run/cluster-templates/default.peb" templates/default.peb
	stage_file "$NEXT_DIR/run/nextPYP.sif" nextPYP.sif
	stage_file "$SCRATCH_SIF" pyp.sif

	local name
	for name in pyp_clean.sh pyp_csp.sh pyp_export.sh pyp_gain.sh pyp_mask.sh pyp_prl.sh pyp_rlp.sh; do
		stage_file "$PYP_DIR/src/$name" "cli/$name"
	done

	while IFS= read -r rel; do
		[ -n "$rel" ] || continue
		mkdir -p "$NIGHTLY/$(dirname "$rel")"
		mv -f "$incoming/$rel" "$NIGHTLY/$rel"
		# cp -p keeps the build tree's group-write (770 -> 774 after a+r).
		# Published release files only need read, plus execute when the file is a binary.
		chmod a+rX,go-w "$NIGHTLY/$rel"
		count=$((count + 1))
		printf 'published %s\n' "$NIGHTLY/$rel"
	done < <(cd "$incoming" && find . \( -type f -o -type l \) -print | sed 's|^\./||' | LC_ALL=C sort)
	[ "$count" -gt 0 ] || die "nothing was staged for publish"

	chmod a+rx,go-w "$NIGHTLY/nextPYP.sif"
	chmod a+r,go-w "$NIGHTLY/pyp.sif"
	rm -rf "$incoming"
	incoming=""
}

sign_release() {
	local sign_script host
	sign_script=$(CDPATH= cd -- "$(dirname "$0")" && pwd)/release-sign.sh
	[ -f "$sign_script" ] || die "release-sign.sh not found next to this script"
	host=$(hostname -s)
	printf 'signing %s\n' "$NIGHTLY"
	if [ "$host" = "$SIGN_HOST" ]; then
		sh "$sign_script" "$NIGHTLY"
	else
		ssh -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=30 \
			"${SIGN_USER}@${SIGN_HOST}" \
			"sh '$sign_script' '$NIGHTLY'"
	fi
}

# Release paths named by the published install scripts.
download_names() {
	local dest name
	sed -n 's/^[[:space:]]*download "[^"]*" "\([^"]*\)".*/\1/p' "$NIGHTLY/install"
	printf '%s\n' pyp.sif
	printf '%s\n' reverse-proxy.sif
	while read -r dest name; do
		[ -n "${dest:-}" ] || continue
		case $dest in
			'$cli') printf '%s\n' "cli/$name" ;;
			'$stage')
				[ "$name" = "pyp.sif" ] || die "install-cli stages an unexpected file: $name"
				printf '%s\n' "$name"
				;;
			*) die "install-cli downloads to an unexpected place: $dest" ;;
		esac
	done < <(sed -n 's/^[[:space:]]*download "\([^"]*\)" "\([^"]*\)".*/\1 \2/p' "$NIGHTLY/install-cli")
	return 0
}

sums_have() {
	local name=$1
	awk -v n="$name" '$2 == n { found=1 } END { exit found ? 0 : 1 }' "$NIGHTLY/SHA256SUMS"
}

is_shell_script() {
	local line
	IFS= read -r line < "$1" || return 1
	# A Python program also starts with #!. bash -n then fails on its parentheses.
	case $line in
		"#!/bin/sh"|"#!/bin/bash"|"#!/usr/bin/sh"|"#!/usr/bin/bash") return 0 ;;
		"#!/usr/bin/env sh"|"#!/usr/bin/env bash") return 0 ;;
		"#!/usr/bin/env sh "*|"#!/usr/bin/env bash "*) return 0 ;;
		*) return 1 ;;
	esac
}

check_release() {
	local name f script_dir
	printf 'checking %s\n' "$NIGHTLY"
	[ -f "$NIGHTLY/SHA256SUMS" ] || die "missing $NIGHTLY/SHA256SUMS"
	script_dir=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
	sh "$script_dir/release-checksums.sh" --check "$NIGHTLY"
	for f in install install-cli install-rprox; do
		if grep -q '__TARGET_VERSION__' "$NIGHTLY/$f"; then
			die "$f still contains __TARGET_VERSION__"
		fi
		if ! grep -q "version=\"${VERSION}\"" "$NIGHTLY/$f"; then
			die "$f does not set version=\"${VERSION}\""
		fi
	done
	while IFS= read -r name; do
		[ -n "$name" ] || continue
		sums_have "$name" || die "SHA256SUMS has no entry for $name"
		[ -f "$NIGHTLY/$name" ] || die "missing $NIGHTLY/$name"
	done < <(download_names | LC_ALL=C sort -u)
	apptainer inspect "$NIGHTLY/nextPYP.sif" >/dev/null
	apptainer inspect "$NIGHTLY/pyp.sif" >/dev/null
	apptainer inspect "$NIGHTLY/reverse-proxy.sif" >/dev/null
	for f in \
		"$NIGHTLY/install" \
		"$NIGHTLY/install-cli" \
		"$NIGHTLY/host-processor" \
		"$NIGHTLY/user-processor" \
		"$NIGHTLY/nextpyp" \
		"$NIGHTLY/uninstall" \
		"$NIGHTLY/install-rprox" \
		"$NIGHTLY/startrprox" \
		"$NIGHTLY/stoprprox" \
		"$NIGHTLY/uninstall-rprox" \
		"$NIGHTLY/lib/nextpyp-ops.sh" \
		"$NIGHTLY/lib/nextpyp-phase2.sh" \
		"$NIGHTLY"/cli/*.sh
	do
		[ -f "$f" ] || continue
		if is_shell_script "$f"; then
			bash -n "$f"
		fi
	done
	printf 'checks passed for %s\n' "$VERSION"
}

while [ $# -gt 0 ]; do
	case $1 in
		--help|-h)
			HELP=1
			shift
			;;
		--from)
			[ $# -ge 2 ] || die "missing value for --from"
			FROM=$2
			shift 2
			;;
		--from=*)
			FROM=${1#--from=}
			shift
			;;
		--version)
			[ $# -ge 2 ] || die "missing value for --version"
			VERSION=$2
			shift 2
			;;
		--version=*)
			VERSION=${1#--version=}
			shift
			;;
		*)
			die "unknown argument: $1 (see --help)"
			;;
	esac
done

if [ "$HELP" = 1 ]; then
	usage
	exit 0
fi

stage_rank "$FROM" >/dev/null || die "unknown stage: $FROM (next, pyp, publish, sign, check)"
case $VERSION in
	""|*[!0-9A-Za-z._+-]*|[!0-9A-Za-z]*)
		die "version must start with a letter or digit and use only letters, digits, and . _ + -: $VERSION"
		;;
esac

LOG=${RELEASE_LOG:-${HOME:-/tmp}/release-nightly-$(date -u +%Y%m%dT%H%M%SZ).log}
mkdir -p "$(dirname "$LOG")"
touch "$LOG"
printf 'release-nightly: log %s\n' "$LOG" >&2
exec > >(tee -a "$LOG") 2>&1

printf 'release-nightly: start %s from %s version %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$FROM" "$VERSION"
printf 'BUILD_HOST=%s SIGN_HOST=%s NIGHTLY=%s\n' "$BUILD_HOST" "$SIGN_HOST" "$NIGHTLY"

[ -d "$NIGHTLY" ] || die "release directory not found: $NIGHTLY"
mkdir -p "$NIGHTLY/.staging"
exec 8>"$NIGHTLY/.staging/release.lock"
flock -n 8 || die "another release-nightly holds $NIGHTLY/.staging/release.lock"

incoming=""
cleanup() {
	if [ -n "$incoming" ] && [ -d "$incoming" ]; then
		rm -rf "$incoming"
	fi
}
trap cleanup EXIT

if reaches publish; then
	host=$(hostname -s)
	if [ "$host" != "$BUILD_HOST" ]; then
		die "builds and publish run on $BUILD_HOST (this host is $host). Start this script there, inside tmux."
	fi
fi

if reaches next; then
	[ -d "$NEXT_DIR" ] || die "next checkout not found: $NEXT_DIR"
	require_clean "$NEXT_DIR"
fi

if reaches pyp; then
	vars=$INTEL_ROOT/compilers_and_libraries/linux/bin/compilervars.sh
	[ -d "$PYP_DIR" ] || die "pyp checkout not found: $PYP_DIR"
	[ -f "$PYP_BUILD" ] || die "pyp build script not found: $PYP_BUILD"
	[ -f "$vars" ] || die "Intel compiler script not found: $vars"
	require_clean "$PYP_DIR"
	if [ -z "${TMUX:-}" ]; then
		printf 'WARN: not inside tmux. A dropped session stops the build.\n'
	fi
fi

if reaches next; then
	build_next
fi
if reaches pyp; then
	build_pyp
fi
if reaches publish; then
	require_next_inputs
	require_pyp_inputs
	require_containers
	run_installer_tests
	publish_tree
fi
if reaches sign; then
	sign_release
fi
if reaches check; then
	check_release
fi

printf 'release-nightly: done %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)"
