#!/usr/bin/env bash
# npt: tier=2 tags=install,verify needs=cli timeout=300
# The chain of trust of a first install: ./install carries the hash of its program; the
# program checks itself and every file against the signed manifest. A wrong program, a file
# changed after signing, a missing signature and a half-downloaded ./install each stop the
# install before it changes anything it cannot take back. (D1, D2, D3, D5)
. "$(dirname "${BASH_SOURCE[0]}")/../../lib/npt.sh"
. "$NPT_ROOT/lib/dist.sh"
. "$NPT_ROOT/lib/install.sh"
. "$NPT_ROOT/lib/installer.sh"
npt_test
npt_installer_world

empty() { # what
	[ -z "$(ls -A "$INSTALL")" ] || npt_fail "$1 wrote into the install directory: $(ls -A "$INSTALL")"
}
sign() {
	(cd "$DIST" && find . -type f ! -name 'SHA256SUMS*' -printf '%P\n' | LC_ALL=C sort | xargs sha256sum) > "$DIST/SHA256SUMS"
	gpg --homedir "$DIST_GPG" --batch --yes --quiet --passphrase '' --pinentry-mode loopback \
		--detach-sign --armor -o "$DIST/SHA256SUMS.asc" "$DIST/SHA256SUMS" \
		|| npt_fail "could not sign the manifest"
}

# ---- half of ./install runs nothing -----------------------------------------------------------
size=$(wc -c < "$DOWNLOAD/install")
head -c $((size / 2)) "$DOWNLOAD/install" > "$DOWNLOAD/install.half"
chmod +x "$DOWNLOAD/install.half"
npt_run -- sh "$DOWNLOAD/install.half" --non-interactive
[ "$NPT_RC" != 0 ] || npt_fail "half an installer exited 0"
npt_out_lacks "Installing nextPYP"
empty "half an installer"

# ---- a program that is not the one this ./install was stamped for ------------------------------
cp "$DOWNLOAD/install" "$DOWNLOAD/install.good"
sed -i 's/^\tcore_sha256="[0-9a-f]*"$/\tcore_sha256="0000000000000000000000000000000000000000000000000000000000000000"/' "$DOWNLOAD/install"
npt_installer --non-interactive
npt_rc 5 "an installer whose program has another hash"
npt_out_has "The installer program does not match this installer."
empty "an installer with the wrong program"
cp "$DOWNLOAD/install.good" "$DOWNLOAD/install"

# ---- the program of another release beside ./install is passed over -----------------------------
# What a newer ./install finds when it is run in an install directory, where lib/ is the
# library of the release that is installed, or beside a program an earlier download left.
# That is not a mix of two releases: the program this ./install was stamped for is taken from
# the local copy of the release, or from the release server.
mkdir -p "$DOWNLOAD/lib"
cp "$DIST/lib/nextpyp-core" "$DOWNLOAD/lib/nextpyp-core"
printf 'x' >> "$DOWNLOAD/lib/nextpyp-core"
npt_installer --check
npt_rc 0 "./install --check beside the program of another release, with a local copy of this one"
npt_out_lacks "The installer program does not match this installer."
npt_httpd "$DIST"
PYP_DIST='' PYP_MIRROR=$NPT_HTTPD_URL npt_installer --check
npt_rc 0 "./install --check beside the program of another release, from the release server"
npt_out_has "Downloading the nextPYP installer program (2.0.0)"
npt_out_lacks "The installer program does not match this installer."
empty "--check beside the program of another release"
rm -f "${DOWNLOAD:?}/lib/nextpyp-core"
rmdir "${DOWNLOAD:?}/lib"

# ---- a release whose manifest lists another program than the one running -----------------------
cp "$DIST/lib/nextpyp-core" "$NPT_W/core.good"
printf 'x' >> "$DIST/lib/nextpyp-core"
sign
mkdir -p "$DOWNLOAD/lib"
cp "$NPT_W/core.good" "$DOWNLOAD/lib/nextpyp-core"
npt_installer --non-interactive
npt_rc 5 "a release that lists another program"
npt_out_has "This installer program is not the one of release 2.0.0."
empty "a release that lists another program"
rm -f "${DOWNLOAD:?}/lib/nextpyp-core"
rmdir "${DOWNLOAD:?}/lib"
cp "$NPT_W/core.good" "$DIST/lib/nextpyp-core"
cp "$DIST/SHA256SUMS.asc" "$NPT_W/stale.asc"
sign

# ---- a manifest with no signature, and one with a signature of something else -------------------
cp "$DIST/SHA256SUMS.asc" "$NPT_W/good.asc"
rm -f "${DIST:?}/SHA256SUMS.asc"
npt_installer --non-interactive
npt_rc 5 "a release with no signature"
npt_out_has "signature"
empty "an unsigned release"
cp "$NPT_W/stale.asc" "$DIST/SHA256SUMS.asc"
PYP_ALLOW_UNSIGNED=true npt_installer --non-interactive
npt_rc 5 "a release whose signature does not match, with the unsigned opt-out"
empty "a release with a wrong signature"
cp "$NPT_W/good.asc" "$DIST/SHA256SUMS.asc"

# ---- a file changed after the release was signed --------------------------------------------------
cp "$DIST/nextPYP.sif" "$NPT_W/site.good"
printf 'NPT-IMAGE web-evil\n' > "$DIST/nextPYP.sif"
npt_installer --non-interactive
npt_rc 5 "a release with a file changed after signing"
npt_out_has "nextPYP.sif"
npt_absent "$INSTALL/current"
npt_absent "$INSTALL/installed.toml"
npt_absent "$INSTALL/nextPYP.sif"
if ls -d "$INSTALL"/releases/2.0.0-* > /dev/null 2>&1; then
	npt_fail "a release that failed verification was given its name"
fi
npt_not_called systemctl
# The file is put right: the same command finishes the install.
cp "$NPT_W/site.good" "$DIST/nextPYP.sif"
npt_installer --non-interactive
npt_rc 0 "the same install once the release is whole"
npt_out_has "An earlier ./install in this directory did not finish. Continuing it."
npt_out_has "Finished installing nextPYP 2.0.0."
npt_exists "$INSTALL/current/.sealed"

npt_kill_world
npt_done
