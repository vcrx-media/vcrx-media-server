#!/usr/bin/env bash
# Installs, updates or removes VCRX Media Server on a Linux host with systemd.
# Run it from the unpacked release folder:
#   sudo ./install.sh                             install, or update in place
#   sudo ./install.sh --uninstall                 remove the program, keep the data
#   sudo ./install.sh --uninstall --delete-data   remove the settings and database too
#
# Running it again is the update: settings files are never overwritten, and the
# database is copied to the data folder's backups before the new version starts.
# The service user owns the data and cache folders, so root never writes, copies
# or chowns inside them: that runs as vcrx, which a planted link cannot fool.
# VCRX_ROOT prefixes every path, for install_test.sh.
set -euo pipefail

here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
root="${VCRX_ROOT:-}"
bin="$root/usr/local/bin/vcrx"
unit="$root/etc/systemd/system/vcrx.service"
etc="$root/etc/vcrx"
data="$root/var/lib/vcrx"
cache="$root/var/cache/vcrx"

say() { echo "vcrx: $*"; }
die() { echo "vcrx: $*" >&2; exit 1; }

uninstall=0 delete=0
for arg in "$@"; do
  case "$arg" in
    --uninstall) uninstall=1 ;;
    --delete-data) delete=1 ;;
    *) die "unknown option $arg (--uninstall, --delete-data)" ;;
  esac
done
[ "$delete" = 0 ] || [ "$uninstall" = 1 ] || die "--delete-data goes with --uninstall"
[ "$(id -u)" = 0 ] || die "run this with sudo"
command -v systemctl > /dev/null || die "this needs systemd; on other systems use the Docker image"

if [ "$uninstall" = 1 ]; then
  if [ -f "$unit" ]; then
    systemctl disable --now vcrx.service || die "could not stop vcrx.service; nothing was removed"
  fi
  rm -f "$unit" "$bin"
  rm -rf "$cache"
  systemctl daemon-reload
  if [ "$delete" = 1 ]; then
    # Only the user this script created is removed with the data.
    ours=0
    [ -f "$etc/made-the-user" ] && ours=1
    rm -rf "$etc" "$data"
    if id vcrx > /dev/null 2>&1; then
      if [ "$ours" = 1 ]; then
        userdel vcrx
      else
        say "kept the user vcrx, which was there before the install"
      fi
    fi
    say "removed, with its settings and database"
  else
    say "removed. Settings stay in $etc and the database in $data."
    say "Install again to carry on, or delete them with: sudo ./install.sh --uninstall --delete-data"
  fi
  exit 0
fi

# Everything that can refuse the install is checked before anything changes.
[ -f "$here/vcrx" ] || die "no vcrx binary next to this script; run it from the unpacked release"
if ! command -v ffmpeg > /dev/null || ! command -v ffprobe > /dev/null; then
  cat >&2 << 'EOF'
vcrx: ffmpeg and ffprobe are needed. Install them, then run this again:
  Debian, Ubuntu:  sudo apt install ffmpeg
  Fedora:          enable RPM Fusion (https://rpmfusion.org/Configuration), then
                   sudo dnf install --allowerasing ffmpeg
  Arch:            sudo pacman -S ffmpeg
EOF
  exit 1
fi
# A stripped ffmpeg (Fedora's ffmpeg-free) plays files as they are but cannot convert video.
encoders=$(ffmpeg -hide_banner -encoders 2> /dev/null || true)
case "$encoders" in
  *libx264*) ;;
  *) say "warning: this ffmpeg has no libx264, so the server cannot convert video" ;;
esac

# A setting from vcrx.env, read as text: the file is never run by root.
setting() {
  [ -f "$etc/vcrx.env" ] || return 0
  sed -n "s/^$1=//p" "$etc/vcrx.env" | tail -n 1 | tr -d "\"' \r"
}
# The backup and the dry run know one data folder.
if [ -f "$etc/vcrx.env" ]; then
  dir=$(setting VCRX_CONFIG_DIR)
  [ "${dir%/}" = /var/lib/vcrx ] ||
    die "VCRX_CONFIG_DIR in $etc/vcrx.env is '$dir', not /var/lib/vcrx. This script backs up and checks only that folder, so it changed nothing. Put the line back and move the data there."
fi

# was: the server was running. stopped: it was stopped and nothing has replaced
# it yet. swapping: the program is being replaced and not yet started.
# partial: a database copy that is not complete.
was=0 stopped=0 swapping=0 partial="" saved=""
installed_not_started="the new version is installed but did not start: journalctl -u vcrx -n 50"
stage=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
# shellcheck disable=SC2329 # the EXIT trap calls it
finish() {
  status=$?
  trap - EXIT
  # A second Ctrl-C, or the terminal going away, must not stop the restart.
  trap '' HUP INT TERM
  # Interrupted after the program was replaced: nothing else will start it.
  if [ "$swapping" = 1 ] && [ ! -e "$bin.new" ]; then
    stopped=0
    rm -f "$unit.new"
    if [ "$was" = 1 ] && systemctl daemon-reload && systemctl start vcrx.service; then
      say "interrupted: the new version is installed and was started. Check: journalctl -u vcrx -n 50" >&2
    else
      say "$installed_not_started" >&2
    fi
  fi
  rm -rf "$stage" "$bin.new" "$unit.new"
  if [ -n "$partial" ]; then runuser -u vcrx -- rm -rf "$partial" || true; fi
  if [ "$stopped" = 1 ]; then
    if systemctl start vcrx.service; then
      say "the update failed. The old version is running again; see the error above." >&2
    else
      say "the update failed, and the old version did not start: journalctl -u vcrx -n 50" >&2
    fi
  fi
  exit "$status"
}
trap finish EXIT
chmod 755 "$stage"
install -m 755 "$here/vcrx" "$stage/vcrx"
new=$("$stage/vcrx" version) ||
  die "this binary does not run here. Check the download is for $(uname -m); if ${TMPDIR:-/tmp} is mounted noexec, run: sudo TMPDIR=/var/tmp ./install.sh"

made=0
if ! id vcrx > /dev/null 2>&1; then
  shell=$(command -v nologin || echo /usr/sbin/nologin)
  useradd --system --user-group --no-create-home --home-dir /var/lib/vcrx --shell "$shell" vcrx
  made=1
  say "created the system user vcrx"
fi
install -d -m 750 -o root -g vcrx "$etc"
[ "$made" = 0 ] || : > "$etc/made-the-user"
# Their parents are root's. What is inside them is vcrx's to make.
install -d -m 750 -o vcrx -g vcrx "$data" "$cache"
runuser -u vcrx -- mkdir -p -m 750 "$data/backups"
for f in vcrx.env vcrx.yaml; do
  if [ -e "$etc/$f" ]; then
    say "kept $etc/$f"
  else
    install -m 640 -o root -g vcrx "$here/$f" "$etc/$f"
  fi
done

if [ -f "$data/vcrx.db" ]; then
  # The new version migrates a copy first, while the old one keeps serving: a
  # database it cannot open (a newer one, after a downgrade) stops here.
  install -d -m 700 -o vcrx -g vcrx "$stage/dry"
  runuser -u vcrx -- "$stage/vcrx" migrate-check -from "$data/vcrx.db" -db "$stage/dry/vcrx.db" ||
    die "$new cannot use this database; nothing was changed and the old version is still running"
fi
# The settings file says where to ask. The check runs as vcrx, like the server.
healthy() { # healthy <binary>
  runuser -u vcrx -- env VCRX_CONFIG_DIR="$data" VCRX_CONFIG_FILE="$etc/vcrx.yaml" \
    VCRX_PORT="$(setting VCRX_PORT)" VCRX_BIND="$(setting VCRX_BIND)" \
    "$1" healthcheck > /dev/null 2>&1
}
port=$(setting VCRX_PORT)
[ -n "$port" ] || port=$(sed -n 's/^port:[[:space:]]*\([0-9][0-9]*\).*/\1/p' "$etc/vcrx.yaml" | tail -n 1)
port=${port:-3750}

if [ -f "$unit" ]; then
  # Marked before the stop: an interrupted stop still ends in a restart.
  if systemctl is-active --quiet vcrx.service; then was=1 stopped=1; fi
  systemctl stop vcrx.service || die "could not stop vcrx.service; nothing was changed"
fi
# Ours is stopped, so an answer now is another server's, and would pass for
# ours below.
if healthy "$stage/vcrx"; then
  die "another server already answers on port $port. Stop it, or set another VCRX_PORT in $etc/vcrx.env, and run this again."
fi
if [ -f "$data/vcrx.db" ]; then
  # Stopped, so the files are a consistent set.
  partial=$(runuser -u vcrx -- mktemp -d "$data/backups/pre-update-$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
  for f in "$data/vcrx.db" "$data/vcrx.db-wal" "$data/vcrx.db-shm"; do
    if [ -f "$f" ]; then runuser -u vcrx -- cp -p "$f" "$partial/"; fi
  done
  say "copied the database to $partial"
  saved="$partial" partial=""
fi
# A folder that is already there keeps its owner and mode.
for dir in "$(dirname "$bin")" "$(dirname "$unit")"; do
  [ -d "$dir" ] || install -d -m 755 "$dir"
done
# Both are written in full before either replaces the old one.
install -m 755 "$stage/vcrx" "$bin.new"
install -m 644 "$here/vcrx.service" "$unit.new"
swapping=1
mv -f "$bin.new" "$bin"
# The old program is gone from here on, so nothing starts it again.
stopped=0
not_started() {
  swapping=0
  die "$installed_not_started"
}
mv -f "$unit.new" "$unit" || not_started
systemctl daemon-reload || not_started
systemctl enable --quiet vcrx.service || not_started
systemctl restart vcrx.service || not_started
swapping=0

# serve backs up and migrates the database before it listens, which takes long
# for a large one. The wait goes on while the service runs and ends early when
# it has failed, keeps restarting or was stopped by hand. The unit is Type=simple, so systemd puts no
# time limit on this.
restarts() { systemctl show -p NRestarts --value vcrx.service; }
before=$(restarts)
limit=${VCRX_WAIT:-3600} broken=0
for i in $(seq 1 "$limit"); do
  if systemctl is-active --quiet vcrx.service && healthy "$bin"; then
    say "$new is running. Open http://<this computer's address>:$port/ from your network."
    exit 0
  fi
  if systemctl is-failed --quiet vcrx.service || [ "$(restarts)" -ge $((before + 2)) ]; then
    broken=1
    break
  fi
  # Stopped by hand: a service waiting to be restarted is "activating" instead.
  if [ "$(systemctl show -p ActiveState --value vcrx.service)" = inactive ]; then
    broken=2
    break
  fi
  if [ $((i % 30)) = 0 ]; then say "still waiting for $new to answer; it may be upgrading the database"; fi
  sleep 1
done
if [ "$broken" = 0 ]; then
  say "no answer after $limit seconds. The server may still be upgrading the database: watch it with journalctl -u vcrx -f, and do not stop it while it works." >&2
fi
if [ -n "$saved" ]; then
  say "to go back, see \"Go back to an older version\" in docs/INSTALL-LINUX.md; the database from before this update is in $saved" >&2
fi
if [ "$broken" = 2 ]; then
  die "vcrx.service was stopped before $new answered. Start it with: sudo systemctl start vcrx"
fi
die "$new did not answer. See: journalctl -u vcrx -n 50 (if it says the address is in use, another program holds port $port)"
