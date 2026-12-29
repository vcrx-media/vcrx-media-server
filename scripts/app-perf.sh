#!/usr/bin/env bash
# Measures the TV or phone app on a real device over adb: cold start time,
# frame times while a D-pad moves along Home, and memory. docs/PERFORMANCE.md
# says how to read the numbers. Run by hand: CI has no Google TV hardware.
#
#   scripts/app-perf.sh <device> [tv|phone] [starts]
#
# <device> is a name from "adb devices", always given, so no other device in
# the house is ever touched. The app must be installed and signed in. It is
# closed and opened again [starts] times (10), so nothing should be playing.
set -euo pipefail

usage() { echo "usage: app-perf.sh <device from adb devices> [tv|phone] [starts]" >&2; exit 2; }
device="${1:-}" app="${2:-tv}" starts="${3:-10}"
[ -n "$device" ] || usage
case "$app" in
  tv) pkg=io.github.pete_builds.vcrx.tv launcher=LEANBACK_LAUNCHER ;;
  phone) pkg=io.github.pete_builds.vcrx.mobile launcher=LAUNCHER ;;
  *) usage ;;
esac
case "$starts" in '' | *[!0-9]* | 0) usage ;; esac
on() { adb -s "$device" "$@" < /dev/null; }

on get-state > /dev/null || { echo "app-perf: $device is not connected" >&2; exit 1; }
version="$(on shell dumpsys package "$pkg" | tr -d '\r' | sed -n 's/^ *versionName=//p' | head -1)"
[ -n "$version" ] || { echo "app-perf: $pkg is not installed on $device" >&2; exit 1; }
prop() { on shell getprop "$1" | tr -d '\r'; }
echo "$(prop ro.product.model), Android $(prop ro.build.version.release), $app app $version, $(date +%Y-%m-%d)"

times=""
for _ in $(seq 1 "$starts"); do
  on shell am force-stop "$pkg"
  sleep 2
  out="$(on shell am start -W -a android.intent.action.MAIN -c "android.intent.category.$launcher" -n "$pkg/$pkg.ui.MainActivity" | tr -d '\r')"
  ms="$(sed -n 's/^TotalTime: //p' <<< "$out")"
  [ -n "$ms" ] || { echo "app-perf: the app did not start: $out" >&2; exit 1; }
  times+="$ms"$'\n'
  sleep 3
done
sorted="$(printf '%s' "$times" | sort -n)"
# The middle one, or the mean of the two in the middle.
low="$(sed -n "$(((starts + 1) / 2))p" <<< "$sorted")" high="$(sed -n "$((starts / 2 + 1))p" <<< "$sorted")"
half=""
[ $(((low + high) % 2)) = 0 ] || half=.5
echo "cold start to first frame, $starts times: median $(((low + high) / 2))$half ms, slowest $(tail -1 <<< "$sorted") ms"

# Home, with a row to move along. Both apps name the cards of Home's rows
# "home_row", and nothing else: a page without them is another page, or Home not
# loaded. Android calls the node itself scrollable only when more cards than fit.
home_shows() {
  local screen
  screen="$(on exec-out uiautomator dump /dev/tty 2> /dev/null)" || return 1
  grep -qE '<node [^>]*resource-id="home_row"[^>]* scrollable="true"' <<< "$screen"
}
tries=0
until home_shows; do
  tries=$((tries + 1))
  [ "$tries" -lt 30 ] || { echo "app-perf: Home did not show with rows on it. Is the app signed in, past the profile picker, with a row on Home that has more titles than fit? The app must be newer than 0.5.1." >&2; exit 1; }
  sleep 1
done
# Its pictures come after it. Frames are counted from here.
sleep 5
if [ "$app" = tv ]; then
  on shell dumpsys gfxinfo "$pkg" reset > /dev/null
  # Into the first row, along it and back, then down five rows and up again.
  for key in RIGHT RIGHT RIGHT RIGHT RIGHT RIGHT LEFT LEFT LEFT LEFT LEFT DOWN DOWN DOWN DOWN DOWN UP UP UP UP UP; do
    on shell input keyevent "KEYCODE_DPAD_$key"
    sleep 0.3
  done
  echo "frames while the D-pad moves along Home:"
else
  echo "frames since the start (scroll Home by hand first to measure scrolling):"
fi
frames="$(on shell dumpsys gfxinfo "$pkg" | tr -d '\r')"
sed -n -e 's/^\(Total frames rendered: .*\)/  \1/p' -e 's/^\(Janky frames: .*\)/  \1/p' -e 's/^\(9[059]th percentile: .*\)/  \1/p' <<< "$frames"
echo "memory on Home:"
memory="$(on shell dumpsys meminfo "$pkg" | tr -d '\r')"
sed -n -e 's/^ *\(Java Heap\): *\([0-9]*\).*/  \1 \2 KB/p' -e 's/^ *\(Native Heap\): *\([0-9]*\).*/  \1 \2 KB/p' \
  -e 's/^ *\(Graphics\): *\([0-9]*\).*/  \1 \2 KB/p' -e 's/^ *TOTAL PSS: *\([0-9]*\).*/  Total (PSS) \1 KB/p' <<< "$memory"
