#!/usr/bin/env bash
# Fails when two Kotlin files in tv/, android/ and shared/ are the same apart
# from their package, import and blank lines. Code both apps need goes in
# shared/src, once: with two copies, a fix reaches one app and misses the other.
# scripts/check-shared-kotlin_test.sh proves it can fail.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# Copies left in place: the players keep their own files. Each is held the same in
# both apps. Paths are below the app's package.
known='
player/ConvertedStreamTest.kt
player/PlaybackReporter.kt
player/PlaybackReporterTest.kt
'
files=()
while IFS= read -r -d '' f; do
  [ -f "$f" ] && files+=("$f")
done < <(git ls-files -z --cached --others --exclude-standard -- 'tv/*.kt' 'android/*.kt' 'shared/*.kt')
[ "${#files[@]}" -gt 0 ] || { echo "check-shared-kotlin: found no Kotlin files" >&2; exit 2; }
known="$known" awk '
  BEGIN { n = split(ENVIRON["known"], k, /[ \n]+/); for (i = 1; i <= n; i++) if (k[i] != "") listed[k[i]] = 1 }
  /^(package|import) / || /^[ \t\r]*$/ { next }
  { body[FILENAME] = body[FILENAME] $0 "\n" }
  END {
    for (i = 1; i < ARGC; i++) {
      f = ARGV[i]; b = body[f]; rel = f
      sub(/.*\/pete_builds\/vcrx\/((tv|mobile)\/)?/, "", rel)
      if (b == "") continue
      if (rel in listed) { if (rel in first && first[rel] == b) same[rel] = 1; else first[rel] = b; continue }
      if (b in seen) { print "check-shared-kotlin: " f " is a copy of " seen[b] "; keep one, in shared/src"; bad = 1 }
      else seen[b] = f
    }
    for (rel in listed) if (!(rel in same)) {
      print "check-shared-kotlin: " rel " is no longer the same in both apps; change both copies, or move it to shared/src and take it off the list"; bad = 1
    }
    exit bad
  }' "${files[@]}" >&2
echo "check-shared-kotlin: ${#files[@]} files, no new copies"
