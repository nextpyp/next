#!/bin/sh
# Build, test or lint the nextpyp binary (src/cli) with cargo inside rustc.sif.
#
# The image is the only supported toolchain: it links against glibc 2.17, so
# the binary runs on EL8, EL9 and Ubuntu 20.04 and later. Never build with a
# cargo that links against the build machine's own glibc.
#
# Usage: scripts/build-cli.sh [build | launcher | test | clippy | fmt | fmt-check | cargo <args...>]
#   build      release build, copied to build/cli/nextpyp   (default)
#   launcher   pyp's command-line launcher (src/launcher in the pyp repository), built to
#              build/pypLauncher/release/launcher, which a release publishes as cli/launcher
#   test       cargo test
#   clippy     cargo clippy, warnings are errors
#   fmt        rewrite the sources with rustfmt
#   fmt-check  fail when rustfmt would change a file
#   cargo ...  run any cargo command in the crate
#
# NP_RUSTC_SIF names the image when it is not in one of the usual places.
#
# The program reports the nextPYP version, the one in nextpyp.toml of the pyp repository
# (which the website and pyp read too). The repository is PYP_DIR when that is set (the
# release script sets it), else pypDir in local.properties, as Gradle finds it, else ../pyp
# beside this one. NEXTPYP_VERSION names the version when none of them is there.
set -eu

root=$(CDPATH='' cd -- "$(dirname "$0")/.." && pwd)
crate=$root/src/cli
registry=$root/build/cargoRegistry
out=$root/build/cli

die() {
	echo "ERROR: $1" >&2
	shift
	for line in "$@"; do
		echo "       $line" >&2
	done
	exit 3
}

find_sif() {
	for candidate in "${NP_RUSTC_SIF:-}" "$root/run/rustc.sif" \
		/nfs/bartesaghilab/ab690/nextpyp/apptainer/next/run/rustc.sif
	do
		if [ -n "$candidate" ] && [ -r "$candidate" ]; then
			printf '%s\n' "$candidate"
			return 0
		fi
	done
	return 1
}

command -v apptainer >/dev/null 2>&1 || die "Apptainer is not installed." \
	"The Rust toolchain for nextPYP lives in the rustc.sif image." \
	"Run this on a machine with Apptainer, for example research-bartesaghilab-02."
sif=$(find_sif) || die "The Rust build image rustc.sif was not found." \
	"Looked at NP_RUSTC_SIF, $root/run/rustc.sif and the release checkout." \
	"Build it with the Gradle task vmBuildRustc, or set NP_RUSTC_SIF to its path."

mkdir -p "$registry" "$out"

# The pyp repository: PYP_DIR, else pypDir in local.properties, else ../pyp. Prints nothing
# when none of them is there.
pyp_repo() {
	pyp=$(sed -n 's/^pypDir[ 	]*=[ 	]*//p' "$root/local.properties" 2>/dev/null | head -n 1)
	case $pyp in
		'') ;;
		/*) ;;
		*) pyp=$root/$pyp ;;
	esac
	for dir in ${PYP_DIR:+"$PYP_DIR"} ${pyp:+"$pyp"} "$root/../pyp"; do
		if [ -f "$dir/nextpyp.toml" ]; then
			printf '%s\n' "$dir"
			return 0
		fi
	done
}

# The version in the first nextpyp.toml found. Prints nothing when there is none.
nextpyp_version() {
	pyp=$(sed -n 's/^pypDir[ 	]*=[ 	]*//p' "$root/local.properties" 2>/dev/null | head -n 1)
	case $pyp in
		'') ;;
		/*) ;;
		*) pyp=$root/$pyp ;;
	esac
	for toml in ${PYP_DIR:+"$PYP_DIR/nextpyp.toml"} ${pyp:+"$pyp/nextpyp.toml"} "$root/../pyp/nextpyp.toml"; do
		if [ -f "$toml" ]; then
			sed -n 's/^version[ 	]*=[ 	]*"\([^"]*\)".*/\1/p' "$toml" | head -n 1
			return 0
		fi
	done
}

# Apptainer hands the environment on to cargo, where the program reads it as it is compiled.
NEXTPYP_VERSION=${NEXTPYP_VERSION:-$(nextpyp_version)}
case $NEXTPYP_VERSION in
	'')
		echo "WARN: no nextpyp.toml was found, so the program will report its own version, not nextPYP's." >&2
		echo "      Set PYP_DIR, pypDir in local.properties, or NEXTPYP_VERSION." >&2
		unset NEXTPYP_VERSION
		;;
	*[!A-Za-z0-9._+-]*)
		die "The nextPYP version is not a version: $NEXTPYP_VERSION" \
			"It comes from NEXTPYP_VERSION or from nextpyp.toml in the pyp repository." \
			"Use letters, digits and . _ + - only."
		;;
	*) export NEXTPYP_VERSION ;;
esac

# Cargo keeps its download cache in the registry. The image is read-only, so
# a folder from the build tree is mounted over it, as the Gradle build does.
in_image() {
	# cd /: Apptainer binds the working directory by itself, and a bind of the
	# current folder can hide the explicit ones below.
	(
		cd /
		apptainer exec --no-home \
			--bind "$registry:/usr/local/cargo/registry" \
			--bind "$crate:$crate" \
			--pwd "$crate" \
			"$sif" "$@"
	)
}

action=${1:-build}
[ $# -gt 0 ] && shift
case "$action" in
	launcher)
		# From the pyp checkout the release is made from, so the launcher always matches the
		# code it binds. Built here, not taken from the binary committed in pyp, which only
		# changes when someone remembers to rebuild it.
		pyp=$(pyp_repo)
		if [ -z "$pyp" ] || [ ! -f "$pyp/src/launcher/Cargo.toml" ]; then
			die "No pyp launcher source found." "Looked for src/launcher in PYP_DIR, pypDir in local.properties and ../pyp."
		fi
		crate=$pyp/src/launcher
		target=$root/build/pypLauncher
		mkdir -p "$target"
		(
			cd /
			apptainer exec --no-home \
				--bind "$registry:/usr/local/cargo/registry" \
				--bind "$crate:$crate" \
				--bind "$target:$target" \
				--env "CARGO_TARGET_DIR=$target" \
				--pwd "$crate" \
				"$sif" cargo build --release --locked
		)
		echo "Built $target/release/launcher from $crate"
		;;
	build)
		# --locked once a lock file exists, so a release never picks up a
		# dependency version nobody tested.
		if [ -f "$crate/Cargo.lock" ]; then
			in_image cargo build --release --locked
		else
			in_image cargo build --release
		fi
		# Copy, then rename: a test that is running the old binary keeps it.
		cp -f "$crate/target/release/nextpyp" "$out/nextpyp.new"
		mv -f "$out/nextpyp.new" "$out/nextpyp"
		# run/nextpyp runs lib/nextpyp-core beside it, so a developer run from run/
		# (./gradlew containerRun) needs the program there too. Git ignores it.
		cp -f "$out/nextpyp" "$root/run/lib/nextpyp-core.new"
		mv -f "$root/run/lib/nextpyp-core.new" "$root/run/lib/nextpyp-core"
		echo "Built $out/nextpyp (and run/lib/nextpyp-core)"
		;;
	test)
		in_image cargo test "$@"
		;;
	clippy)
		in_image cargo clippy --all-targets "$@" -- -D warnings
		;;
	fmt)
		in_image cargo fmt
		;;
	fmt-check)
		in_image cargo fmt --check
		;;
	cargo)
		in_image cargo "$@"
		;;
	*)
		echo "Usage: scripts/build-cli.sh [build | launcher | test | clippy | fmt | fmt-check | cargo <args...>]" >&2
		exit 2
		;;
esac
