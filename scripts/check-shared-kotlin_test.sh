#!/usr/bin/env bash
# Tests scripts/check-shared-kotlin.sh in a made-up repo: a copy that differs only
# in its package and imports fails, one that differs in its code passes, and a
# listed copy must stay the same in both apps.
set -euo pipefail
src="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)/check-shared-kotlin.sh"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
fail() { echo "check-shared-kotlin_test: $*" >&2; exit 1; }
check() { # expected-exit what
  local got=0
  bash "$work/scripts/check-shared-kotlin.sh" > "$work/out" 2>&1 || got=$?
  [ "$got" = "$1" ] || fail "$2: exit $got, want $1: $(cat "$work/out")"
}
git init -q "$work"
mkdir -p "$work"/{scripts,tv/net,android/net,shared/net}
# The real script with one listed file in place of its own list.
awk '/^known=.$/ { print; print "player/P.kt"; inside = 1; next } inside && /^.$/ { inside = 0 } !inside' "$src" > "$work/scripts/check-shared-kotlin.sh"
check 2 "no Kotlin at all"
mkdir -p "$work"/{tv/pete_builds/vcrx/tv,android/pete_builds/vcrx/mobile}/player
printf 'package a.tv.player\n\nfun p() = 1\n' > "$work/tv/pete_builds/vcrx/tv/player/P.kt"
printf 'package a.mobile.player\n\nfun p() = 1\n' > "$work/android/pete_builds/vcrx/mobile/player/P.kt"
printf 'package a.tv.net\n\nimport a.tv.X\n\nfun f() = 1\n' > "$work/tv/net/A.kt"
printf 'package a.mobile.net\n\nfun f() = 2\n' > "$work/android/net/A.kt"
check 0 "code that differs"
# Under another name too: the name is not what makes it a copy.
printf 'package a.mobile.net\nimport a.mobile.X\nimport a.mobile.Y\n\nfun f() = 1\n' > "$work/android/net/B.kt"
check 1 "a phone copy of a TV file"
grep -q "tv/net/A.kt is a copy of android/net/B.kt" "$work/out" || fail "the copies are not named: $(cat "$work/out")"
rm "$work/android/net/B.kt"
printf 'package a.net\n\nfun f() = 1\n' > "$work/shared/net/A.kt"
check 1 "an app's copy of a shared file"
rm "$work/shared/net/A.kt"
echo 'fun fixed() = 1' >> "$work/tv/pete_builds/vcrx/tv/player/P.kt"
check 1 "a listed copy changed in one app"
grep -q "player/P.kt is no longer the same" "$work/out" || fail "the changed copy is not named: $(cat "$work/out")"
echo "check-shared-kotlin_test: ok"
