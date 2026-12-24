#!/usr/bin/env bash
# Tests packaging/linux/install.sh with stand-ins for the system commands,
# under a throwaway root: it must refuse without ffmpeg, never overwrite a
# settings file or the database, back the database up before an update, stop
# before changing anything when the new version cannot open it, and keep the
# data on uninstall unless told otherwise. Run: packaging/linux/install_test.sh
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
work=$(mktemp -d "${TMPDIR:-/tmp}/vcrx.XXXXXX")
trap 'rm -rf "$work"' EXIT
fail() { echo "install_test: $*" >&2; exit 1; }

export LOG="$work/log" STATE="$work/state"
stub="$work/bin"
mkdir -p "$stub" "$STATE"
cat > "$stub/id" << 'S'
#!/bin/sh
[ "$1" = -u ] && { echo "${FAKE_UID:-0}"; exit 0; }
[ -f "$STATE/user" ]
S
cat > "$stub/useradd" << 'S'
#!/bin/sh
echo "useradd $*" >> "$LOG"; : > "$STATE/user"
S
cat > "$stub/userdel" << 'S'
#!/bin/sh
echo "userdel $*" >> "$LOG"; rm -f "$STATE/user"
S
cat > "$stub/systemctl" << 'S'
#!/bin/sh
echo "systemctl $*" >> "$LOG"
[ "$1" = is-active ] && [ "${FAIL:-}" = start ] && exit 3
exit 0
S
# No root here: owners and groups are dropped, everything else is kept.
cat > "$stub/install" << 'S'
#!/usr/bin/env bash
args=()
while [ $# -gt 0 ]; do
  case "$1" in -o | -g) shift 2 ;; *) args+=("$1"); shift ;; esac
done
PATH=/usr/bin:/bin exec install "${args[@]}"
S
cat > "$stub/chown" << 'S'
#!/bin/sh
echo "chown $*" >> "$LOG"
S
cat > "$stub/runuser" << 'S'
#!/bin/sh
shift 3 # -u vcrx --
exec "$@"
S
cat > "$stub/ffmpeg" << 'S'
#!/bin/sh
echo " V....D ${ENCODER:-libx264}  H.264"
S
printf '#!/bin/sh\nexit 0\n' > "$stub/ffprobe"
chmod +x "$stub"/*

# A release folder whose "binary" is a script: it reports its version, and its
# migration dry run fails when the test says so.
release() { # version
  rm -rf "$work/release"
  mkdir -p "$work/release"
  cp "$here"/{install.sh,vcrx.service,vcrx.env,vcrx.yaml} "$work/release/"
  cat > "$work/release/vcrx" << S
#!/bin/sh
case "\$1" in
  version) echo $1 ;;
  healthcheck) [ "\${VCRX_PORT:-}" = "\${EXPECT_PORT:-3750}" ] ;;
  migrate-check) echo "migrate-check \$*" >> "\$LOG"; [ "\${FAIL:-}" != dryrun ] ;;
esac
S
  chmod +x "$work/release/vcrx"
}

root="$work/root"
# A PATH with only the stubs and the base system, so a real ffmpeg is not found.
run() { PATH="$stub:/usr/bin:/bin" VCRX_ROOT="$root" VCRX_WAIT=1 bash "$work/release/install.sh" "$@" > "$work/out" 2>&1; }
ok() { run "$@" || { cat "$work/out" >&2; fail "install.sh $* failed"; }; }
refused() { # expected-text args...
  local want=$1
  shift
  run "$@" && fail "install.sh $* should have failed ($want)"
  grep -q -- "$want" "$work/out" || { cat "$work/out" >&2; fail "no '$want' in the output"; }
}
has() { grep -q -- "$1" "$LOG" || fail "expected '$1' in the commands run"; }
hasnt() { if grep -q -- "$1" "$LOG"; then fail "did not expect '$1' in the commands run"; fi; }

release v1.0.0
: > "$LOG"
FAKE_UID=1000 refused "run this with sudo"
mv "$stub/ffmpeg" "$work/ffmpeg.off"
if [ ! -x /usr/bin/ffmpeg ]; then # a host with a system ffmpeg cannot show this
  refused "ffmpeg and ffprobe are needed"
  [ ! -e "$root" ] || fail "something was created without ffmpeg"
  hasnt useradd
fi
mv "$work/ffmpeg.off" "$stub/ffmpeg"
refused "--delete-data goes with --uninstall" --delete-data

ENCODER=h264_other ok
grep -q "no libx264" "$work/out" || fail "no warning for an ffmpeg without libx264"
rm -rf "$root" "$STATE/user"
: > "$LOG"
ok
has "useradd --system --user-group --no-create-home"
has "systemctl enable"
has "systemctl restart"
hasnt "migrate-check"
[ -x "$root/usr/local/bin/vcrx" ] || fail "no binary"
[ -f "$root/etc/systemd/system/vcrx.service" ] || fail "no unit"
[ -f "$root/etc/vcrx/vcrx.env" ] && [ -f "$root/etc/vcrx/vcrx.yaml" ] || fail "no settings files"
grep -q "v1.0.0 is running" "$work/out" || fail "no success message"

# An update: the owner's settings stay, the database is copied first.
sed 's/^VCRX_PORT=.*/VCRX_PORT=4000/' "$root/etc/vcrx/vcrx.env" > "$work/env" && cp "$work/env" "$root/etc/vcrx/vcrx.env"
echo "server_name: Mine" > "$root/etc/vcrx/vcrx.yaml"
echo database > "$root/var/lib/vcrx/vcrx.db"
echo journal > "$root/var/lib/vcrx/vcrx.db-wal"
release v1.1.0
: > "$LOG"
EXPECT_PORT=4000 ok
grep -q '^VCRX_PORT=4000' "$root/etc/vcrx/vcrx.env" || fail "vcrx.env was overwritten"
grep -q 'server_name: Mine' "$root/etc/vcrx/vcrx.yaml" || fail "vcrx.yaml was overwritten"
[ "$(cat "$root/var/lib/vcrx/vcrx.db")" = database ] || fail "the database changed"
copy=$(find "$root/var/lib/vcrx/backups" -name vcrx.db)
[ "$(cat "$copy")" = database ] || fail "no backup of the database"
[ "$(cat "$(dirname "$copy")/vcrx.db-wal")" = journal ] || fail "the journal was not backed up"
hasnt useradd
has "migrate-check"
has "systemctl stop vcrx.service"
[ "$(grep -n migrate-check "$LOG" | cut -d: -f1)" -lt "$(grep -n 'systemctl stop' "$LOG" | cut -d: -f1)" ] ||
  fail "the old server was stopped before the dry run"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary was not updated"

# A version that cannot open the database changes nothing.
release v1.2.0
: > "$LOG"
FAIL=dryrun refused "nothing was changed"
hasnt "systemctl stop"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed after a failed dry run"

# A service that does not come up is an error, not a success.
FAIL=start refused "did not answer"

: > "$LOG"
ok --uninstall
has "systemctl disable --now vcrx.service"
hasnt userdel
[ ! -e "$root/usr/local/bin/vcrx" ] && [ ! -e "$root/etc/systemd/system/vcrx.service" ] || fail "the program is still there"
[ -f "$root/var/lib/vcrx/vcrx.db" ] && [ -f "$root/etc/vcrx/vcrx.env" ] || fail "uninstall removed data"
ok --uninstall --delete-data
has "userdel vcrx"
[ ! -e "$root/var/lib/vcrx" ] && [ ! -e "$root/etc/vcrx" ] || fail "--delete-data left data"
echo "install_test: ok"
