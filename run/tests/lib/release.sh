# shellcheck shell=bash
# Helpers for tests of the release scripts. Sourced after npt.sh, by tests under scenarios/release.
#
# npt_release_world builds everything scripts/release-version.sh needs to run its publish, sign,
# check and expose stages for real, with nothing of the real file server involved:
#
#   $REL_ROOT            the directory that holds the channels (the "file server")
#   $REL_NEXT, $REL_PYP  two small git checkouts with every file a release stages
#   $REL_GPG             a gpg home with a throwaway signing key; its public keyring is in $REL_ROOT
#
# The signing host and the build host are both this machine, so no ssh is used. apptainer is
# the fake (the release only inspects the images). gpg, git and the rest are the real programs.

REL_SCRIPTS=$NPT_REPO/scripts

npt_release_world() {
	local name
	npt_machine
	REL_ROOT=$NPT_W/www
	REL_NEXT=$NPT_W/next
	REL_PYP=$NPT_W/pyp
	REL_GPG=$NPT_W/gnupg
	mkdir -p "$REL_ROOT" "$REL_NEXT/run/lib" "$REL_NEXT/run/workflows" "$REL_NEXT/run/cluster-templates" \
		"$REL_NEXT/build/pypLauncher/release" "$REL_NEXT/build/cli" "$REL_PYP/src" "$REL_GPG"
	chmod 700 "$REL_GPG"

	# The stamped scripts: the version, and for the two installers the hash of the program.
	printf '#!/bin/sh\nversion="__TARGET_VERSION__"\ncore_sha256="__CORE_SHA256__"\necho "install $version"\n' > "$REL_NEXT/run/install"
	cp "$REL_NEXT/run/install" "$REL_NEXT/run/install-cli"
	printf '#!/bin/sh\nversion="__TARGET_VERSION__"\n' > "$REL_NEXT/run/install-rprox"
	# The release runs the checkout's own installer check before it publishes.
	mkdir -p "$REL_NEXT/scripts"
	printf '#!/bin/bash\n# stand-in for scripts/check-installer.sh\nexit 0\n' > "$REL_NEXT/scripts/check-installer.sh"
	chmod +x "$REL_NEXT/scripts/check-installer.sh"
	for name in nextpyp uninstall startrprox stoprprox uninstall-rprox lib/nextpyp-ops.sh \
		lib/nextpyp-phase2.sh nextpyp-config; do
		printf '#!/bin/bash\n# %s\nexit 0\n' "$name" > "$REL_NEXT/run/$name"
	done
	for name in host-processor user-processor workflows/spr_tutorial.toml workflows/tomo_tutorial.toml \
		workflows/class_tutorial.toml cluster-templates/default.peb; do
		printf 'content of %s\n' "$name" > "$REL_NEXT/run/$name"
	done
	npt_image "$REL_NEXT/run/nextPYP.sif" website
	npt_image "$REL_NEXT/run/reverse-proxy.sif" proxy
	npt_image "$NPT_W/scratch-pyp.sif" compute
	printf 'launcher binary\n' > "$REL_NEXT/build/pypLauncher/release/launcher"
	# The program: it only has to say which nextPYP version it was built for.
	printf '#!/bin/sh\necho "nextpyp %s"\n' "${REL_PROGRAM_VERSION:-1.2.3}" > "$REL_NEXT/build/cli/nextpyp"
	chmod +x "$REL_NEXT/build/cli/nextpyp"
	for name in pyp_clean.sh pyp_csp.sh pyp_export.sh pyp_gain.sh pyp_mask.sh pyp_prl.sh pyp_rlp.sh; do
		printf '#!/bin/bash\n# %s\n' "$name" > "$REL_PYP/src/$name"
	done
	# pyp's build scripts live in another checkout, as in the real layout. The stand-in for
	# bundle.sh writes the commit and the image the release asked for, so a test can read
	# which code a build carries.
	REL_PYP_BUILD=$NPT_W/pypdev/apptainer
	mkdir -p "$REL_PYP_BUILD"
	printf '#!/bin/bash\necho "stand-in for build.sh: not expected here" >&2\nexit 1\n' > "$REL_PYP_BUILD/build.sh"
	cat > "$REL_PYP_BUILD/bundle.sh" <<'BUNDLE'
#!/bin/bash
# stand-in for apptainer/bundle.sh
while [ $# -gt 0 ]; do
	case "$1" in
		--repo) repo=$2; shift 2 ;;
		--commit) commit=$2; shift 2 ;;
		--image-sha256) image=$2; shift 2 ;;
		--out) out=$2; shift 2 ;;
		*) echo "unexpected argument: $1" >&2; exit 2 ;;
	esac
done
[[ "$image" =~ ^[0-9a-f]{64}$ ]] || { echo "not a sha256: $image" >&2; exit 2; }
printf 'NPT-BUNDLE commit=%s image=%s\n' "$(git -C "$repo" rev-parse "$commit")" "$image" > "$out"
BUNDLE
	chmod +x "$REL_PYP_BUILD/build.sh" "$REL_PYP_BUILD/bundle.sh"
	for name in "$REL_NEXT" "$REL_PYP"; do
		git -C "$name" init --quiet
		git -C "$name" add -A
		git -C "$name" -c user.name=npt -c user.email=npt@example.invalid commit --quiet -m fixture
	done

	gpg --homedir "$REL_GPG" --batch --quiet --passphrase '' \
		--quick-generate-key "nextPYP release test" ed25519 sign never > "$NPT_W/gpg.log" 2>&1 \
		|| npt_fail "could not make a signing key: $(tail -n 3 "$NPT_W/gpg.log" | tr '\n' ' ')"
	REL_KEY=$(gpg --homedir "$REL_GPG" --batch --list-keys --with-colons | awk -F: '$1 == "fpr" { print $10; exit }')
	gpg --homedir "$REL_GPG" --batch --export > "$REL_ROOT/nextpyp-archive-keyring.gpg"

	local host
	host=$(hostname -s)
	export BUILD_HOST=$host SIGN_HOST=$host
	export NEXT_DIR=$REL_NEXT PYP_DIR=$REL_PYP SCRATCH_SIF=$NPT_W/scratch-pyp.sif
	export PYP_BUILD=$REL_PYP_BUILD/build.sh
	export RELEASE_ROOT=$REL_ROOT CHANNEL=test
	export NEXTPYP_GPG_HOME=$REL_GPG NEXTPYP_GPG_KEY=$REL_KEY
	export RELEASE_LOG=$NPT_W/release.log
	# Nothing of a real release that is running these tests may reach them: not its channel,
	# and never its permission to upload to PyPI.
	unset NIGHTLY RELEASE_VERSION RELEASE_KEEP RELEASE_STOP_AT LAUNCHER PYPI_UPLOAD NEXTPYP_VERSION
}

# Run the release script. With no stage named, from publish to the end.
npt_release() { # [release-version.sh arguments]
	if [ $# -eq 0 ]; then
		set -- --from publish
	fi
	npt_run --timeout 120 -- bash "$REL_SCRIPTS/release-version.sh" "$@"
}

# The build the channel points at, or nothing.
npt_channel_build() { # [channel]
	local target
	target=$(readlink "$REL_ROOT/${1:-test}" 2> /dev/null) || return 0
	printf '%s\n' "${target#.builds/}"
}

# The channel serves one complete, signed build: every file matches the manifest, the manifest
# names every file, and the signature verifies with the published keyring.
npt_channel_is_whole() { # [channel]
	local dir=$REL_ROOT/${1:-test} home rc=0
	[ -L "$dir" ] || npt_fail "$dir is not a link to a build"
	[ -f "$dir/SHA256SUMS" ] || npt_fail "$dir has no SHA256SUMS"
	(cd "$dir" && sha256sum --check --quiet --strict SHA256SUMS) > "$NPT_W/whole.out" 2>&1 \
		|| npt_fail "the channel does not match its manifest: $(tr '\n' ';' < "$NPT_W/whole.out")"
	(cd "$dir" && find -L . -name docs -prune -o -type f ! -name 'SHA256SUMS*' -print | sed 's|^\./||' | LC_ALL=C sort) > "$NPT_W/whole.have"
	sed 's/^[^ ]*  *//' "$dir/SHA256SUMS" | LC_ALL=C sort > "$NPT_W/whole.want"
	cmp -s "$NPT_W/whole.have" "$NPT_W/whole.want" \
		|| npt_fail "the files of the channel and its manifest differ: $(diff "$NPT_W/whole.want" "$NPT_W/whole.have" | tr '\n' ';')"
	home=$(mktemp -d "$NPT_W/verify.XXXXXX")
	chmod 700 "$home"
	gpg --homedir "$home" --batch --no-default-keyring --keyring "$REL_ROOT/nextpyp-archive-keyring.gpg" \
		--verify "$dir/SHA256SUMS.asc" "$dir/SHA256SUMS" > "$NPT_W/whole.out" 2>&1 || rc=$?
	[ "$rc" = 0 ] || npt_fail "the signature of the channel does not verify: $(tr '\n' ';' < "$NPT_W/whole.out")"
}
