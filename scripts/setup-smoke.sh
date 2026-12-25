#!/usr/bin/env bash
# Builds the server, starts it with no account and no config on 127.0.0.1, and
# drives first-run setup, then adding a library, then adding and removing an
# IPTV provider, in headless Chrome (scripts/setup-smoke.mjs). Needs ffmpeg. Run from
# anywhere: scripts/setup-smoke.sh. Port: VCRX_SETUP_PORT (3753).
# With VCRX_SETUP_IMAGE=<image>, that image is started from the README's one-file
# install (packaging/docker/compose.yaml) instead, needing Docker and not Go; the
# account must then also outlive the container.
set -euo pipefail
repo="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
port="${VCRX_SETUP_PORT:-3753}"
dir="$(mktemp -d "${TMPDIR:-/tmp}/vcrx-setup-XXXXXX")"
pid=""
image="${VCRX_SETUP_IMAGE:-}"
# The install file with its media folder filled in, as an owner edits it, and
# the image, port and name a test needs on top.
compose() { docker compose -p "vcrx-setup-$port" -f "$dir/compose.yaml" -f "$dir/override.yaml" "$@"; }
# shellcheck disable=SC2329 # invoked by the EXIT trap
cleanup() {
  if [ -n "$pid" ]; then
    kill "$pid" 2> /dev/null || true
    wait "$pid" 2> /dev/null || true
  fi
  if [ -n "$image" ] && [ -f "$dir/override.yaml" ]; then compose down -v > /dev/null 2>&1 || true; fi
  rm -rf "$dir"
}
trap cleanup EXIT
mkdir -p "$dir/config" "$dir/cache" "$dir/media/Films/Test Film (2001)" "$dir/media/.hidden"
# One title for the library the smoke adds in the folder picker, and a loose
# file beside it that the picker must not list.
ffmpeg -loglevel error -f lavfi -i testsrc=duration=1:size=320x240:rate=24 -c:v libx264 -pix_fmt yuv420p \
  "$dir/media/Films/Test Film (2001)/Test Film (2001).mp4"
: > "$dir/media/loose.mkv"
server_log() {
  if [ -n "$image" ]; then compose logs --no-color > "$dir/server.log" 2>&1 || true; fi
  tail -n 40 "$dir/server.log" >&2
}
wait_up() {
  for _ in $(seq 1 150); do
    if curl -fsS "http://127.0.0.1:$port/healthz" > /dev/null 2>&1; then return 0; fi
    sleep 0.2
  done
  echo "setup-smoke: server did not start" >&2
  server_log
  exit 1
}
if [ -n "$image" ]; then
  # mktemp makes a private folder; the container's user reads the media as anyone else.
  chmod 755 "$dir"
  media_folder() { sed "s|/path/to/media|$1|" "$repo/packaging/docker/compose.yaml" > "$dir/compose.yaml"; }
  cat > "$dir/override.yaml" << YAML
services:
  vcrx:
    image: $image
    container_name: vcrx-setup-$port
    environment: { VCRX_BIND: 127.0.0.1, VCRX_PORT: "$port", VCRX_MDNS: "false" }
YAML
  # A mistyped media folder is an error, not an empty folder Docker makes.
  media_folder "$dir/no-such-folder"
  if compose up -d > "$dir/server.log" 2>&1 || [ -e "$dir/no-such-folder" ]; then
    echo "setup-smoke: a media folder that does not exist was accepted" >&2
    exit 1
  fi
  grep -q 'no-such-folder' "$dir/server.log" || { cat "$dir/server.log" >&2; exit 1; }
  media_folder "$dir/media"
  compose up -d
else
  (cd "$repo/server" && go build -o "$dir/vcrx" ./cmd/vcrx)
  VCRX_CONFIG_DIR="$dir/config" VCRX_CACHE_DIR="$dir/cache" VCRX_MEDIA_ROOTS="$dir/media" \
    VCRX_BIND=127.0.0.1 VCRX_PORT="$port" VCRX_WEB_DIR="$repo/server/web/static" \
    "$dir/vcrx" > "$dir/server.log" 2>&1 &
  pid=$!
fi
wait_up
status=0
node "$repo/scripts/setup-smoke.mjs" "http://127.0.0.1:$port" || status=$?
if [ "$status" -eq 0 ] && [ -n "$image" ]; then
  echo "install: an update replaces the container and keeps the account"
  compose up -d --force-recreate
  wait_up
  curl -fsS "http://127.0.0.1:$port/api/v1/server" | grep -Eq '"setup_needed": ?false' || {
    echo "  FAIL the new container asks for setup again" >&2
    status=1
  }
fi
if [ "$status" -ne 0 ]; then server_log; fi
exit "$status"
