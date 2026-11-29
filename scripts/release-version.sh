#!/bin/bash
# Build the nightly nextPYP, reverse proxy, and pyp containers, stage the installer bundle,
# sign it, check it, and only then switch the published channel to it.
#
# Usage: release-version.sh [--from <stage>] [--version <name>] [--pyp <mode>] [--republish] [--help]
#        release-version.sh --convert | --rollback
#
# A published channel (nightly, test) is a link to one complete build under .builds/ beside
# it. A release stages a new build there, signs and checks it, and then moves the link in one
# rename. Until that rename, and if anything fails before it, the channel serves the previous
# build untouched.
#
# Run this on the build host, inside tmux. Signing SSHes to the signing host,
# where the release key lives (~/.gnupg-nextpyp-release).
#
# The pyp container takes hours to build. --pyp auto builds it only when something it is built
# from changed since the last build; what that was is recorded beside the image.
#
#   INTEL_ROOT       default /nfs/bartesaghilab/ab690/intel-2020
#   RELEASE_VERSION  same as --version; default nightly
#   SIGN_USER        SSH user on the signing host; default the current user
#   RELEASE_LOG      log file; default $HOME/release-nightly-<utc>.log
set -euo pipefail

# The whole script is one block, which bash reads in full before it runs any of it. A push to
# master fast-forwards the checkout this script runs from; without the block, bash would go on
# reading the changed file at the offset it had reached, hours into a release.
{

BUILD_HOST=${BUILD_HOST:-research-bartesaghilab-02}
SIGN_HOST=${SIGN_HOST:-hpc-bartesaghi-xfer-01}
SIGN_USER=${SIGN_USER:-$(id -un)}
NEXT_DIR=${NEXT_DIR:-/nfs/bartesaghilab/ab690/nextpyp/apptainer/next}
PYP_DIR=${PYP_DIR:-/nfs/bartesaghilab/ab690/nextpyp/apptainer/pyp}
PYP_BUILD=${PYP_BUILD:-/nfs/bartesaghilab/ab690/nextpyp/pyp/apptainer/build.sh}
SCRATCH_SIF=${SCRATCH_SIF:-/scratch/pyp.sif}
# What the pyp image was built from, written after each build of it (see pyp_inputs).
PYP_STAMP=${PYP_STAMP:-$SCRATCH_SIF.inputs}
# The sha256 of the pyp image, with the size and time it was taken for: hashing 57 GB takes minutes.
PYP_SIF_SHA256=${PYP_SIF_SHA256:-$SCRATCH_SIF.sha256}
# The published channel is $RELEASE_ROOT/$CHANNEL. NIGHTLY, the older way to name it, still works.
NIGHTLY=${NIGHTLY:-/nfs/bartesaghilab/www/files/pyp/nightly}
RELEASE_ROOT=${RELEASE_ROOT:-$(dirname "$NIGHTLY")}
CHANNEL=${CHANNEL:-$(basename "$NIGHTLY")}
NIGHTLY=$RELEASE_ROOT/$CHANNEL
BUILDS=$RELEASE_ROOT/.builds
# Builds kept per channel: the published one and the ones before it.
RELEASE_KEEP=${RELEASE_KEEP:-3}
# The pyp launcher that install-cli downloads as cli/launcher (scripts/build-cli.sh launcher,
# which the next stage runs).
LAUNCHER=${LAUNCHER:-$NEXT_DIR/build/pypLauncher/release/launcher}
INTEL_ROOT=${INTEL_ROOT:-/nfs/bartesaghilab/ab690/intel-2020}
VMID=${VMID:-nextPYP}

VERSION=${RELEASE_VERSION:-nightly}
PYP_MODE=${RELEASE_PYP:-always}
FROM=next
HELP=0
ACTION=release
REPUBLISH=0

usage() {
	cat <<'EOF'
Usage: release-version.sh [--from <stage>] [--version <name>] [--pyp <mode>]
                          [--republish] [--help]
       release-version.sh --convert
       release-version.sh --rollback

Build the nightly nextPYP, reverse proxy, and pyp containers, stage the
installer bundle, sign it, check it, and switch the published channel to it.

Stages, in order: next, pyp, publish, sign, check, expose.
A bare run starts at next and runs every stage.
--from <stage> starts at that stage and runs the rest.

  next      pull the next checkout, start the VM, run vmBuildNextPyp and vmBuildReverseProxy
  pyp       run apptainer/build.sh, or keep the pyp container there is (see --pyp).
            The pyp checkout is pulled before the next stage, which reads its version.
  publish   run the installer tests, then copy containers and scripts into a new build
            under .builds/. The published channel does not change.
  sign      write SHA256SUMS for exactly the staged files and sign it on the signing host
  check     checksums, signature, version stamp, manifest, apptainer inspect, bash -n,
            all on the staged build
  expose    switch the channel to the staged build: one rename. Older builds are removed,
            keeping RELEASE_KEEP.
  pypi      for a numbered version (1.2.3) only: build the wheel of the command-line tools
            from what the channel now serves, into .wheels/. It is uploaded to PyPI only
            with PYPI_UPLOAD=true (needs twine, and a token in TWINE_PASSWORD or ~/.pypirc).

--version <name>  text written into install, install-cli, and install-rprox
--pyp <mode>      what the pyp stage does with the pyp container (hours to build). pyp's
                  own code does not need it built: every release ships it beside the
                  image as pyp-code.tar.gz, made from the pyp checkout's commit.
                    always  build it (the default)
                    auto    build it only if something it is built from changed since its
                            last build: pyp.def, externals.sh, pixi-envs.sh and build.sh
                            (uncommitted edits included), pyp's requirements.txt and the
                            files git tracks under external/, the checkouts the definition
                            file copies from (relion, AreTomo2, AreTomo3, MotionCor3, MMM,
                            ResMap), the cryoluge, csp2 and mojit checkouts, or INTEL_ROOT.
                            Warp's commit, the models and other files the definition file
                            copies are not watched: after changing one of those, run with
                            --pyp always.
                    reuse   do not build. Keep the image there is, and record it as built
                            from the files as they are now.
--republish       allow a numbered version (1.2.3) that this channel already published
                  to be published again with different files
--convert         one time per channel: turn the channel directory into a link to a
                  build. The channel is missing for an instant; run it at a quiet time.
--rollback        switch the channel back to the build published before the current one
--help            show this text

Run on the build host, inside tmux. A dropped session stops a build.
The pyp build asks for a sudo password when it starts, unless sudo runs build.sh
without one. For a run with no terminal, give the account these rules in sudoers:
  Defaults!<PYP_BUILD> env_keep += "INTEL_ROOT"
  <account> ALL=(root) NOPASSWD: <PYP_BUILD>
SSH to the signing host must succeed without a password.

Environment:
  INTEL_ROOT       Intel classic compiler prefix
  RELEASE_VERSION  same as --version
  RELEASE_PYP      same as --pyp
  BUILD_HOST       machine that builds and publishes
  SIGN_HOST        machine that holds the release key
  SIGN_USER        SSH user on the signing host
  NEXT_DIR         next checkout
  PYP_DIR          pyp checkout; build.sh uses this as its working directory
  PYP_BUILD        pyp build.sh (definition file lives next to this script)
  SCRATCH_SIF      pyp.sif written by build.sh
  PYP_STAMP        record of what pyp.sif was built from (default SCRATCH_SIF.inputs)
  PYP_SIF_SHA256   pyp.sif's sha256 with its size and time (default SCRATCH_SIF.sha256)
  RELEASE_ROOT     directory that holds the channels and .builds/
  CHANNEL          channel name: nightly, test
  NIGHTLY          the channel as one path; sets RELEASE_ROOT and CHANNEL when they are not set
  RELEASE_KEEP     builds kept per channel, the published one included
  LAUNCHER         pyp launcher binary published as cli/launcher
  VM_WAIT          seconds to wait for the build VM to accept commands (default 300)
  RELEASE_LOG      log file path
  PYPI_UPLOAD      true uploads the wheel of a numbered version to PyPI (default: build only)
EOF
	printf '\n'
	printf 'BUILD_HOST=%s\n' "$BUILD_HOST"
	printf 'SIGN_HOST=%s\n' "$SIGN_HOST"
	printf 'SIGN_USER=%s\n' "$SIGN_USER"
	printf 'NEXT_DIR=%s\n' "$NEXT_DIR"
	printf 'PYP_DIR=%s\n' "$PYP_DIR"
	printf 'PYP_BUILD=%s\n' "$PYP_BUILD"
	printf 'SCRATCH_SIF=%s\n' "$SCRATCH_SIF"
	printf 'PYP_STAMP=%s\n' "$PYP_STAMP"
	printf 'PYP_SIF_SHA256=%s\n' "$PYP_SIF_SHA256"
	printf 'RELEASE_ROOT=%s\n' "$RELEASE_ROOT"
	printf 'CHANNEL=%s\n' "$CHANNEL"
	printf 'RELEASE_KEEP=%s\n' "$RELEASE_KEEP"
	printf 'LAUNCHER=%s\n' "$LAUNCHER"
	printf 'INTEL_ROOT=%s\n' "$INTEL_ROOT"
	printf 'RELEASE_VERSION=%s\n' "$VERSION"
	printf 'RELEASE_PYP=%s\n' "$PYP_MODE"
}

# Colour, decided once, here, while stdout is still the terminal (later it is a pipe into tee).
# The log gets the same lines without escape codes. NO_COLOR or TERM=dumb turn it off.
C_ERR='' C_WARN='' C_OK='' C_HEAD='' C_OFF=''
if [ -t 1 ] && [ -z "${NO_COLOR:-}" ] && [ "${TERM:-dumb}" != dumb ]; then
	C_ERR=$'\033[1;31m' C_WARN=$'\033[33m' C_OK=$'\033[1;32m' C_HEAD=$'\033[1;36m' C_OFF=$'\033[0m'
fi

die() {
	printf '%srelease-nightly: %s%s\n' "$C_ERR" "$*" "$C_OFF" >&2
	exit 1
}

warn() {
	printf '%sWARN: %s%s\n' "$C_WARN" "$*" "$C_OFF"
}

# A stage header, numbered among the stages this run executes, so it stands out in the
# build output: ==> [3/5] publish: ...
STAGE_N=0
STAGE_TOTAL=0
stage() { # name description
	STAGE_N=$((STAGE_N + 1))
	printf '\n%s==> [%s/%s] %s: %s  (%s)%s\n' "$C_HEAD" "$STAGE_N" "$STAGE_TOTAL" "$1" "$2" \
		"$(date +%H:%M:%S)" "$C_OFF"
}

stage_rank() {
	case $1 in
		next) echo 1 ;;
		pyp) echo 2 ;;
		publish) echo 3 ;;
		sign) echo 4 ;;
		check) echo 5 ;;
		expose) echo 6 ;;
		pypi) echo 7 ;;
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

# sudo is used for one command, the pyp build. A rule for that command alone is enough, so ask
# about the command too: "sudo -n true" fails under such a rule.
ensure_sudo() {
	if sudo -n true 2>/dev/null || sudo -n -l "$PYP_BUILD" >/dev/null 2>&1; then
		return 0
	fi
	if [ ! -t 0 ]; then
		die "sudo needs a password, and this session has no terminal. Run sudo -v here, then re-run with --from pyp. For runs with no terminal, add these rules to sudoers: Defaults!$PYP_BUILD env_keep += \"INTEL_ROOT\"  and  $(id -un) ALL=(root) NOPASSWD: $PYP_BUILD"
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

# A VM accepts commands only once its guest service is up and the shared folders are mounted,
# some time after it starts. Gradle does not wait for that: a build sent too early fails with
# "The guest execution service is not ready (yet)", and one sent to a VM that has stopped
# answering waits without end. So ask the VM a question first, with a limit.
wait_for_vm() {
	local limit=${VM_WAIT:-300} deadline
	deadline=$((SECONDS + limit))
	printf 'waiting for VM %s to accept commands (up to %ss)\n' "$VMID" "$limit"
	# The password is the one the Gradle build uses inside the VM (vmDummyPassword).
	# VBoxManage passes its input on to the command in the VM. Under a plain timeout it would
	# be stopped the moment it touched the terminal, and every try would run out its minute:
	# so it gets no input, and timeout leaves it in the foreground.
	until timeout --foreground 60 VBoxManage guestcontrol "$VMID" run \
		--password "${VM_PASSWORD:-dummypassword}" \
		--exe /bin/sh -- -c 'test -f /media/micromon/nextPYP.def' </dev/null >/dev/null 2>&1; do
		if [ "$SECONDS" -ge "$deadline" ]; then
			die "VM $VMID did not accept a command within ${limit}s. Restart it (in $NEXT_DIR: ./gradlew vmStop, then ./gradlew vmStart; or VBoxManage controlvm $VMID poweroff) and run this again."
		fi
		sleep 5
	done
	printf 'VM %s is ready\n' "$VMID"
}

# Run a command with the time in front of every line it prints, so the log shows where the
# minutes of a step go. Its exit status is the command's (pipefail).
stamped() { # command...
	"$@" 2>&1 | while IFS= read -r line; do
		printf '%(%H:%M:%S)T %s\n' -1 "$line"
	done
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
	# The program built below reports the version in nextpyp.toml of the pyp checkout, so that
	# checkout is brought up to date first.
	pull_pyp
	require_next_inputs
	(
		cd "$NEXT_DIR"
		stamped ./gradlew --stop --console=plain
		if vm_is_running; then
			printf 'VM %s is already running\n' "$VMID"
		else
			stamped ./gradlew vmStart --console=plain
		fi
		wait_for_vm
		stamped ./gradlew vmBuildNextPyp --console=plain
		stamped ./gradlew vmBuildReverseProxy --console=plain
		# The nextpyp binary, built with cargo inside rustc.sif (no VM needed). It reports the
		# version in nextpyp.toml of the pyp repository this release is made from.
		PYP_DIR=$PYP_DIR stamped scripts/build-cli.sh build
		# The command-line launcher, from the pyp commit of this release.
		PYP_DIR=$PYP_DIR stamped scripts/build-cli.sh launcher
	)
	[ -s "$NEXT_DIR/build/cli/nextpyp" ] || die "the nextpyp binary build did not write $NEXT_DIR/build/cli/nextpyp"
	[ -s "$NEXT_DIR/run/nextPYP.sif" ] || die "next build did not write $NEXT_DIR/run/nextPYP.sif"
	[ -s "$NEXT_DIR/run/reverse-proxy.sif" ] || die "reverse proxy build did not write $NEXT_DIR/run/reverse-proxy.sif"
}

# Bring the pyp checkout up to date, once in a run.
PYP_PULLED=0
pull_pyp() {
	if [ "$PYP_PULLED" = 1 ]; then
		return 0
	fi
	require_clean "$PYP_DIR"
	git -C "$PYP_DIR" pull --ff-only
	PYP_PULLED=1
}

# One hash for every file in a directory: names and contents, whether committed or not.
dir_digest() { # directory
	(
		cd "$1"
		find . -type f -print0 | LC_ALL=C sort -z | xargs -0 -r sha256sum
	) | sha256sum | cut -d ' ' -f 1
}

# One hash for the files named, read in a directory, whether committed or not.
files_digest() { # directory, file...
	local dir=$1
	shift
	(
		cd "$dir"
		# A file that is missing is hashed as the message that says so.
		sha256sum -- "$@" 2>&1 || true
	) | sha256sum | cut -d ' ' -f 1
}

# What the pyp image is built from, one line per input. pyp's own code is not: it ships beside
# the image (pyp-code.tar.gz). The build scripts are read as files from the directory of build.sh,
# which may be another checkout with edits that are not committed. Of the pyp checkout, the image
# copies requirements.txt and external/: the files git tracks there count. The checkouts beside
# pyp that the definition file copies or clones count by their commit.
pyp_inputs() {
	local name dir rev
	printf 'build %s\n' "$(files_digest "$(dirname "$PYP_BUILD")" pyp.def externals.sh pixi-envs.sh build.sh)"
	printf 'requirements %s\n' "$(files_digest "$PYP_DIR" requirements.txt)"
	printf 'external %s\n' "$(git -C "$PYP_DIR" rev-parse HEAD:external 2>/dev/null || echo absent)"
	for name in relion AreTomo2 AreTomo3 MotionCor3 MMM ResMap cryoluge csp2 mojit; do
		dir=$(dirname "$PYP_DIR")/$name
		rev=$(git -C "$dir" rev-parse HEAD 2>/dev/null) || rev=absent
		printf '%s %s\n' "$name" "$rev"
	done
	printf 'intel %s\n' "$INTEL_ROOT"
}

# The record: the inputs, and which image file they made. An image that was replaced by a build
# outside this script no longer matches its record.
pyp_stamp_text() { # image, inputs
	printf '%s\n' "$2"
	printf 'image %s\n' "$(stat -c '%s %Y' "$1")"
}

write_pyp_stamp() { # stamp, image, inputs
	local tmp=$1.tmp.$$
	pyp_stamp_text "$2" "$3" > "$tmp"
	mv -f "$tmp" "$1"
}

# After a build: record it, or say why the next run will build it again.
record_pyp_build() { # stamp, image, inputs
	if [ -w "$(dirname "$1")" ]; then
		write_pyp_stamp "$@"
	else
		warn "cannot write $1: the next run with --pyp auto will build $2 again"
	fi
}

# True when the image there is was built from these inputs. Otherwise prints why not.
pyp_is_current() { # stamp, image, inputs
	local stamp=$1 image=$2 want changed
	if [ ! -s "$image" ]; then
		printf 'there is no image at %s\n' "$image"
		return 1
	fi
	if [ ! -f "$stamp" ]; then
		printf 'nothing records what %s was built from (%s is missing)\n' "$image" "$stamp"
		return 1
	fi
	want=$(pyp_stamp_text "$image" "$3")
	if [ "$(cat "$stamp")" = "$want" ]; then
		return 0
	fi
	changed=$(diff <(cat "$stamp") <(printf '%s\n' "$want") | sed -n 's/^> \([a-z0-9-]*\) .*/\1/p' | tr '\n' ' ')
	printf 'changed since the last recorded build: %s\n' "${changed% }"
	return 1
}

built_on() { # image
	date -d "@$(stat -c %Y "$1")" '+built %Y-%m-%d %H:%M'
}

# apptainer/build.sh, as root. The image path goes as an argument: sudo keeps only INTEL_ROOT
# of the environment.
run_pyp_build() {
	ensure_sudo
	(
		cd "$PYP_DIR"
		time sudo --preserve-env=INTEL_ROOT "$PYP_BUILD" --sif "$SCRATCH_SIF"
	) || die "pyp build failed"
}

build_pyp() {
	local vars=$INTEL_ROOT/compilers_and_libraries/linux/bin/compilervars.sh
	local inputs reason
	require_clean "$PYP_DIR"
	[ -f "$PYP_BUILD" ] || die "pyp build script not found: $PYP_BUILD"
	[ -f "$vars" ] || die "Intel compiler script not found: $vars"
	export INTEL_ROOT
	pull_pyp
	log_rev "pyp" "$PYP_DIR"
	require_pyp_inputs
	# Read before the build starts: a file that changes during the hours it takes must make
	# the next run build again.
	inputs=$(pyp_inputs)
	printf '%s\n' "$inputs" | sed 's/^/pyp input: /'

	if [ "$PYP_MODE" = reuse ]; then
		[ -s "$SCRATCH_SIF" ] || die "--pyp reuse: there is no image at $SCRATCH_SIF"
		write_pyp_stamp "$PYP_STAMP" "$SCRATCH_SIF" "$inputs"
		printf 'pyp: keeping %s and recording it as built from the inputs above (--pyp reuse)\n' "$SCRATCH_SIF"
		return 0
	fi

	if [ "$PYP_MODE" = auto ]; then
		if reason=$(pyp_is_current "$PYP_STAMP" "$SCRATCH_SIF" "$inputs"); then
			printf 'pyp: nothing it is built from changed; keeping %s (%s)\n' "$SCRATCH_SIF" "$(built_on "$SCRATCH_SIF")"
			return 0
		fi
		printf 'pyp: building the container: %s\n' "$reason"
	fi
	printf 'pyp build INTEL_ROOT=%s\n' "$INTEL_ROOT"
	run_pyp_build
	[ -s "$SCRATCH_SIF" ] || die "pyp build did not write $SCRATCH_SIF"
	record_pyp_build "$PYP_STAMP" "$SCRATCH_SIF" "$inputs"
}

# The sha256 of the pyp image. It is kept with the image's size and time, and taken again
# only when the image changed.
pyp_image_sha256() {
	local key size mtime hash
	key=$(stat -c '%s %Y' "$SCRATCH_SIF") || die "missing $SCRATCH_SIF"
	if [ -f "$PYP_SIF_SHA256" ] && read -r size mtime hash < "$PYP_SIF_SHA256"; then
		if [ "$size $mtime" = "$key" ] && [ "${#hash}" -eq 64 ]; then
			printf '%s\n' "$hash"
			return 0
		fi
	fi
	printf 'hashing %s\n' "$SCRATCH_SIF" >&2
	hash=$(sha256sum "$SCRATCH_SIF" | cut -d ' ' -f 1)
	[ "${#hash}" -eq 64 ] || die "could not hash $SCRATCH_SIF"
	if [ -w "$(dirname "$PYP_SIF_SHA256")" ]; then
		write_file "$PYP_SIF_SHA256" "$key $hash"
	fi
	printf '%s\n' "$hash"
}

# pyp.sif into the staging tree. When the channel's build already has this very image, link it
# instead of copying 57 GB: published builds are never changed, only removed.
stage_pyp_image() { # sha256 of SCRATCH_SIF
	local cur old
	cur=$(current_build)
	if [ -n "$cur" ] && [ -f "$BUILDS/$cur/pyp.sif" ] && [ -f "$BUILDS/$cur/SHA256SUMS" ]; then
		old=$(awk '$2 == "pyp.sif" { print $1 }' "$BUILDS/$cur/SHA256SUMS")
		if [ "$old" = "$1" ] && ln "$BUILDS/$cur/pyp.sif" "$incoming/pyp.sif" 2>/dev/null; then
			printf '%s\n' pyp.sif >> "$incoming_files"
			printf 'linked pyp.sif from %s: the image did not change\n' "$cur"
			return 0
		fi
	fi
	stage_file "$SCRATCH_SIF" pyp.sif
}

# pyp's code at the pyp checkout's commit, for this image (apptainer/bundle.sh beside build.sh).
stage_pyp_code() { # sha256 of SCRATCH_SIF
	local bundle
	bundle=$(dirname "$PYP_BUILD")/bundle.sh
	[ -f "$bundle" ] || die "missing $bundle: the pyp checkout of PYP_BUILD has no bundle script"
	printf '%s\n' pyp-code.tar.gz >> "$incoming_files"
	bash "$bundle" --repo "$PYP_DIR" --commit HEAD --image-sha256 "$1" --out "$incoming/pyp-code.tar.gz" \
		|| die "could not make pyp-code.tar.gz"
}

# What the build stages make. Checked when publishing starts, never before the builds run.
require_containers() {
	[ -s "$NEXT_DIR/build/cli/nextpyp" ] \
		|| die "missing $NEXT_DIR/build/cli/nextpyp: the next stage builds it (or, in $NEXT_DIR: scripts/build-cli.sh build)"
	[ -s "$NEXT_DIR/run/nextPYP.sif" ] || die "missing $NEXT_DIR/run/nextPYP.sif"
	[ -s "$NEXT_DIR/run/reverse-proxy.sif" ] || die "missing $NEXT_DIR/run/reverse-proxy.sif"
	[ -s "$SCRATCH_SIF" ] || die "missing $SCRATCH_SIF"
}

require_next_inputs() {
	local rel
	for rel in \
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
	for rel in run/install run/install-cli; do
		grep -q '__CORE_SHA256__' "$NEXT_DIR/$rel" \
			|| die "$NEXT_DIR/$rel has no __CORE_SHA256__ placeholder to replace"
	done
}

require_pyp_inputs() {
	local name
	for name in pyp_clean.sh pyp_csp.sh pyp_export.sh pyp_gain.sh pyp_mask.sh pyp_prl.sh pyp_rlp.sh; do
		[ -f "$PYP_DIR/src/$name" ] || die "missing $PYP_DIR/src/$name"
	done
}

run_installer_tests() {
	local check=$NEXT_DIR/scripts/check-installer.sh
	local scripts
	# NP_RELEASE_SCRIPTS is this repo's scripts directory: the release scripts
	# under test are the ones that are running this release.
	scripts=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
	# The suite's non-interactive cases decide that from stdin, not from the
	# session that launched the release. A tmux terminal would answer the prompts.
	if [ -x "$check" ]; then
		# Every installer check in one command: syntax, the nextpyp program's lints and
		# unit tests, and the scenarios under run/tests. It tests the checkout that is
		# being released.
		printf 'running %s\n' "$check"
		NP_RELEASE_SCRIPTS=$scripts "$check" </dev/null
		return
	fi
	die "installer check not found: $check"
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
	[ -r "$src" ] || die "cannot read $src"
	mkdir -p "$incoming/$(dirname "$rel")"
	dest=$incoming/$rel
	# Every staged file is written to the file table. The manifest is made from that
	# table and from nothing else.
	printf '%s\n' "$rel" >> "$incoming_files"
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
	printf '%s\n' "$rel" >> "$incoming_files"
	sed "s/__TARGET_VERSION__/${VERSION}/g" "$src" > "$incoming/$rel"
	if grep -q '__TARGET_VERSION__' "$incoming/$rel"; then
		die "$rel still contains __TARGET_VERSION__"
	fi
	if ! grep -q "version=\"${VERSION}\"" "$incoming/$rel"; then
		die "$rel does not set version=\"${VERSION}\""
	fi
	chmod a+r "$incoming/$rel"
}

# ./install and ./install-cli: the version, and the SHA-256 of the nextpyp program of this
# build. The script checks the program against that hash before it runs it, which is what
# ties a downloaded ./install to the release it was published with.
stage_bootstrap() {
	local src=$1 rel=$2 core_hash
	stage_versioned "$src" "$rel"
	core_hash=$(sha256sum "$NEXT_DIR/build/cli/nextpyp" | cut -d' ' -f1)
	[ "${#core_hash}" -eq 64 ] || die "could not hash $NEXT_DIR/build/cli/nextpyp"
	sed -i "s/__CORE_SHA256__/${core_hash}/g" "$incoming/$rel"
	if grep -q '__CORE_SHA256__' "$incoming/$rel"; then
		die "$rel still contains __CORE_SHA256__"
	fi
	grep -q "core_sha256=\"${core_hash}\"" "$incoming/$rel" \
		|| die "$rel does not carry the hash of the nextpyp program"
}

# ---- builds and channels ------------------------------------------------------------------
#
#   $RELEASE_ROOT/$CHANNEL                   link to .builds/<build>: what people download
#   $BUILDS/<channel>@<utc>-<rev>-<rand>/    one complete build, never changed once exposed
#   $BUILDS/<build>.files                    its file table
#   $BUILDS/<build>.checked                  written by the check stage: hash of the manifest it checked
#   $BUILDS/<channel>.pending                name of the build that is staged and not yet exposed
#   $BUILDS/<channel>.history                one line per switch of the channel
#   $BUILDS/<channel>.lock                   one release of a channel at a time
#   $RELEASE_ROOT/.docs/<channel>/           the documentation tree; every build links to it as docs
#
# Every removal below names its target with ${VAR:?}: an empty variable stops the script
# instead of widening what is removed.

# For the tests: stop dead, as kill -9 would, when the run reaches the named step.
stop_at() { # step name
	if [ "${RELEASE_STOP_AT:-}" = "$1" ]; then
		printf 'release-nightly: RELEASE_STOP_AT=%s\n' "$1"
		kill -9 $$
	fi
}

# Write a small file so a reader sees the old text or the new, never half.
write_file() { # path, text
	printf '%s\n' "$2" > "$1.new.$$"
	mv -f "$1.new.$$" "$1"
}

# The build the channel serves now. Empty when the channel is not a link to a build.
current_build() {
	local target
	[ -L "$NIGHTLY" ] || return 0
	target=$(readlink "$NIGHTLY")
	target=${target%/}
	case $target in
		.builds/*) printf '%s\n' "${target#.builds/}" ;;
	esac
}

# The staged build that waits for sign, check or expose. Status 1 when there is none.
pending_build() {
	local name
	[ -f "$BUILDS/$CHANNEL.pending" ] || return 1
	IFS= read -r name < "$BUILDS/$CHANNEL.pending" || return 1
	case $name in
		"$CHANNEL"@*) ;;
		*) return 1 ;;
	esac
	[ -d "$BUILDS/$name" ] || return 1
	printf '%s\n' "$name"
}

# Remove one build of this channel and the records beside it.
remove_build() { # build name
	case $1 in
		"$CHANNEL"@*) ;;
		*) die "not a build of $CHANNEL: $1" ;;
	esac
	rm -rf "${BUILDS:?}/${1:?}" "${BUILDS:?}/${1:?}.files" "${BUILDS:?}/${1:?}.checked"
}

history_add() { # build, version, action
	printf '%s\t%s\t%s\t%s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$1" "$2" "$3" >> "$BUILDS/$CHANNEL.history"
}

require_converted() {
	local converting=""
	if [ -f "$BUILDS/$CHANNEL.converting" ]; then
		IFS= read -r converting < "$BUILDS/$CHANNEL.converting" || converting=""
	fi
	[ -z "$converting" ] \
		|| die "a conversion of $CHANNEL was interrupted and the channel may be missing. Finish it first: $0 --convert"
	[ -L "$NIGHTLY" ] && [ -n "$(current_build)" ] && return 0
	if [ -d "$NIGHTLY" ] && [ ! -L "$NIGHTLY" ]; then
		die "$NIGHTLY is still a plain directory. Convert it once, at a quiet time: $0 --convert (with the same NIGHTLY or RELEASE_ROOT and CHANNEL)"
	fi
	if [ ! -e "$NIGHTLY" ] && [ ! -L "$NIGHTLY" ]; then
		# A channel that never existed: the first expose creates it.
		return 0
	fi
	die "$NIGHTLY is a link that does not point into .builds/: $(readlink "$NIGHTLY" 2>/dev/null || true)"
}

# Point the channel at a build. rename(2) replaces the old link in one step: a reader gets
# the old build or the new one, and the channel is never missing.
flip_channel() { # build
	local link=$RELEASE_ROOT/.$CHANNEL.link.$$
	[ -d "$BUILDS/$1" ] || die "no such build: $BUILDS/$1"
	ln -sfn ".builds/$1" "$link"
	if ! mv -T "$link" "$NIGHTLY"; then
		die "could not switch $NIGHTLY to $1"
	fi
}

# Remove this channel's builds that are neither published, pending, nor among the last
# RELEASE_KEEP published. A build made by --convert holds whatever was in the old channel
# directory and is never removed here.
prune_builds() {
	local keep="" name dir current pending n=0
	current=$(current_build)
	pending=$(pending_build || true)
	keep=" $current $pending "
	if [ -f "$BUILDS/$CHANNEL.history" ]; then
		while IFS= read -r name; do
			[ -n "$name" ] || continue
			case $keep in
				*" $name "*) continue ;;
			esac
			[ -d "$BUILDS/$name" ] || continue
			n=$((n + 1))
			[ "$n" -lt "$RELEASE_KEEP" ] || break
			keep="$keep$name "
		done < <(awk -F '\t' '{ print $2 }' "$BUILDS/$CHANNEL.history" | tac | awk '!seen[$0]++')
	fi
	for dir in "$BUILDS/$CHANNEL"@*; do
		[ -d "$dir" ] || continue
		name=${dir##*/}
		case $name in
			"$CHANNEL"@converted-*) continue ;;
		esac
		case $keep in
			*" $name "*) continue ;;
		esac
		printf 'removing old build %s\n' "$name"
		remove_build "$name"
	done
}

# A numbered version does not change once people have installed it.
refuse_silent_republish() {
	local when
	case $VERSION in
		[0-9]*.[0-9]*) ;;
		*) return 0 ;;
	esac
	[ -f "$BUILDS/$CHANNEL.history" ] || return 0
	when=$(awk -F '\t' -v v="$VERSION" '$3 == v && $4 == "publish" { when = $1 } END { print when }' "$BUILDS/$CHANNEL.history")
	[ -n "$when" ] || return 0
	[ "$REPUBLISH" = 1 ] && {
		warn "$(printf 'version %s was already published on %s at %s and is being replaced (--republish)' "$VERSION" "$CHANNEL" "$when")"
		return 0
	}
	die "version $VERSION was already published on $CHANNEL at $when. Installed copies would no longer match. Use a new version number, or --republish to replace it knowingly."
}

publish_tree() {
	local name build old launcher count image_sha256
	require_converted
	refuse_silent_republish
	# A build staged by an earlier run and never exposed is replaced by this one.
	if old=$(pending_build); then
		printf 'discarding the staged build %s\n' "$old"
		write_file "$BUILDS/$CHANNEL.pending" ""
		remove_build "$old"
	fi
	incoming=$(mktemp -d "$BUILDS/$CHANNEL@$(date -u +%Y%m%dT%H%M%SZ)-$(git -C "$NEXT_DIR" rev-parse --short=10 HEAD 2>/dev/null || echo norev)-XXXXXX")
	chmod 755 "$incoming"
	incoming_files=$incoming.files
	: > "$incoming_files"
	build=${incoming##*/}
	printf 'staging build %s\n' "$build"
	log_rev "next" "$NEXT_DIR"
	log_rev "pyp" "$PYP_DIR"

	stage_bootstrap "$NEXT_DIR/run/install" install
	stage_bootstrap "$NEXT_DIR/run/install-cli" install-cli
	stage_file "$NEXT_DIR/run/host-processor" host-processor
	stage_file "$NEXT_DIR/run/user-processor" user-processor
	stage_file "$NEXT_DIR/run/nextpyp" nextpyp
	stage_file "$NEXT_DIR/run/uninstall" uninstall
	stage_versioned "$NEXT_DIR/run/install-rprox" install-rprox
	stage_file "$NEXT_DIR/run/reverse-proxy.sif" reverse-proxy.sif
	stage_file "$NEXT_DIR/run/startrprox" startrprox
	stage_file "$NEXT_DIR/run/stoprprox" stoprprox
	stage_file "$NEXT_DIR/run/uninstall-rprox" uninstall-rprox
	stage_file "$NEXT_DIR/build/cli/nextpyp" lib/nextpyp-core
	# Three small files for the nextpyp command of a test build from before the installer
	# was rebuilt: it lists them among the files of a release, loads lib/nextpyp-ops.sh, and
	# is told there to run ./install --replace. Drop them when no such install is left.
	stage_file "$NEXT_DIR/run/lib/nextpyp-ops.sh" lib/nextpyp-ops.sh
	stage_file "$NEXT_DIR/run/lib/nextpyp-phase2.sh" lib/nextpyp-phase2.sh
	stage_file "$NEXT_DIR/run/nextpyp-config" nextpyp-config
	stage_file "$NEXT_DIR/run/workflows/spr_tutorial.toml" workflows/spr_tutorial.toml
	stage_file "$NEXT_DIR/run/workflows/tomo_tutorial.toml" workflows/tomo_tutorial.toml
	stage_file "$NEXT_DIR/run/workflows/class_tutorial.toml" workflows/class_tutorial.toml
	stage_file "$NEXT_DIR/run/cluster-templates/default.peb" templates/default.peb
	stage_file "$NEXT_DIR/run/nextPYP.sif" nextPYP.sif
	image_sha256=$(pyp_image_sha256)
	stage_pyp_image "$image_sha256"
	stage_pyp_code "$image_sha256"

	for name in pyp_clean.sh pyp_csp.sh pyp_export.sh pyp_gain.sh pyp_mask.sh pyp_prl.sh pyp_rlp.sh; do
		stage_file "$PYP_DIR/src/$name" "cli/$name"
	done

	# install-cli downloads cli/launcher. Nothing built it until now: the copy on the server
	# is from 2024. Take a fresh one when it was built; otherwise carry the published one
	# over, and say so, because a build no longer inherits files by being written in place.
	launcher=$LAUNCHER
	if [ ! -f "$launcher" ]; then
		[ -f "$NIGHTLY/cli/launcher" ] \
			|| die "no pyp launcher at $LAUNCHER and none published in $NIGHTLY/cli to carry over. Build it with: PYP_DIR=$PYP_DIR scripts/build-cli.sh launcher, or set LAUNCHER."
		launcher=$NIGHTLY/cli/launcher
		warn "$(printf 'no pyp launcher at %s; carrying over the published cli/launcher (%s)' \
			"$LAUNCHER" "$(date -u -r "$launcher" +%Y-%m-%d)")"
	fi
	stage_file "$launcher" cli/launcher
	stop_at staged

	# cp -p keeps the build tree's group-write (770 -> 774 after a+r).
	# Published release files only need read, plus execute when the file is a binary.
	count=0
	while IFS= read -r name; do
		[ -n "$name" ] || continue
		chmod a+rX,go-w "$incoming/$name"
		count=$((count + 1))
	done < "$incoming_files"
	[ "$count" -gt 0 ] || die "nothing was staged for publish"
	find "$incoming" -type d -exec chmod a+rx,go-w {} +
	chmod a+rx,go-w "$incoming/nextPYP.sif"
	chmod a+r,go-w "$incoming/pyp.sif"
	# The documentation is published separately and outlives a build.
	if [ -d "$RELEASE_ROOT/.docs/$CHANNEL" ]; then
		ln -s "../../.docs/$CHANNEL" "$incoming/docs"
	fi

	write_file "$BUILDS/$CHANNEL.pending" "$build"
	printf 'staged %s files in %s\n' "$count" "$incoming"
	printf '%s still serves %s\n' "$NIGHTLY" "$(current_build)"
	incoming=""
	incoming_files=""
}

sign_release() {
	local sign_script host build tree
	build=$(pending_build) || die "no staged build to sign. Run: $0 --from publish"
	tree=$BUILDS/$build
	sign_script=$(CDPATH= cd -- "$(dirname "$0")" && pwd)/release-sign.sh
	[ -f "$sign_script" ] || die "release-sign.sh not found next to this script"
	host=$(hostname -s)
	printf 'signing %s\n' "$tree"
	# Signing writes a new manifest: an earlier check no longer stands.
	write_file "$tree.checked" "unchecked"
	if [ "$host" = "$SIGN_HOST" ]; then
		sh "$sign_script" "$tree" --expect "$tree.files" --keyring "$RELEASE_ROOT/nextpyp-archive-keyring.gpg"
	else
		ssh -o BatchMode=yes -o ConnectTimeout=20 -o ServerAliveInterval=30 \
			"${SIGN_USER}@${SIGN_HOST}" \
			"sh '$sign_script' '$tree' --expect '$tree.files' --keyring '$RELEASE_ROOT/nextpyp-archive-keyring.gpg'"
	fi
	stop_at signed
}

# True for a numbered version (1.2.3), false for a channel name such as test or nightly.
numbered_version() {
	case $VERSION in
		*[!0-9.]* | "" | *..* | .* | *.) return 1 ;;
	esac
	case $VERSION in
		[0-9]*.[0-9]*.[0-9]*) return 0 ;;
	esac
	return 1
}

# The wheel of the command-line tools. A wheel is published once and can never be replaced,
# so only a numbered version gets one, and uploading is a decision of its own.
pypi_release() {
	local wheels wheel script_dir
	if ! numbered_version; then
		printf 'pypi: %s is not a numbered version; no wheel is built\n' "$VERSION"
		return 0
	fi
	script_dir=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
	wheels=$RELEASE_ROOT/.wheels
	mkdir -p "$wheels"
	wheel=$(sh "$script_dir/build-wheel.sh" "$NIGHTLY" "$VERSION" "$wheels") \
		|| die "could not build the wheel of the command-line tools"
	printf 'built %s\n' "$wheel"
	if [ "${PYPI_UPLOAD:-}" != true ]; then
		printf 'pypi: not uploaded. To publish it: PYPI_UPLOAD=true %s --from pypi --version %s\n' "$0" "$VERSION"
		return 0
	fi
	command -v twine >/dev/null 2>&1 || die "PYPI_UPLOAD=true, but twine is not installed (pip install twine)"
	twine upload --non-interactive "$wheel" || die "the upload to PyPI failed; the wheel is at $wheel"
	printf 'uploaded %s to PyPI\n' "${wheel##*/}"
}

# What every release must hold for ./install and ./install-cli to work. The installers take
# their file list from the signed manifest; this is the floor below which a build is refused.
required_names() {
	printf '%s\n' install install-cli uninstall nextpyp lib/nextpyp-core \
		nextPYP.sif pyp.sif pyp-code.tar.gz reverse-proxy.sif host-processor user-processor \
		workflows/spr_tutorial.toml workflows/tomo_tutorial.toml workflows/class_tutorial.toml \
		templates/default.peb cli/launcher \
		cli/pyp_clean.sh cli/pyp_csp.sh cli/pyp_export.sh cli/pyp_gain.sh cli/pyp_mask.sh \
		cli/pyp_prl.sh cli/pyp_rlp.sh
}

sums_have() {
	local name=$1
	awk -v n="$name" '$2 == n { found=1 } END { exit found ? 0 : 1 }' "$tree/SHA256SUMS"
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

# Check a build: the staged one when there is one, otherwise the published channel.
check_release() {
	local name f script_dir reported build=""
	if build=$(pending_build); then
		tree=$BUILDS/$build
	else
		build=""
		tree=$NIGHTLY
		printf 'no staged build; checking what %s serves\n' "$NIGHTLY"
	fi
	printf 'checking %s\n' "$tree"
	[ -f "$tree/SHA256SUMS" ] || die "missing $tree/SHA256SUMS"
	[ -f "$tree/SHA256SUMS.asc" ] || die "missing $tree/SHA256SUMS.asc: the build is not signed. Run: $0 --from sign"
	script_dir=$(CDPATH= cd -- "$(dirname "$0")" && pwd)
	if [ -n "$build" ]; then
		# Exactly the files of the table: nothing missing, nothing extra.
		sh "$script_dir/release-checksums.sh" --check --expect "$tree.files" "$tree"
	else
		sh "$script_dir/release-checksums.sh" --check "$tree"
	fi
	# The signature, with the published keyring and nothing else. The signing host proved it
	# when it signed; this proves the files were not changed since.
	if command -v gpg >/dev/null 2>&1; then
		[ -f "$RELEASE_ROOT/nextpyp-archive-keyring.gpg" ] \
			|| die "no published keyring at $RELEASE_ROOT/nextpyp-archive-keyring.gpg"
		verify_home=$(mktemp -d)
		chmod 700 "$verify_home"
		if ! gpg --homedir "$verify_home" --batch --no-default-keyring \
			--keyring "$RELEASE_ROOT/nextpyp-archive-keyring.gpg" \
			--verify "$tree/SHA256SUMS.asc" "$tree/SHA256SUMS" >/dev/null 2>&1; then
			die "the signature of $tree/SHA256SUMS does not verify with the published keyring"
		fi
		printf 'signature verified with the published keyring\n'
	else
		warn 'gpg is not installed here; the signature was verified on the signing host only'
	fi
	# A numbered release is one version everywhere: the website and pyp take theirs from
	# nextpyp.toml in the pyp repository, and so does the nextpyp program when it is built.
	# A channel name (test, nightly) is not a version, so there is nothing to compare.
	if numbered_version; then
		reported=$("$tree/lib/nextpyp-core" --version 2>/dev/null) \
			|| die "could not run $tree/lib/nextpyp-core --version"
		if [ "$reported" != "nextpyp $VERSION" ]; then
			die "this release is $VERSION, but its nextpyp program reports \"$reported\". Set version = \"$VERSION\" in nextpyp.toml of the pyp repository and build again (--from pyp), or release the version that file names."
		fi
		printf 'the nextpyp program reports version %s\n' "$VERSION"
	fi
	for f in install install-cli install-rprox; do
		if grep -q '__TARGET_VERSION__' "$tree/$f"; then
			die "$f still contains __TARGET_VERSION__"
		fi
		if ! grep -q "version=\"${VERSION}\"" "$tree/$f"; then
			die "$f does not set version=\"${VERSION}\""
		fi
	done
	while IFS= read -r name; do
		[ -n "$name" ] || continue
		sums_have "$name" || die "SHA256SUMS has no entry for $name"
		[ -f "$tree/$name" ] || die "missing $tree/$name"
	done < <(required_names | LC_ALL=C sort -u)
	# The hash ./install carries is that of the program in this very build.
	for f in install install-cli; do
		grep -q "core_sha256=\"$(sha256sum "$tree/lib/nextpyp-core" | cut -d' ' -f1)\"" "$tree/$f" \
			|| die "$f does not carry the hash of this build's lib/nextpyp-core"
	done
	apptainer inspect "$tree/nextPYP.sif" >/dev/null
	apptainer inspect "$tree/pyp.sif" >/dev/null
	apptainer inspect "$tree/reverse-proxy.sif" >/dev/null
	for f in \
		"$tree/install" \
		"$tree/install-cli" \
		"$tree/host-processor" \
		"$tree/user-processor" \
		"$tree/nextpyp" \
		"$tree/uninstall" \
		"$tree/install-rprox" \
		"$tree/startrprox" \
		"$tree/stoprprox" \
		"$tree/uninstall-rprox" \
		"$tree"/cli/*.sh
	do
		[ -f "$f" ] || continue
		if is_shell_script "$f"; then
			bash -n "$f"
		fi
	done
	if [ -n "$build" ]; then
		# expose only takes a build whose manifest is the one checked here.
		write_file "$tree.checked" "$(sha256sum < "$tree/SHA256SUMS" | cut -d ' ' -f 1)"
	fi
	printf 'checks passed for %s\n' "$VERSION"
}

expose_release() {
	local build tree previous
	if ! build=$(pending_build); then
		printf 'no staged build to expose; %s keeps serving %s\n' "$NIGHTLY" "$(current_build)"
		return 0
	fi
	tree=$BUILDS/$build
	[ -f "$tree/SHA256SUMS.asc" ] || die "the staged build is not signed. Run: $0 --from sign"
	[ -f "$tree.checked" ] || die "the staged build was not checked. Run: $0 --from check"
	[ "$(cat "$tree.checked")" = "$(sha256sum < "$tree/SHA256SUMS" | cut -d ' ' -f 1)" ] \
		|| die "the staged build was signed or changed after it was checked. Run: $0 --from check"
	require_converted
	previous=$(current_build)
	stop_at before-switch
	flip_channel "$build"
	stop_at switched
	history_add "$build" "$VERSION" publish
	write_file "$BUILDS/$CHANNEL.pending" ""
	printf 'published %s -> .builds/%s\n' "$NIGHTLY" "$build"
	[ -z "$previous" ] || printf 'previous build %s is kept; to go back: %s --rollback\n' "$previous" "$0"
	prune_builds
}

# One time per channel: the channel directory becomes a build, and a link takes its place.
convert_channel() {
	local build="" marker=$BUILDS/$CHANNEL.converting
	# The marker names the build while a conversion is under way, and is blank otherwise.
	if [ -f "$marker" ]; then
		IFS= read -r build < "$marker" || build=""
	fi
	if [ -n "$build" ]; then
		# An earlier --convert stopped between its two renames. Finish it.
		[ -d "$BUILDS/$build" ] || [ -d "$NIGHTLY" ] \
			|| die "$marker names $build, which is not in $BUILDS. Look at $RELEASE_ROOT by hand."
		printf 'finishing an interrupted conversion of %s\n' "$CHANNEL"
	elif [ -L "$NIGHTLY" ]; then
		[ -n "$(current_build)" ] || die "$NIGHTLY is a link that does not point into .builds/"
		printf '%s is already a link to .builds/%s\n' "$NIGHTLY" "$(current_build)"
		return 0
	else
		[ -d "$NIGHTLY" ] || die "release directory not found: $NIGHTLY"
		build=$CHANNEL@converted-$(date -u +%Y%m%dT%H%M%SZ)
		write_file "$marker" "$build"
	fi
	stop_at convert-marked
	if [ -d "$NIGHTLY" ] && [ ! -L "$NIGHTLY" ]; then
		# From here until the link is in place the channel does not exist.
		mv "$NIGHTLY" "$BUILDS/$build"
		stop_at convert-moved
	fi
	[ -L "$NIGHTLY" ] || flip_channel "$build"
	# The documentation tree moves out of the build, so the next build can link to it.
	if [ -d "$BUILDS/$build/docs" ] && [ ! -L "$BUILDS/$build/docs" ]; then
		mkdir -p "$RELEASE_ROOT/.docs"
		[ ! -e "$RELEASE_ROOT/.docs/$CHANNEL" ] || die "$RELEASE_ROOT/.docs/$CHANNEL already exists; the docs of $build were left in place"
		mv "$BUILDS/$build/docs" "$RELEASE_ROOT/.docs/$CHANNEL"
		ln -s "../../.docs/$CHANNEL" "$BUILDS/$build/docs"
		printf 'documentation moved to %s\n' "$RELEASE_ROOT/.docs/$CHANNEL"
	fi
	history_add "$build" converted convert
	write_file "$marker" ""
	printf 'converted: %s -> .builds/%s\n' "$NIGHTLY" "$build"
	printf 'the old directory is kept as %s and is never removed by this script\n' "$BUILDS/$build"
}

# Switch the channel back to the build that was published before the current one.
rollback_channel() {
	local current previous="" name
	current=$(current_build)
	[ -n "$current" ] || die "$NIGHTLY is not a link to a build; there is nothing to roll back to"
	[ -f "$BUILDS/$CHANNEL.history" ] || die "no history for $CHANNEL"
	while IFS= read -r name; do
		[ -n "$name" ] && [ "$name" != "$current" ] && [ -d "$BUILDS/$name" ] || continue
		previous=$name
		break
	done < <(awk -F '\t' '{ print $2 }' "$BUILDS/$CHANNEL.history" | tac | awk '!seen[$0]++')
	[ -n "$previous" ] || die "no earlier build of $CHANNEL is left in $BUILDS"
	flip_channel "$previous"
	history_add "$previous" rollback rollback
	printf 'rolled back: %s -> .builds/%s (was %s)\n' "$NIGHTLY" "$previous" "$current"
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
		--pyp)
			[ $# -ge 2 ] || die "missing value for --pyp"
			PYP_MODE=$2
			shift 2
			;;
		--pyp=*)
			PYP_MODE=${1#--pyp=}
			shift
			;;
		--republish)
			REPUBLISH=1
			shift
			;;
		--convert)
			ACTION=convert
			shift
			;;
		--rollback)
			ACTION=rollback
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

stage_rank "$FROM" >/dev/null || die "unknown stage: $FROM (next, pyp, publish, sign, check, expose, pypi)"
case $PYP_MODE in
	always|auto|reuse) ;;
	*) die "unknown --pyp mode: $PYP_MODE (always, auto, reuse)" ;;
esac
case $CHANNEL in
	""|*[!0-9A-Za-z._-]*|[!0-9A-Za-z]*) die "not a channel name: $CHANNEL" ;;
esac
case $RELEASE_KEEP in
	""|*[!0-9]*|0) die "RELEASE_KEEP must be a number, at least 1: $RELEASE_KEEP" ;;
esac
case $VERSION in
	""|*[!0-9A-Za-z._+-]*|[!0-9A-Za-z]*)
		die "version must start with a letter or digit and use only letters, digits, and . _ + -: $VERSION"
		;;
esac

LOG=${RELEASE_LOG:-${HOME:-/tmp}/release-nightly-$(date -u +%Y%m%dT%H%M%SZ).log}
mkdir -p "$(dirname "$LOG")"
touch "$LOG"
printf 'release-nightly: log %s\n' "$LOG" >&2
# The screen keeps the colours; the log gets the same text without escape codes.
exec > >(tee >(sed -u 's/\x1b\[[0-9;]*m//g' >>"$LOG")) 2>&1

printf 'release-nightly: start %s from %s version %s\n' "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$FROM" "$VERSION"
printf 'BUILD_HOST=%s SIGN_HOST=%s RELEASE_ROOT=%s CHANNEL=%s\n' "$BUILD_HOST" "$SIGN_HOST" "$RELEASE_ROOT" "$CHANNEL"

[ -d "$RELEASE_ROOT" ] || die "release root not found: $RELEASE_ROOT"
mkdir -p "$BUILDS"
exec 8>"$BUILDS/$CHANNEL.lock"
flock -n 8 || die "another release-nightly holds $BUILDS/$CHANNEL.lock"

# A publish that fails or is interrupted removes what it staged. The channel was never
# touched: it still serves the previous build.
incoming=""
incoming_files=""
tree=""
verify_home=""
cleanup() {
	if [ -n "$incoming" ] && [ -d "$incoming" ]; then
		remove_build "${incoming##*/}"
	fi
	if [ -n "$verify_home" ] && [ -d "$verify_home" ]; then
		find "$verify_home" -mindepth 1 -delete 2>/dev/null || true
		rmdir "$verify_home" 2>/dev/null || true
	fi
	if [ -L "$RELEASE_ROOT/.$CHANNEL.link.$$" ]; then
		unlink "$RELEASE_ROOT/.$CHANNEL.link.$$"
	fi
}
trap cleanup EXIT

case $ACTION in
	convert)
		convert_channel
		exit 0
		;;
	rollback)
		rollback_channel
		exit 0
		;;
esac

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
	# Found now, not after a build of some hours.
	if [ "$PYP_MODE" != always ]; then
		[ -w "$(dirname "$PYP_STAMP")" ] \
			|| die "--pyp $PYP_MODE keeps its record in $PYP_STAMP, and that directory is not writable. Set PYP_STAMP to a file that is."
	fi
	if [ -z "${TMUX:-}" ]; then
		warn 'not inside tmux. A dropped session stops the build.'
	fi
fi

for name in next pyp publish sign check expose pypi; do
	if reaches "$name"; then STAGE_TOTAL=$((STAGE_TOTAL + 1)); fi
done
if reaches next; then
	stage next "build the website and proxy containers and the nextpyp program"
	build_next
fi
if reaches pyp; then
	case $PYP_MODE in
		always) stage pyp "build the pyp container" ;;
		auto) stage pyp "build the pyp container, if what it is built from changed" ;;
		reuse) stage pyp "keep the pyp container there is" ;;
	esac
	build_pyp
fi
if reaches publish; then
	stage publish "run the installer tests and stage the build"
	require_next_inputs
	require_pyp_inputs
	require_containers
	run_installer_tests
	publish_tree
fi
if reaches sign; then
	stage sign "sign SHA256SUMS on $SIGN_HOST"
	sign_release
fi
if reaches check; then
	stage check "check the staged build"
	check_release
fi
if reaches expose; then
	stage expose "switch $CHANNEL to the new build"
	expose_release
fi
if reaches pypi; then
	stage pypi "the wheel of the command-line tools"
	pypi_release
fi

printf '\n%srelease-nightly: done %s%s\n' "$C_OK" "$(date -u +%Y-%m-%dT%H:%M:%SZ)" "$C_OFF"

exit 0
}
