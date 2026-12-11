#!/usr/bin/env bash
# ci-gate.sh: reads GitHub's workflow runs for one commit (the JSON of
# GET /repos/{repo}/actions/runs?head_sha=...) on stdin, and decides for the
# ci-gate workflow whether every other workflow on that commit passed.
# Prints "pending", "pass" or "fail: <workflows>", and exits 0 for pass, 1
# for fail, 2 for pending. Of several runs of one workflow and event (a
# re-run, a reopened pull request), the newest counts. A workflow skipped by
# its paths filter has no run and does not count; success, skipped and
# neutral pass. Until a run of $GATE_ALWAYS (the secrets workflow, which runs
# on every pull request) is listed, the list may not be complete yet, so the
# answer is pending.
set -euo pipefail
always=${GATE_ALWAYS:-secrets}
verdict=$(jq -r --arg always "$always" '
  [.workflow_runs[] | select(.name != "ci-gate")]
  | group_by([.workflow_id, .event])
  | map(max_by(.created_at))
  | if all(.[]; .name != $always) then "pending"
    elif any(.[]; .status != "completed") then "pending"
    else ([.[] | select(.conclusion | IN("success", "skipped", "neutral") | not) | "\(.name) (\(.event)): \(.conclusion)"]
      | if length == 0 then "pass" else "fail: " + join(", ") end)
    end')
echo "$verdict"
case "$verdict" in
  pass) exit 0 ;;
  pending) exit 2 ;;
  *) exit 1 ;;
esac
