#!/usr/bin/env bash
# simulator.sh PLATFORM NAME: starts a simulator and prints its id. PLATFORM is
# iOS or tvOS. Takes the newest system that this Xcode's own SDK covers: a newer
# one may be installed too, which this Xcode does not know.
set -euo pipefail
case "$1" in
  iOS) sdk=iphonesimulator ;;
  tvOS) sdk=appletvsimulator ;;
  *) echo "simulator.sh: no platform $1" >&2; exit 2 ;;
esac
id="$(xcrun simctl list devices available --json | jq -r --arg platform "$1" --arg name "$2" \
  --arg sdk "$(xcrun --sdk "$sdk" --show-sdk-version)" '
  def version: [splits("[.-]") | tonumber];
  [.devices | to_entries[]
    | (.key | capture("SimRuntime\\.(?<platform>[A-Za-z]+)-(?<version>[0-9-]+)$")) as $system
    | select($system.platform == $platform and ($system.version | version) <= ($sdk | version))
    | {version: ($system.version | version), id: (.value[] | select(.name == $name) | .udid)}]
  | max_by(.version).id // empty')"
[ -n "$id" ] || { echo "simulator.sh: no $1 simulator named $2" >&2; exit 1; }
xcrun simctl boot "$id"
echo "$id"
