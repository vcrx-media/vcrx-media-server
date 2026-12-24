#!/usr/bin/env bash
# Tests scripts/release-formula.sh: it takes the Mac archive's checksum and no
# other, and writes nothing when there is none. Run: scripts/release-formula_test.sh
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -rf "$work"' EXIT
fail() { echo "release-formula_test: $*" >&2; exit 1; }
mkdir -p "$work/scripts" "$work/packaging/macos"
cp "$here/release-formula.sh" "$work/scripts/"
cp "$here/../packaging/macos/vcrx.rb.in" "$work/packaging/macos/"

mac=$(printf 'a%.0s' $(seq 64))
linux=$(printf 'b%.0s' $(seq 64))
cat > "$work/sums" << S
$linux  vcrx-server-v1.2.3-linux-arm64.tar.gz
$mac  vcrx-server-v1.2.3-darwin-arm64.tar.gz
$linux  vcrx-tv-v1.2.3.apk
S
write() { bash "$work/scripts/release-formula.sh" "$@" > /dev/null 2>&1; }
for bad in 1.2.3 v1.2 "v1.2.3;x"; do
  if write "$bad" "$work/sums"; then fail "accepted version '$bad'"; fi
done
if write v1.2.4 "$work/sums"; then fail "accepted a release without a Mac archive"; fi
[ ! -e "$work/Formula" ] || fail "wrote a formula it should have refused"

write v1.2.3 "$work/sums" || fail "refused a good release"
f="$work/Formula/vcrx.rb"
grep -qF "releases/download/v1.2.3/vcrx-server-v1.2.3-darwin-arm64.tar.gz\"" "$f" || fail "wrong url"
grep -qF "sha256 \"$mac\"" "$f" || fail "wrong checksum"
if grep -q '@[A-Z0-9]*@' "$f"; then fail "a placeholder is left"; fi
if command -v ruby > /dev/null; then ruby -c "$f" > /dev/null || fail "the formula is not valid Ruby"; fi
echo "release-formula_test: ok"
