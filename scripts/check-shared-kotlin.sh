#!/usr/bin/env bash
# Fails when two Kotlin files in tv/, android/ and shared/ are the same apart
# from their package, import and blank lines. Code both apps need goes in
# shared/src, once: with two copies, a fix reaches one app and misses the other.
# scripts/check-shared-kotlin_test.sh proves it can fail.
set -euo pipefail
cd "$(dirname "${BASH_SOURCE[0]}")/.."
# Copies that are still to move into shared/, by path below the app's package.
known='
caps/CapabilityBuilder.kt
caps/CodecNames.kt
data/EventRetryTest.kt
data/PlaybackEventSender.kt
data/SettingsStore.kt
discovery/FoundServers.kt
discovery/FoundServersTest.kt
discovery/LocalNetwork.kt
discovery/ResolveQueue.kt
discovery/ResolveQueueTest.kt
discovery/ServerDiscovery.kt
dlna/HomeNetworkAccessTest.kt
music/BookPositionTest.kt
music/MusicQueue.kt
music/MusicQueueTest.kt
net/ApiErrorTest.kt
net/ApiException.kt
net/ApiJson.kt
net/AuthInterceptor.kt
net/CleartextWarningTest.kt
net/ConvertedModelsTest.kt
net/InviteModels.kt
net/LmaApi.kt
net/ModelsTest.kt
net/MusicApi.kt
net/MusicModelsTest.kt
net/ProfileModels.kt
net/ServerAddress.kt
net/ServerAddressTest.kt
net/StaleUnauthorizedTest.kt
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
  BEGIN { n = split(ENVIRON["known"], k, /[ \n]+/); for (i = 1; i <= n; i++) skip[k[i]] = 1 }
  /^(package|import) / || /^[ \t\r]*$/ { next }
  { body[FILENAME] = body[FILENAME] $0 "\n" }
  END {
    for (i = 1; i < ARGC; i++) {
      f = ARGV[i]; b = body[f]; rel = f
      sub(/.*\/pete_builds\/vcrx\/((tv|mobile)\/)?/, "", rel)
      if (b == "" || rel in skip) continue
      if (b in seen) { print "check-shared-kotlin: " f " is a copy of " seen[b] "; keep one, in shared/src"; bad = 1 }
      else seen[b] = f
    }
    exit bad
  }' "${files[@]}" >&2
echo "check-shared-kotlin: ${#files[@]} files, no new copies"
