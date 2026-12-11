#!/usr/bin/env bash
# Tests scripts/check-migrations.sh in a throwaway repository: adding a
# migration passes; editing, deleting or renaming one, or changing an old
# migrations.sum line, fails.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
cd "$work"
git init -q -b main .
git config user.email test@example.invalid
git config user.name test
mkdir -p server/internal/db/migrations
echo "CREATE TABLE a (x);" > server/internal/db/migrations/0001_a.sql
echo "CREATE TABLE b (x);" > server/internal/db/migrations/0002_b.sql
printf 'aaa  0001_a.sql\nbbb  0002_b.sql\n' > server/internal/db/migrations.sum
git add -A && git commit -q -m base
check() { bash "$here/check-migrations.sh" main > "$work/out" 2>&1; }
fail() { echo "check-migrations_test: $*" >&2; cat "$work/out" >&2; exit 1; }
reset() { git checkout -q -- . && git clean -qfd; }

check || fail "an unchanged tree failed"

echo "CREATE TABLE c (x);" > server/internal/db/migrations/0003_c.sql
echo "ccc  0003_c.sql" >> server/internal/db/migrations.sum
check || fail "adding a migration and its sum line failed"
reset

echo "-- edited" >> server/internal/db/migrations/0002_b.sql
sed -i.bak 's/^bbb/b2b/' server/internal/db/migrations.sum && rm server/internal/db/migrations.sum.bak
check && fail "an edited shipped migration with its sum line edited to match passed"
grep -q "0002_b.sql" "$work/out" || fail "the edited file was not named"
reset

git rm -q server/internal/db/migrations/0001_a.sql
check && fail "a deleted shipped migration passed"
reset; git reset -q --hard

git mv server/internal/db/migrations/0002_b.sql server/internal/db/migrations/0002_bb.sql
check && fail "a renamed shipped migration passed"
git reset -q --hard

printf 'aaa  0001_a.sql\n' > server/internal/db/migrations.sum
check && fail "a sum line that went passed"
reset

echo "check-migrations_test: ok"
