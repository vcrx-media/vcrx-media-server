#!/usr/bin/env bash
# Tests scripts/release-archives.sh with a real build: each archive holds the
# binary for its system, built with the version, and what installs it, and
# SHA256SUMS.txt covers every archive. Needs Go.
# Run: scripts/release-archives_test.sh
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -rf "$work"' EXIT
fail() { echo "release-archives_test: $*" >&2; exit 1; }

for bad in "" 1.2.3 v1.2 main; do
  if bash "$here/release-archives.sh" "$bad" "$work/bad" > /dev/null 2>&1; then fail "accepted version '$bad'"; fi
done

bash "$here/release-archives.sh" v9.8.7 "$work/out" > /dev/null
cd "$work/out"
if command -v sha256sum > /dev/null; then sum=(sha256sum); else sum=(shasum -a 256); fi
"${sum[@]}" -c SHA256SUMS.txt > /dev/null || fail "a checksum does not match"
[ "$(awk '{print $2}' SHA256SUMS.txt | sort)" = "$(printf '%s\n' *.tar.gz | sort)" ] || fail "SHA256SUMS.txt does not list exactly the archives"

check() { # target files...
  local target=$1 name="vcrx-server-v9.8.7-$1" want got
  shift
  [ -f "$name.tar.gz" ] || fail "no $name.tar.gz"
  want=$(printf '%s\n' "$@" | sort)
  got=$(tar -tzf "$name.tar.gz" | sed -n "s|^$name/\(..*\)|\1|p" | sort)
  [ "$got" = "$want" ] || fail "$name holds: $got"
  tar -xzf "$name.tar.gz"
  info=$(go version -m "$name/vcrx")
  grep -q "GOOS=${target%-*}\$" <<< "$info" || fail "$name: not built for ${target%-*}"
  grep -q "GOARCH=${target#*-}\$" <<< "$info" || fail "$name: not built for ${target#*-}"
  grep -qa "v9\.8\.7" "$name/vcrx" || fail "$name: the version is not in the binary"
}
linux=(vcrx LICENSE install.sh vcrx.service vcrx.env vcrx.yaml)
check linux-amd64 "${linux[@]}"
check linux-arm64 "${linux[@]}"
check darwin-arm64 vcrx LICENSE
[ -x vcrx-server-v9.8.7-linux-amd64/install.sh ] || fail "install.sh is not executable"
echo "release-archives_test: ok"
