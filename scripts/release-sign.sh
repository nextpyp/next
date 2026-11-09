#!/bin/sh
# Write SHA256SUMS for a release directory and sign it with the release subkey.
# Usage: release-sign.sh <release-directory>
#
# The key lives in a dedicated gpg home, not ~/.gnupg, so the step can run
# unattended from the nightly build:
#   NEXTPYP_GPG_HOME       default $HOME/.gnupg-nextpyp-release (mode 700)
#   NEXTPYP_GPG_PASSPHRASE default $NEXTPYP_GPG_HOME/passphrase (mode 600);
#                          absent means the subkey has no passphrase
#   NEXTPYP_GPG_KEY        default the embedded release key; the subkey is chosen by gpg
set -e
dir=${1:-}
if [ -z "$dir" ] || [ ! -d "$dir" ]; then
	echo "Usage: release-sign.sh <release-directory>" >&2
	exit 2
fi
dir=$(cd "$dir" && pwd)
here=$(cd "$(dirname "$0")" && pwd)
home=${NEXTPYP_GPG_HOME:-$HOME/.gnupg-nextpyp-release}
key=${NEXTPYP_GPG_KEY:-B718ABAD58A8687BF070E4EF6E7FB3FB9344BA32}
pass=${NEXTPYP_GPG_PASSPHRASE:-$home/passphrase}

if [ ! -d "$home" ]; then
	echo "release-sign.sh: no gpg home at $home; import the signing subkey first (see docs/dump/releases.rst)" >&2
	exit 3
fi
if ! gpg --homedir "$home" --batch --list-secret-keys "$key" >/dev/null 2>&1; then
	echo "release-sign.sh: $home holds no secret key for $key" >&2
	exit 3
fi

echo "Hashing files in $dir"
sh "$here/release-checksums.sh" "$dir"
echo "Signing $dir/SHA256SUMS"

set -- --homedir "$home" --batch --yes --pinentry-mode loopback
if [ -f "$pass" ]; then
	set -- "$@" --passphrase-file "$pass"
else
	set -- "$@" --passphrase ''
fi
gpg "$@" --detach-sign --armor --local-user "$key" -o "$dir/SHA256SUMS.asc.new" "$dir/SHA256SUMS"
mv -f "$dir/SHA256SUMS.asc.new" "$dir/SHA256SUMS.asc"
chmod 644 "$dir/SHA256SUMS" "$dir/SHA256SUMS.asc"

# Prove it with the published keyring only, the way the installer does.
keyring=$dir/../nextpyp-archive-keyring.gpg
if [ -f "$keyring" ]; then
	tmp=$(mktemp -d)
	chmod 700 "$tmp"
	if ! gpg --homedir "$tmp" --batch --no-default-keyring --keyring "$(cd "$(dirname "$keyring")" && pwd)/nextpyp-archive-keyring.gpg" \
		--verify "$dir/SHA256SUMS.asc" "$dir/SHA256SUMS" >/dev/null 2>&1; then
		rm -rf "$tmp"
		echo "release-sign.sh: the signature does not verify with $keyring; re-export the public key after adding the subkey" >&2
		exit 5
	fi
	rm -rf "$tmp"
fi
echo "Signed $dir/SHA256SUMS"
