#!/bin/bash
# Sign the built RPM, make the dnf and apt repositories, and copy them to the
# file server. Run this on the login node: that is where the signing key is.
#
#   bash run/packaging/publish-distro.sh
#
# Requires build/dist/nextpyp-*.rpm, build/dist/nextpyp_*.deb, rpmsign, gpg,
# and apptainer. The repository-tools image is built on the first run.
set -euo pipefail

root=$(CDPATH= cd -- "$(dirname "$0")/../.." && pwd)
dist=$root/build/dist
pack=$root/run/packaging
sif=$pack/repotools.sif
www=${NEXTPYP_WWW:-/nfs/bartesaghilab/www/files/pyp}
keyid=${NEXTPYP_SIGN_KEY:-F39EA5EF74CC6CF7}
gnupg=${NEXTPYP_GNUPGHOME:-}
if [ -z "$gnupg" ]; then
	if [ -d "$HOME/.gnupg-nextpyp-release" ]; then
		gnupg=$HOME/.gnupg-nextpyp-release
	elif [ -d "/hpc/home/${USER:-}/.gnupg-nextpyp-release" ]; then
		gnupg=/hpc/home/${USER}/.gnupg-nextpyp-release
	fi
fi

die() {
	echo "ERROR: $*" >&2
	exit 1
}

[ -n "$gnupg" ] && [ -d "$gnupg" ] || die "Signing key not found. Run this on the login node, where ~/.gnupg-nextpyp-release exists."
[ -f "$gnupg/passphrase" ] || die "No passphrase file at $gnupg/passphrase"
command -v rpmsign >/dev/null 2>&1 || die "rpmsign is not installed."
command -v gpg >/dev/null 2>&1 || die "gpg is not installed."
command -v apptainer >/dev/null 2>&1 || die "apptainer is not installed."
if [ ! -f "$sif" ]; then
	echo "Building $sif"
	apptainer build "$sif" "$pack/repotools.def"
fi

# Two packages: nextpyp for the web host and nextpyp-login for a SLURM login node.
shopt -s nullglob
rpms=("$dist"/nextpyp-[0-9]*.rpm "$dist"/nextpyp-login-[0-9]*.rpm)
debs=("$dist"/nextpyp_*.deb "$dist"/nextpyp-login_*.deb)
shopt -u nullglob
[ "${#rpms[@]}" -eq 2 ] || die "Expected the nextpyp and nextpyp-login RPMs in $dist, found ${#rpms[@]}."
[ "${#debs[@]}" -eq 2 ] || die "Expected the nextpyp and nextpyp-login DEBs in $dist, found ${#debs[@]}."

sign_rpm() { # rpm file
	local rpmfile=$1 sig
	sig=$(rpm -qpi "$rpmfile" 2>/dev/null | sed -n 's/^Signature[[:space:]]*: //p' | head -n 1)
	case "$sig" in
		*"Key ID"*)
			echo "RPM already signed: $sig"
			return 0
			;;
	esac
	echo "Signing $rpmfile"
	rpmsign \
		--define "_gpg_name $keyid" \
		--define "__gpg_sign_cmd /usr/bin/gpg2 gpg --homedir $gnupg --batch --pinentry-mode loopback --passphrase-file $gnupg/passphrase --no-verbose --no-armor --no-secmem-warning -u %{_gpg_name} -sbo %{__signature_filename} %{__plaintext_filename}" \
		--addsign "$rpmfile"
}

sign_repomd() {
	echo "Signing repodata/repomd.xml"
	gpg --homedir "$gnupg" --batch --pinentry-mode loopback \
		--passphrase-file "$gnupg/passphrase" \
		--detach-sign --armor --yes \
		"$dist/rpm/repodata/repomd.xml"
}

# reprepro's own signer uses gpgme and has no pinentry. A SignWith hook
# receives the Release file and writes InRelease and Release.gpg itself.
apt_repo() {
	local debdir=$dist/deb hook
	mkdir -p "$debdir/conf"
	hook=$debdir/conf/sign-release
	cat > "$hook" << EOF
#!/bin/sh
set -e
release=\$1
inrelease=\$2
releasegpg=\$3
gpg --homedir "$gnupg" --batch --no-tty --pinentry-mode loopback \\
	--passphrase-file "$gnupg/passphrase" \\
	--local-user "$keyid" --yes \\
	--clearsign --output "\$inrelease" "\$release"
gpg --homedir "$gnupg" --batch --no-tty --pinentry-mode loopback \\
	--passphrase-file "$gnupg/passphrase" \\
	--local-user "$keyid" --yes \\
	--detach-sign --armor --output "\$releasegpg" "\$release"
EOF
	chmod 755 "$hook"
	cat > "$debdir/conf/distributions" << EOF
Origin: nextPYP
Label: nextPYP
Codename: stable
Architectures: amd64
Components: main
SignWith: ! $hook
EOF
	# The image's gpg can use --passphrase-file only when the agent allows loopback.
	printf 'allow-loopback-pinentry\n' > "$gnupg/gpg-agent.conf"
	chmod 600 "$gnupg/gpg-agent.conf"
	rm -f "$pack/pinentry-passphrase"
	gpgconf --homedir "$gnupg" --kill gpg-agent >/dev/null 2>&1 || true
	echo "Building the apt repository"
	local debfile
	apptainer exec --bind "$root:$root" --bind "$gnupg:$gnupg" "$sif" \
		reprepro -b "$debdir" remove stable nextpyp nextpyp-login || true
	for debfile in "${debs[@]}"; do
		apptainer exec --bind "$root:$root" --bind "$gnupg:$gnupg" "$sif" \
			reprepro -b "$debdir" includedeb stable "$debfile"
	done
	[ -s "$debdir/dists/stable/InRelease" ] || die "The apt Release file was not signed."
}

publish() {
	local rpmwww=$www/rpm/el9/x86_64 debwww=$www/deb
	mkdir -p "$rpmwww" "$debwww"
	echo "Copying the RPM repository to $rpmwww"
	cp -a "$dist/rpm/." "$rpmwww/"
	cp -f "$pack/nextpyp.repo" "$www/rpm/nextpyp.repo"
	echo "Copying the apt repository to $debwww"
	rm -rf "$debwww/dists" "$debwww/pool"
	cp -a "$dist/deb/dists" "$dist/deb/pool" "$debwww/"
	cp -f "$pack/nextpyp.sources" "$debwww/nextpyp.sources"
}

mkdir -p "$dist/rpm"
for rpmfile in "${rpms[@]}"; do
	sign_rpm "$rpmfile"
	cp -f "$rpmfile" "$dist/rpm/"
done
echo "Building the RPM repository"
rpmcfg=$(mktemp -d)
touch "$rpmcfg/rpmrc"
apptainer exec --bind "$root:$root" --bind "$rpmcfg:/usr/lib/rpm" "$sif" \
	createrepo_c --update "$dist/rpm"
rm -rf "$rpmcfg"
sign_repomd
apt_repo
publish
echo "Published nextPYP packages to $www"
echo "Rocky: dnf config-manager --add-repo https://nextpyp.app/files/pyp/rpm/nextpyp.repo"
echo "Debian: apt install nextpyp, using $www/deb/nextpyp.sources"
