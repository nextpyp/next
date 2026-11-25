#!/bin/sh
# Write SHA256SUMS for a release directory and sign it with the release subkey.
# Usage: release-sign.sh <release-directory> [--expect <list>] [--keyring <file>]
#
#   --expect <list>   the files of the release, one per line (see release-checksums.sh).
#                     release-version.sh always passes it.
#   --keyring <file>  the published keyring the new signature must verify against.
#                     Default: nextpyp-archive-keyring.gpg in the directory above the
#                     release directory, or one above that. No keyring is an error: a
#                     signature nobody could check is not published.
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
	echo "Usage: release-sign.sh <release-directory> [--expect <list>] [--keyring <file>]" >&2
	exit 2
fi
shift
expect=""
keyring=""
while [ $# -gt 0 ]; do
	case $1 in
		--expect)
			[ $# -ge 2 ] || { echo "release-sign.sh: --expect needs a file" >&2; exit 2; }
			expect=$2
			shift
			;;
		--keyring)
			[ $# -ge 2 ] || { echo "release-sign.sh: --keyring needs a file" >&2; exit 2; }
			keyring=$2
			shift
			;;
		*)
			echo "release-sign.sh: unknown argument: $1" >&2
			exit 2
			;;
	esac
	shift
done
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

# Find the keyring before any work: by name, not through "..", which the kernel resolves
# from where a channel link points, not from where the link is.
if [ -z "$keyring" ]; then
	for candidate in "$(dirname "$dir")/nextpyp-archive-keyring.gpg" \
		"$(dirname "$(dirname "$dir")")/nextpyp-archive-keyring.gpg"
	do
		if [ -f "$candidate" ]; then
			keyring=$candidate
			break
		fi
	done
fi
if [ -z "$keyring" ] || [ ! -f "$keyring" ]; then
	echo "release-sign.sh: no published keyring to check the signature against (${keyring:-nextpyp-archive-keyring.gpg above $dir})." >&2
	echo "release-sign.sh: export the public key there, or name it with --keyring." >&2
	exit 5
fi
keyring=$(cd "$(dirname "$keyring")" && pwd)/$(basename "$keyring")

echo "Hashing files in $dir"
if [ -n "$expect" ]; then
	sh "$here/release-checksums.sh" --expect "$expect" "$dir"
else
	sh "$here/release-checksums.sh" "$dir"
fi
echo "Signing $dir/SHA256SUMS"

set -- --homedir "$home" --batch --yes --pinentry-mode loopback
if [ -f "$pass" ]; then
	set -- "$@" --passphrase-file "$pass"
else
	set -- "$@" --passphrase ''
fi
gpg "$@" --detach-sign --armor --local-user "$key" -o "$dir/SHA256SUMS.asc.new" "$dir/SHA256SUMS"

# Prove it with the published keyring only, the way a user would, before the signature gets
# its final name.
tmp=$(mktemp -d)
chmod 700 "$tmp"
if ! gpg --homedir "$tmp" --batch --no-default-keyring --keyring "$keyring" \
	--verify "$dir/SHA256SUMS.asc.new" "$dir/SHA256SUMS" >/dev/null 2>&1; then
	rm -rf "$tmp"
	rm -f "$dir/SHA256SUMS.asc.new"
	echo "release-sign.sh: the signature does not verify with $keyring; re-export the public key after adding the subkey" >&2
	exit 5
fi
rm -rf "$tmp"
mv -f "$dir/SHA256SUMS.asc.new" "$dir/SHA256SUMS.asc"
chmod 644 "$dir/SHA256SUMS" "$dir/SHA256SUMS.asc"
echo "Signed $dir/SHA256SUMS"
