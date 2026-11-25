# shellcheck shell=bash
# Helpers for tests of release downloads. Sourced after npt.sh.
#
# npt_dist_world makes a signed release directory a test can serve or point PYP_DIST at:
#
#   $DIST            the release directory: pyp.sif, a few files, SHA256SUMS, SHA256SUMS.asc
#   $DIST_KEY        the armored public key of the throwaway signing key (for NP_RELEASE_KEY)
#   $DIST_GPG        the gpg home with the secret key, for signing again after a change
#
# The nextpyp binary trusts only the real release key. NP_RELEASE_KEY (a file this user owns
# and nobody else can write) replaces it for a test.

npt_dist_world() { # [size of pyp.sif in bytes, default 300000]
	local size=${1:-300000}
	DIST=$NPT_W/dist
	DIST_GPG=$NPT_W/dist-gnupg
	DIST_KEY=$NPT_W/release-key.asc
	mkdir -p "$DIST" "$DIST_GPG"
	chmod 700 "$DIST_GPG"
	head -c "$size" /dev/urandom > "$DIST/pyp.sif"
	printf 'NPT-IMAGE website\n' > "$DIST/nextPYP.sif"
	printf '#!/bin/bash\n# the installer\n' > "$DIST/install"
	gpg --homedir "$DIST_GPG" --batch --quiet --passphrase '' \
		--quick-generate-key "nextPYP release test" ed25519 sign never > "$NPT_W/dist-gpg.log" 2>&1 \
		|| npt_fail "could not make a signing key: $(tail -n 3 "$NPT_W/dist-gpg.log" | tr '\n' ' ')"
	gpg --homedir "$DIST_GPG" --batch --export --armor > "$DIST_KEY"
	chmod 600 "$DIST_KEY"
	npt_dist_sign
	export NP_RELEASE_KEY=$DIST_KEY
}

# Write SHA256SUMS for what is in $DIST now, and sign it.
npt_dist_sign() {
	(cd "$DIST" && find . -maxdepth 1 -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$DIST/SHA256SUMS"
	gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback \
		--detach-sign --armor -o "$DIST/SHA256SUMS.asc" "$DIST/SHA256SUMS" \
		|| npt_fail "could not sign the manifest"
}

# Run the nextpyp binary's fetch-containers for $DIST served over HTTP.
npt_fetch() { # containers dir, version, [more nextpyp arguments]
	local dir=$1 ver=$2
	shift 2
	PYP_MIRROR=$NPT_HTTPD_URL npt_run --timeout 120 -- "$NPT_CLI" --color=never fetch-containers --containers "$dir" --version "$ver" "$@"
}

npt_status_state() { # containers dir
	sed -n 's/.*"state": *"\([a-z]*\)".*/\1/p' "$1/fetch-status.json" 2> /dev/null
}
