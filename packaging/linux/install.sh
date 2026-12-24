#!/usr/bin/env bash
# Installs, updates or removes VCRX Media Server on a Linux host with systemd.
# Run it from the unpacked release folder:
#   sudo ./install.sh                             install, or update in place
#   sudo ./install.sh --uninstall                 remove the program, keep the data
#   sudo ./install.sh --uninstall --delete-data   remove the settings and database too
#
# Running it again is the update: settings files are never overwritten, and the
# database is copied to the data folder's backups before the new version starts.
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
    rm -rf "$etc" "$data"
    if id vcrx > /dev/null 2>&1; then userdel vcrx; fi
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

stage=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -rf "$stage"' EXIT
chmod 755 "$stage"
install -m 755 "$here/vcrx" "$stage/vcrx"
new=$("$stage/vcrx" version) || die "this binary does not run here; download the archive for $(uname -m)"

if ! id vcrx > /dev/null 2>&1; then
  shell=$(command -v nologin || echo /usr/sbin/nologin)
  useradd --system --user-group --no-create-home --home-dir /var/lib/vcrx --shell "$shell" vcrx
  say "created the system user vcrx"
fi
install -d -m 750 -o root -g vcrx "$etc"
install -d -m 750 -o vcrx -g vcrx "$data" "$data/backups" "$cache"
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
if [ -f "$unit" ]; then
  systemctl stop vcrx.service
fi
if [ -f "$data/vcrx.db" ]; then
  # Stopped, so the files are a consistent set.
  backup=$(mktemp -d "$data/backups/pre-update-$(date -u +%Y%m%dT%H%M%SZ).XXXXXX")
  for f in "$data/vcrx.db" "$data/vcrx.db-wal" "$data/vcrx.db-shm"; do
    if [ -f "$f" ]; then cp -p "$f" "$backup/"; fi
  done
  chown -R vcrx:vcrx "$backup"
  say "copied the database to $backup"
fi
install -d -m 755 "$(dirname "$bin")" "$(dirname "$unit")"
install -m 755 "$stage/vcrx" "$bin"
install -m 644 "$here/vcrx.service" "$unit"
systemctl daemon-reload
systemctl enable --quiet vcrx.service
systemctl restart vcrx.service

# The settings file says which port to ask.
healthy() {
  (
    set -a
    # shellcheck source=/dev/null
    . "$etc/vcrx.env"
    "$bin" healthcheck
  ) > /dev/null 2>&1
}
for _ in $(seq 1 "${VCRX_WAIT:-30}"); do
  if systemctl is-active --quiet vcrx.service && healthy; then
    say "$new is running. Open http://<this computer's address>:3750/ from your network."
    exit 0
  fi
  sleep 1
done
die "$new did not answer. See: journalctl -u vcrx -n 50"
