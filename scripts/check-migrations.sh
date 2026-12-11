#!/usr/bin/env bash
# check-migrations.sh BASE: fails when, compared with BASE (a commit or branch,
# e.g. origin/main), a shipped migration changed. In
# server/internal/db/migrations only new files may appear, and BASE's
# migrations.sum must be the start of this tree's: it only ever grows.
# TestMigrationsAreAppendOnly checks each file against migrations.sum in the
# same tree, so an edited migration with its sum line edited to match passes
# it; this compares with what already shipped.
set -euo pipefail
base=${1:?usage: scripts/check-migrations.sh BASE}
dir=server/internal/db/migrations
sum=server/internal/db/migrations.sum

bad=$(git diff --name-status --no-renames "$base" -- "$dir" | awk '$1 != "A"')
if [ -n "$bad" ]; then
  echo "check-migrations: shipped migrations changed since $base (only new files may be added):" >&2
  echo "$bad" >&2
  exit 1
fi
old=$(git show "$base:$sum")
new=$(cat "$sum")
case "$new" in
  "$old"*) ;;
  *)
    echo "check-migrations: migrations.sum lines from $base changed or went; it only ever grows" >&2
    exit 1
    ;;
esac
echo "check-migrations: only additions since $base"
