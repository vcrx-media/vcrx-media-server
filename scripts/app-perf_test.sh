#!/usr/bin/env bash
# Checks app-perf.sh against a stand-in adb: the numbers it reads out, and that
# it talks to the device it was given and no other. The stand-in's answers are
# invented, in the form Android prints.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
fail() { echo "app-perf_test: $1" >&2; exit 1; }

cat > "$tmp/adb" << 'ADB'
#!/usr/bin/env bash
echo "$*" >> "$ADB_LOG"
[ "$1 $2" = "-s 192.168.1.50:5555" ] || { echo "wrong device: $*" >&2; exit 1; }
shift 2
case "$*" in
  get-state) echo device ;;
  "shell getprop ro.product.model") printf 'Test TV\r\n' ;;
  "shell getprop ro.build.version.release") printf '14\r\n' ;;
  "shell dumpsys package"*) [ -n "${ABSENT:-}" ] || printf '    versionName=1.2.3\r\n' ;;
  "shell am start"*)
    n="$(grep -c 'am start' "$ADB_LOG")"
    printf 'Status: ok\r\nLaunchState: COLD\r\nTotalTime: %s\r\nWaitTime: 9999\r\nComplete\r\n' "$((400 + n * 100))" ;;
  *"gfxinfo"*reset) ;;
  "shell dumpsys gfxinfo"*) printf 'Total frames rendered: 200\r\nJanky frames: 10 (5.00%%)\r\nJanky frames (legacy): 50 (25.00%%)\r\n50th percentile: 7ms\r\n90th percentile: 14ms\r\n95th percentile: 19ms\r\n99th percentile: 40ms\r\n' ;;
  "shell dumpsys meminfo"*) printf '           Java Heap:    20480                          30000\r\n         Native Heap:    40960                          50000\r\n            Graphics:    10240                          10240\r\n           TOTAL PSS:    98765            TOTAL RSS:   150000\r\n' ;;
esac
ADB
printf '#!/bin/sh\n' > "$tmp/sleep"
chmod +x "$tmp/adb" "$tmp/sleep"
export PATH="$tmp:$PATH" ADB_LOG="$tmp/log"

: > "$ADB_LOG"
out="$("$here/app-perf.sh" 192.168.1.50:5555 tv 3)"
for want in "Test TV, Android 14, tv app 1.2.3" "3 times: median 600 ms, slowest 700 ms" "Total frames rendered: 200" \
  "Janky frames: 10 (5.00%)" "95th percentile: 19ms" "Java Heap 20480 KB" "Total (PSS) 98765 KB"; do
  grep -qF "$want" <<< "$out" || fail "no \"$want\" in: $out"
done
if grep -q legacy <<< "$out"; then fail "the older jank count is shown as well"; fi

: > "$ADB_LOG"
if "$here/app-perf.sh" 2> /dev/null; then fail "ran without a device"; fi
[ ! -s "$ADB_LOG" ] || fail "asked adb for something without a device"
if ABSENT=1 "$here/app-perf.sh" 192.168.1.50:5555 2> /dev/null; then fail "ran without the app"; fi
if grep -q force-stop "$ADB_LOG"; then fail "closed an app that is not installed"; fi
echo "app-perf_test: ok"
