#!/bin/sh
# Write SHA256SUMS for every file in a release directory.
# Usage: release-checksums.sh <release-directory>
set -e
dir=${1:-}
if [ -z "$dir" ] || [ ! -d "$dir" ]; then
	echo "Usage: release-checksums.sh <release-directory>" >&2
	exit 2
fi
dir=$(cd "$dir" && pwd)
tmp=$dir/SHA256SUMS.new
(
	cd "$dir"
	# The sums file doubles as the installer's download list, so the published
	# docs tree and any partial downloads must not appear in it.
	find . \( -name docs -o -name '.staging' \) -prune -o -type f \
		! -name SHA256SUMS ! -name SHA256SUMS.asc ! -name SHA256SUMS.new ! -name '*.partial' -print \
		| sed 's|^\./||' \
		| LC_ALL=C sort \
		| while IFS= read -r file; do
			sha256sum "$file"
		done
) > "$tmp"
mv -f "$tmp" "$dir/SHA256SUMS"
echo "Wrote $dir/SHA256SUMS"
