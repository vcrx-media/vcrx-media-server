#!/usr/bin/env bash
# Builds the downloads a release attaches, and their SHA256SUMS.txt:
#   scripts/release-archives.sh vX.Y.Z OUTDIR
# Each archive holds one folder with the server binary for that system and,
# for Linux, the installer. The macOS one is what the Homebrew formula installs. No cgo, so any host builds them all.
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
[ "$#" = 2 ] || { echo "usage: release-archives.sh vX.Y.Z OUTDIR" >&2; exit 2; }
version="$1"
[[ "$version" =~ ^v[0-9]+\.[0-9]+\.[0-9]+$ ]] || { echo "release-archives: $version is not vX.Y.Z" >&2; exit 2; }
mkdir -p "$2"
out="$(cd "$2" && pwd)"
work=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -rf "$work"' EXIT

archives=()
for target in linux-amd64 linux-arm64 darwin-arm64; do
  name="vcrx-server-$version-$target"
  mkdir "$work/$name"
  CGO_ENABLED=0 GOOS="${target%-*}" GOARCH="${target#*-}" \
    go -C "$repo/server" build -trimpath -ldflags "-s -w -X main.version=$version" -o "$work/$name/vcrx" ./cmd/vcrx
  cp "$repo/LICENSE" "$work/$name/"
  if [ "${target%-*}" = linux ]; then
    cp "$repo"/packaging/linux/{install.sh,vcrx.service,vcrx.env,vcrx.yaml} "$work/$name/"
  fi
  # macOS tar would otherwise add its own metadata files to the archive.
  COPYFILE_DISABLE=1 tar -czf "$out/$name.tar.gz" -C "$work" "$name"
  archives+=("$name.tar.gz")
done

cd "$out"
if command -v sha256sum > /dev/null; then
  sha256sum "${archives[@]}" > SHA256SUMS.txt
else
  shasum -a 256 "${archives[@]}" > SHA256SUMS.txt
fi
cat SHA256SUMS.txt
