#!/usr/bin/env bash
# After a release, points the Homebrew formula at it:
#   scripts/release-formula.sh vX.Y.Z
# then commit Formula/vcrx.rb in a pull request. The checksum comes from the
# release's own SHA256SUMS.txt (a second argument names a local copy).
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
die() { echo "release-formula: $*" >&2; exit 1; }
[ "$#" = 1 ] || [ "$#" = 2 ] || die "usage: release-formula.sh vX.Y.Z [SHA256SUMS.txt]"
version="$1"
[[ "$version" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || die "$version is not vX.Y.Z"
if [ "$#" = 2 ]; then
  sums=$(cat "$2")
else
  sums=$(curl -fsSL "https://github.com/vcrx-media/vcrx-media-server/releases/download/$version/SHA256SUMS.txt") ||
    die "cannot read the checksums of $version; is it released?"
fi
file="vcrx-server-$version-darwin-arm64.tar.gz"
sha=$(awk -v f="$file" '$2 == f { print $1 }' <<< "$sums")
[[ "$sha" =~ ^[0-9a-f]{64}$ ]] || die "SHA256SUMS.txt has no single checksum for $file"
mkdir -p "$repo/Formula"
sed -e "s/@VERSION@/${version#v}/g" -e "s/@SHA256@/$sha/" "$repo/packaging/macos/vcrx.rb.in" > "$repo/Formula/vcrx.rb"
echo "release-formula: wrote Formula/vcrx.rb for $version"
