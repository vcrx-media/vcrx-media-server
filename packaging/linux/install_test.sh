#!/usr/bin/env bash
# Tests packaging/linux/install.sh with stand-ins for the system commands,
# under a throwaway root: it must refuse without ffmpeg, never overwrite a
# settings file or the database, back the database up before an update while the
# server is stopped, stop before changing anything when the new version cannot
# open it, start the old version again when an update fails, work in vcrx's
# folders only as vcrx, and keep the data on uninstall unless told otherwise.
# Run: packaging/linux/install_test.sh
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
# $STATE/running is there while the service runs.
cat > "$stub/systemctl" << 'S'
#!/bin/sh
echo "systemctl $*" >> "$LOG"
case "$1" in
  is-active)
    case "${FAIL:-}" in start | dead | loop | byhand) exit 3 ;; esac
    [ -f "$STATE/running" ] || exit 3 ;;
  is-failed) [ "${FAIL:-}" = dead ] || exit 1 ;;
  # A crash loop has restarted once more each time it is asked.
  show)
    case "$*" in *ActiveState*)
      if [ "${FAIL:-}" = byhand ]; then echo inactive; else echo activating; fi
      exit 0 ;;
    esac
    n=0
    [ "${FAIL:-}" != loop ] || { n=$(($(cat "$STATE/restarts" 2> /dev/null || echo 0) + 1)); echo "$n" > "$STATE/restarts"; }
    echo "$n" ;;
  stop)
    [ "${FAIL:-}" = stop ] && exit 1
    rm -f "$STATE/running"
    # The terminal goes away while the server is stopping.
    [ "${FAIL:-}" != hangup ] || kill -HUP "$PPID" ;;
  disable) [ "${FAIL:-}" = stop ] && exit 1; rm -f "$STATE/running" ;;
  daemon-reload)
    [ "${FAIL:-}" != reload ] || exit 1
    # The terminal goes away with the new program in place.
    [ "${FAIL:-}" != reloadhup ] || kill -HUP "$PPID" ;;
  restart) [ "${FAIL:-}" != restart ] || exit 1; : > "$STATE/running" ;;
  start) : > "$STATE/running" ;;
esac
exit 0
S
# No root here: owners and groups are logged and dropped, the rest is kept.
cat > "$stub/install" << 'S'
#!/usr/bin/env bash
args=() owner=- group=-
all="$*"
while [ $# -gt 0 ]; do
  case "$1" in
    -o) owner="$2"; shift 2 ;;
    -g) group="$2"; shift 2 ;;
    *) args+=("$1"); shift ;;
  esac
done
echo "install as=${AS:-root} owner=$owner group=$group :: $all" >> "$LOG"
PATH=/usr/bin:/bin exec install "${args[@]}"
S
# cp, mktemp, mkdir and chown say who ran them and whether the server was up.
for cmd in cp mktemp mkdir chown; do
  cat > "$stub/$cmd" << S
#!/bin/sh
state=stopped
[ -f "\$STATE/running" ] && state=running
echo "$cmd as=\${AS:-root} server=\$state \$*" >> "\$LOG"
[ "$cmd" = chown ] && exit 0
if [ "$cmd" = cp ] && [ "\${FAIL:-}" = disk ]; then echo "cp: No space left on device" >&2; exit 1; fi
PATH=/usr/bin:/bin exec $cmd "\$@"
S
done
# mv fails for the program or for the unit when the test says so.
cat > "$stub/mv" << 'S'
#!/bin/sh
for last in "$@"; do :; done
case "${FAIL:-}:$last" in
  mvbin:*/bin/vcrx | mvunit:*/vcrx.service) echo "mv: cannot move to $last" >&2; exit 1 ;;
esac
PATH=/usr/bin:/bin exec mv "$@"
S
# Waiting takes no time here.
printf '#!/bin/sh\nexit 0\n' > "$stub/sleep"
cat > "$stub/runuser" << 'S'
#!/bin/sh
shift 3 # -u vcrx --
AS=vcrx
export AS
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
  version) [ "\${FAIL:-}" != binary ] || exit 126; echo $1 ;;
  # Another server answers on OTHER_PORT; this one only while it runs.
  healthcheck)
    port="\${VCRX_PORT:-\$(sed -n 's/^port: *//p' "\$VCRX_CONFIG_FILE")}"
    port="\${port:-3750}"
    [ "\$port" != "\${OTHER_PORT:-}" ] || exit 0
    [ -f "\$STATE/running" ] && [ "\$port" = "\${EXPECT_PORT:-3750}" ] || exit 1
    # SLOW: the number of questions that go by before it listens.
    n=\$((\$(cat "\$STATE/asked" 2> /dev/null || echo 0) + 1))
    echo "\$n" > "\$STATE/asked"
    [ "\$n" -gt "\${SLOW:-0}" ] ;;
  migrate-check) echo "migrate-check as=\${AS:-root} \$*" >> "\$LOG"; [ "\${FAIL:-}" != dryrun ] ;;
esac
S
  chmod +x "$work/release/vcrx"
}

root="$work/root"
# A PATH with only the stubs and the base system, so a real ffmpeg is not found.
run() { PATH="$stub:/usr/bin:/bin" VCRX_ROOT="$root" VCRX_WAIT="${WAIT:-60}" bash "$work/release/install.sh" "$@" > "$work/out" 2>&1; }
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
rm -rf "$root" "$STATE/user" "$STATE/running"
: > "$LOG"
ok
has "useradd --system --user-group --no-create-home"
has "systemctl enable"
has "systemctl restart"
hasnt "migrate-check"
[ -x "$root/usr/local/bin/vcrx" ] || fail "no binary"
[ -f "$root/etc/systemd/system/vcrx.service" ] || fail "no unit"
[ -f "$root/etc/vcrx/vcrx.env" ] && [ -f "$root/etc/vcrx/vcrx.yaml" ] || fail "no settings files"
# The settings belong to root, readable by the service and nobody else.
for f in vcrx.env vcrx.yaml; do
  has "install as=root owner=root group=vcrx :: .*$f $root/etc/vcrx/$f\$"
  [ -z "$(find "$root/etc/vcrx/$f" -perm -004)" ] || fail "$f is readable by everyone"
done
[ -z "$(find "$root/etc/vcrx" -maxdepth 0 -perm -004)" ] || fail "the settings folder is readable by everyone"
grep -q "v1.0.0 is running" "$work/out" || fail "no success message"

# An update: the owner's settings stay, the database is copied first.
sed 's/^VCRX_PORT=.*/VCRX_PORT=4000/' "$root/etc/vcrx/vcrx.env" > "$work/env" && cp "$work/env" "$root/etc/vcrx/vcrx.env"
echo "server_name: Mine" > "$root/etc/vcrx/vcrx.yaml"
echo database > "$root/var/lib/vcrx/vcrx.db"
echo journal > "$root/var/lib/vcrx/vcrx.db-wal"
# A line root must never run, and a system folder with its own mode.
echo "touch $work/ran-as-root" >> "$root/etc/vcrx/vcrx.env"
chmod 775 "$root/usr/local/bin"
release v1.1.0
: > "$LOG"
EXPECT_PORT=4000 ok
grep -q ':4000/ from your network' "$work/out" || fail "the message does not name the port in vcrx.env"
grep -q '^VCRX_PORT=4000' "$root/etc/vcrx/vcrx.env" || fail "vcrx.env was overwritten"
grep -q 'server_name: Mine' "$root/etc/vcrx/vcrx.yaml" || fail "vcrx.yaml was overwritten"
[ "$(cat "$root/var/lib/vcrx/vcrx.db")" = database ] || fail "the database changed"
copy=$(find "$root/var/lib/vcrx/backups" -name vcrx.db)
[ "$(cat "$copy")" = database ] || fail "no backup of the database"
[ "$(cat "$(dirname "$copy")/vcrx.db-wal")" = journal ] || fail "the journal was not backed up"
hasnt useradd
has "migrate-check as=vcrx "
has "systemctl stop vcrx.service"
[ ! -e "$work/ran-as-root" ] || fail "vcrx.env was run as a script"
[ -n "$(find "$root/usr/local/bin" -maxdepth 0 -perm -020)" ] || fail "the mode of an existing /usr/local/bin was changed"
# The database is copied as vcrx, with the server stopped.
[ "$(grep -c "^cp as=vcrx server=stopped .*/var/lib/vcrx/vcrx.db" "$LOG")" = 2 ] || fail "the database was not copied as vcrx with the server stopped"
hasnt "^cp as=root"
hasnt "^cp .*server=running"
has "^mktemp as=vcrx .*/var/lib/vcrx/backups/pre-update-"
# Root changes nothing inside vcrx's folders.
hasnt "^chown"
hasnt "^install as=root .* $root/var/lib/vcrx/"
hasnt "^mkdir as=root .*$root/var/lib/vcrx/"
[ "$(grep -n migrate-check "$LOG" | cut -d: -f1)" -lt "$(grep -n 'systemctl stop' "$LOG" | cut -d: -f1)" ] ||
  fail "the old server was stopped before the dry run"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary was not updated"

# A version that cannot open the database changes nothing.
release v1.2.0
: > "$LOG"
FAIL=dryrun refused "nothing was changed"
hasnt "systemctl stop"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed after a failed dry run"

# An update that fails with the server stopped starts the old one again.
: > "$LOG"
before=$(find "$root/var/lib/vcrx/backups" -mindepth 1 -maxdepth 1 | wc -l)
FAIL=disk refused "The old version is running again"
has "systemctl start vcrx.service"
[ -f "$STATE/running" ] || fail "the server was left stopped"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed after a failed update"
[ "$(find "$root/var/lib/vcrx/backups" -mindepth 1 -maxdepth 1 | wc -l)" = "$before" ] || fail "half a backup was left"

# The terminal goes away during the stop: the old server is started again.
: > "$LOG"
: > "$STATE/running"
FAIL=hangup refused "The old version is running again"
[ -f "$STATE/running" ] || fail "the server was left stopped after a hangup"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed after a hangup"

# The same after the program was replaced: the new one is started.
release v1.1.1
: > "$LOG"
: > "$STATE/running"
FAIL=reloadhup refused "the new version is installed and was started"
has "systemctl start vcrx.service"
[ -f "$STATE/running" ] || fail "the server was left stopped after a late hangup"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.1 ] || fail "the new binary is not there"
: > "$LOG"
rm -f "$STATE/running"
FAIL=reloadhup refused "installed but did not start"
hasnt "systemctl start vcrx.service"
release v1.1.0
: > "$STATE/running"
EXPECT_PORT=4000 ok
release v1.2.0

# A server that was not running is not started by a failed update.
: > "$LOG"
rm -f "$STATE/running"
FAIL=disk refused "No space left"
hasnt "systemctl start vcrx.service"

# Another server on the port is not mistaken for this one.
: > "$LOG"
: > "$STATE/running"
OTHER_PORT=4000 refused "another server already answers on port 4000"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed with the port taken"

# The program could not be replaced: the old one is still there, and starts.
: > "$LOG"
FAIL=mvbin refused "The old version is running again"
[ -f "$STATE/running" ] || fail "the server was left stopped"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed though mv failed"
[ ! -e "$root/usr/local/bin/vcrx.new" ] || fail "vcrx.new was left behind"

# Once the program is replaced, a failure must not say the old one runs.
for broken in mvunit reload restart; do
  : > "$LOG"
  : > "$STATE/running"
  FAIL=$broken refused "the new version is installed but did not start"
  if grep -q "old version is running" "$work/out"; then fail "$broken: claimed the old version runs"; fi
  hasnt "systemctl start vcrx.service"
done
release v1.1.0
EXPECT_PORT=4000 ok
release v1.2.0

# The port from the settings file is the one named.
cp "$root/etc/vcrx/vcrx.env" "$work/env.port"
sed '/^VCRX_PORT=/d' "$work/env.port" > "$root/etc/vcrx/vcrx.env"
echo "port: 4100" >> "$root/etc/vcrx/vcrx.yaml"
release v1.1.0
EXPECT_PORT=4100 ok
grep -q ':4100/ from your network' "$work/out" || fail "the message does not name the port in vcrx.yaml"
/bin/cp "$work/env.port" "$root/etc/vcrx/vcrx.env"
echo "server_name: Mine" > "$root/etc/vcrx/vcrx.yaml"
release v1.2.0

# A long migration is waited for.
rm -f "$STATE/asked"
: > "$STATE/running"
release v1.1.0
SLOW=40 EXPECT_PORT=4000 ok
grep -q "still waiting for v1.1.0" "$work/out" || fail "nothing was said during a long wait"
# Past the limit it says the server may still be at work.
rm -f "$STATE/asked"
SLOW=1000 EXPECT_PORT=4000 WAIT=5 refused "no answer after 5 seconds. The server may still be upgrading"
# A crash loop and a failed service end the wait at once.
for broken in loop dead; do
  rm -f "$STATE/restarts"
  : > "$LOG"
  FAIL=$broken refused "did not answer"
  if grep -q "no answer after" "$work/out"; then fail "$broken: waited to the limit"; fi
  [ "$(grep -c 'systemctl is-failed' "$LOG")" -le 3 ] || fail "$broken: did not stop early"
done
# Somebody stops the service during the wait: said, and no hour of waiting.
: > "$LOG"
FAIL=byhand refused "vcrx.service was stopped before"
if grep -q "no answer after" "$work/out"; then fail "a stopped service: waited to the limit"; fi
[ "$(grep -c 'systemctl is-failed' "$LOG")" -le 1 ] || fail "a stopped service: did not stop at once"
release v1.2.0

# A binary that does not run on this computer is never installed.
: > "$LOG"
FAIL=binary refused "does not run here"
hasnt "systemctl stop"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "a binary that does not run was installed"

# A server that will not stop is left as it is, by an update and by an uninstall.
: > "$LOG"
FAIL=stop refused "nothing was changed"
[ "$("$root/usr/local/bin/vcrx" version)" = v1.1.0 ] || fail "the binary changed though the server did not stop"
FAIL=stop refused "nothing was removed" --uninstall --delete-data
[ -f "$root/var/lib/vcrx/vcrx.db" ] && [ -f "$root/usr/local/bin/vcrx" ] && [ -f "$root/etc/systemd/system/vcrx.service" ] ||
  fail "uninstall went on though the server did not stop"

# A data folder the script does not know is not skipped over.
cp "$root/etc/vcrx/vcrx.env" "$work/env.good"
sed 's|^VCRX_CONFIG_DIR=.*|VCRX_CONFIG_DIR=/srv/elsewhere|' "$work/env.good" > "$root/etc/vcrx/vcrx.env"
: > "$LOG"
refused "not /var/lib/vcrx"
hasnt "systemctl stop"
/bin/cp "$work/env.good" "$root/etc/vcrx/vcrx.env"

# A service that does not come up is an error that says how to go back.
FAIL=start refused "did not answer"
grep -q "Go back to an older version.*$root/var/lib/vcrx/backups/pre-update-" "$work/out" || fail "no way back was named"

: > "$LOG"
ok --uninstall
has "systemctl disable --now vcrx.service"
hasnt userdel
[ ! -e "$root/usr/local/bin/vcrx" ] && [ ! -e "$root/etc/systemd/system/vcrx.service" ] || fail "the program is still there"
[ -f "$root/var/lib/vcrx/vcrx.db" ] && [ -f "$root/etc/vcrx/vcrx.env" ] || fail "uninstall removed data"
ok --uninstall --delete-data
has "userdel vcrx"
[ ! -e "$root/var/lib/vcrx" ] && [ ! -e "$root/etc/vcrx" ] || fail "--delete-data left data"

# A user vcrx that was there before the install stays.
rm -rf "$root"
: > "$STATE/user"
: > "$LOG"
ok
hasnt useradd
ok --uninstall --delete-data
hasnt userdel
[ ! -e "$root/var/lib/vcrx" ] || fail "--delete-data left the data"
# A first install beside another server on the port installs nothing.
ok --uninstall --delete-data
rm -rf "$root"
: > "$LOG"
OTHER_PORT=3750 refused "another server already answers on port 3750"
[ ! -e "$root/usr/local/bin/vcrx" ] && [ ! -e "$root/etc/systemd/system/vcrx.service" ] || fail "installed with the port taken"
hasnt "systemctl restart"
ok

echo "install_test: ok"
