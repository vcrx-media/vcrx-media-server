#!/usr/bin/env bash
# Tests scripts/ci-gate.sh on made-up workflow run lists.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
fail() { echo "ci-gate_test: $*" >&2; exit 1; }
run() { # name event status conclusion created [workflow_id]
  printf '{"name":"%s","event":"%s","status":"%s","conclusion":%s,"created_at":"%s","workflow_id":%s}' \
    "$1" "$2" "$3" "$([ "$4" = null ] && echo null || echo "\"$4\"")" "$5" "${6:-$(printf '%s' "$1" | cksum | cut -d' ' -f1)}"
}
gate() { # expected-exit runs...
  local want=$1 got=0 list
  shift
  list=$(IFS=,; echo "$*")
  echo "{\"workflow_runs\":[$list]}" | bash "$here/ci-gate.sh" > /dev/null || got=$?
  [ "$got" = "$want" ] || fail "runs [$list]: exit $got, want $want"
}

gate 0 "$(run server pull_request completed success 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 0 "$(run ci-gate pull_request in_progress null 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 2 # nothing listed yet: the runs may not exist yet
gate 2 "$(run server pull_request completed success 2026-12-10T01:00:00Z)" # secrets not listed yet
gate 2 "$(run server pull_request in_progress null 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 2 "$(run server pull_request queued null 2026-12-10T01:00:00Z)"
gate 1 "$(run server pull_request completed failure 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 1 "$(run tv push completed cancelled 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 1 "$(run tv push completed timed_out 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
gate 0 "$(run tv push completed skipped 2026-12-10T01:00:00Z)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
# A failed run re-run green: the newest counts.
gate 0 "$(run server pull_request completed failure 2026-12-10T01:00:00Z 7)" "$(run server pull_request completed success 2026-12-10T02:00:00Z 7)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
# Green, then a newer run that fails: the newest counts.
gate 1 "$(run server pull_request completed success 2026-12-10T01:00:00Z 7)" "$(run server pull_request completed failure 2026-12-10T02:00:00Z 7)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
# The same workflow by push and by pull request: both count.
gate 1 "$(run tv push completed failure 2026-12-10T01:00:00Z 9)" "$(run tv pull_request completed success 2026-12-10T01:00:00Z 9)" "$(run secrets pull_request completed success 2026-12-10T01:00:00Z)"
# A workflow that also runs on every branch push runs twice for each commit of a
# pull request, so every push trigger names its branches or its tags. A trigger
# written as a list or a single word cannot, so it counts as unfiltered.
unfiltered() {
  awk '/^on:.*push/ || /^ *- push *$/ { bad = 1 }
       /^[^ #]/ { if (push) bad = 1; push = 0 }
       /^  [a-z_]+:/ { if (push) bad = 1; push = ($1 == "push:") }
       push && /^    (branches|tags):/ { push = 0 }
       END { exit !(bad || push) }' "$1"
}
sample=$(mktemp "${TMPDIR:-/tmp}/ci-gate.XXXXXX")
trap 'rm -f "$sample"' EXIT
for on in 'on:\n  push:\n    paths: [a]\n  pull_request:\n' 'on:\n  push:\n    paths: [a]\npermissions:\n' \
  'on:\n  push:\n' 'on: [push, pull_request]\n' 'on: push\n' 'on:\n  - push\n'; do
  printf '%b' "$on" > "$sample"
  unfiltered "$sample" || fail "not seen as unfiltered: $on"
done
for on in 'on:\n  push:\n    branches: [main]\n    paths: [a]\npermissions:\n' 'on:\n  push:\n    tags:\n      - v1\n' 'on:\n  pull_request:\n'; do
  printf '%b' "$on" > "$sample"
  ! unfiltered "$sample" || fail "seen as unfiltered: $on"
done
for workflow in "$here"/../.github/workflows/*.yml; do
  ! unfiltered "$workflow" || fail "$(basename "$workflow"): push has no branches or tags filter"
done
echo "ci-gate_test: ok"
