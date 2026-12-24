#!/usr/bin/env bash
# Test for release-tags.sh: a release moves X.Y and latest forward only,
# compared as versions. Run: scripts/release-tags_test.sh
set -euo pipefail

here="$(cd "$(dirname "$0")" && pwd)"
fail() { echo "release-tags_test: $1" >&2; exit 1; }
err=$(mktemp "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -f "$err"' EXIT

# moves <what it is> <tag> <tags to move, space separated> <tag>...
moves() {
  local name="$1" tag="$2" want="$3" got
  shift 3
  got=$(printf 'refs/tags/%s\n' "$@" | "$here/release-tags.sh" "$tag" 2> "$err" | tr '\n' ' ') || fail "$name: failed: $(cat "$err")"
  [ "${got% }" = "$want" ] || fail "$name: $tag moved '${got% }', not '$want'"
}

moves "the newest release" v0.4.2 "0.4 latest" v0.4.0 v0.4.1 v0.4.2
moves "an older release run again" v0.4.1 "" v0.4.0 v0.4.1 v0.4.2
grep -q 'latest stays: v0.4.2 is higher' "$err" || fail "no line saying why latest stays"
moves "a patch on an older minor line" v0.4.3 "0.4" v0.4.2 v0.4.3 v0.5.0
moves "an older patch on an older minor line" v0.4.2 "" v0.4.2 v0.4.3 v0.5.0
moves "0.10 after 0.9" v0.10.0 "0.10 latest" v0.9.0 v0.9.9 v0.10.0
moves "0.9 run again after 0.10" v0.9.0 "0.9" v0.9.0 v0.10.0
moves "patch 10 after patch 9" v0.4.10 "0.4 latest" v0.4.9 v0.4.10
moves "1.10 is not in the 1.1 line" v1.1.1 "1.1" v1.1.1 v1.10.0
moves "other tags do not count" v0.4.2 "0.4 latest" v0.4.2 v0.5.0-rc.1 v9 nightly android-v9.0.0
moves "a pre-release" v0.5.0-rc.1 "" v0.4.2 v0.5.0-rc.1
if "$here/release-tags.sh" v0.4.2 < /dev/null > /dev/null 2>&1; then fail "an empty tag list moved the tags"; fi
# A list that lost this release, as a cut-off page would, moves nothing either.
if printf 'v0.4.0\nv0.4.1\n' | "$here/release-tags.sh" v0.4.2 > /dev/null 2>&1; then fail "a list without the release moved the tags"; fi

echo "release-tags_test: ok"
